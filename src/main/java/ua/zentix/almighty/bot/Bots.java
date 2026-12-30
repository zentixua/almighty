package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.logging.LogUtils;
import com.mojang.util.UndashedUuid;
import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ClientInformation;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.server.network.CommonListenerCookie;
import net.minecraft.server.players.GameProfileCache;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;
import net.minecraft.world.entity.player.ChatVisiblity;
import net.minecraft.world.level.GameType;
import org.slf4j.Logger;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Dims;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;

/**
 * Bots for one server run: login, list, tick, logout; tab and chat markers; protection of real players.
 * A bot cannot take a real player's UUID (its UUID comes from its name in its own namespace), and yields its name
 * to a player logging in with it. Unless the caller holds {@code almighty.bots.disguise} (E10.2: a rights-table row,
 * the owner's alone by default, lifted in {@code config/almighty/rights/}), a bot is always marked and cannot take the
 * name or skin of a player known to the server (online, whitelisted, operator, profile cache).
 * Server thread except parameter parsing.
 */
public final class Bots {
    private static final Logger LOG = LogUtils.getLogger();
    /** A name commands recognize as a player name ({@code /tp Pilot_1}). */
    public static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");

    private final GmServer gm;
    private final Map<String, Bot> byName = new LinkedHashMap<>();
    /** Names of the bots, readable from any thread (the gate tells a bot's eyes from a player's). */
    private final java.util.Set<String> names = java.util.concurrent.ConcurrentHashMap.newKeySet();
    private final Map<UUID, Bot> byUuid = new HashMap<>();
    /** Bots on their way in, by name key, from their pre-login step until they are in the world or failed. Server thread. */
    private final Map<String, Bot> joining = new HashMap<>();
    /** Logins awaiting destination loading. */
    private final List<Waiting> waiting = new ArrayList<>();

    /**
     * Login destination loading deadline, in ticks from the start of the login, and the least a slow login leaves for it:
     * together under the bridge's own timeout, so the agent reads the real reason.
     */
    static final int PLACE_WAIT = 20 * 30, PLACE_WAIT_MIN = 20 * 10;

    private record Waiting(Areas.Lease lease, long deadline, CompletableFuture<Areas.Lease> ready) {}

    /** Login destination lease after login, until {@code until} or bot logout. */
    private final List<Held> held = new ArrayList<>();
    static final int HOLD_AFTER = 100;

    private record Held(Bot bot, Areas.Lease lease, long until) {}

    public Bots(GmServer gm) {
        this.gm = gm;
    }

    /** Bot login parameters: parsed and validated on the bridge thread. */
    public record Spec(String name, double[] pos, String dimension, float yaw, float pitch, GameType gamemode,
                       String skinOf, Property textures, boolean marker, boolean autoRespawn, String meter) {
        /** The same bot, its online minutes charged to {@code agent}'s {@code bot_minutes} (spawned below owner). */
        public Spec metered(String agent) {
            return new Spec(name, pos, dimension, yaw, pitch, gamemode, skinOf, textures, marker, autoRespawn, agent);
        }

        public static Spec parse(Args a) throws RpcException {
            String name = a.string("name");
            if (!NAME.matcher(name).matches()) throw RpcException.badRequest("name: 3–16 Latin letters, digits or _ (the names commands accept)");
            double[] pos = a.has("pos") ? Steps.numbers(a, "pos", 3) : null;
            GameType mode = null;
            if (a.has("gamemode")) {
                mode = GameType.byName(a.string("gamemode"), null);
                if (mode == null) throw RpcException.badRequest("gamemode: survival, creative, adventure or spectator");
            }
            String skinOf = null;
            Property textures = null;
            if (a.has("skin")) {
                if (a.raw().get("skin").isJsonObject()) {
                    Args s = new Args(a.object("skin"));
                    textures = new Property("textures", s.string("value"), s.string("signature", null));
                    texturesOwner(textures);
                } else {
                    skinOf = a.string("skin");
                    if (!NAME.matcher(skinOf).matches()) throw RpcException.badRequest("skin: a Minecraft account name or {value, signature}");
                }
            }
            return new Spec(name, pos, a.string("dimension", null), (float) a.number("yaw", 0, -360, 360), (float) a.number("pitch", 0, -90, 90),
                    mode, skinOf, textures, a.bool("marker", true), a.bool("auto_respawn", true), null);
        }
    }

    /** Bot login: checks here, skin lookup (if an account name) in the background through server services, login on the server thread. */
    public CompletableFuture<JsonObject> spawn(Spec spec) {
        // Who spawns it, while the call's caller is still known (the login continues in later stages).
        ua.zentix.almighty.bridge.Caller caller = ua.zentix.almighty.bridge.Dispatch.current();
        String by = caller.name();
        // The scope of the call that spawns it, while it is still known (the login continues in later stages).
        String scope = gm.scopes().here();
        // And the stop count then: the login stages run as futures, where no change is current to fence them.
        long seq = gm.scopes().seq();
        return gm.onMain(() -> {
            check(spec, caller);
            notJoining(spec);
            // The first minute up front: an agent whose bot minutes are used up gets 429 before anything loads.
            if (spec.meter() != null) chargeMinute(spec.meter());
            return spec;
        }).thenCompose(s -> s.skinOf() == null
                ? CompletableFuture.completedFuture(Optional.ofNullable(s.textures()))
                : Mc.fetchProfile(gm.server(), s.skinOf())
                        .handle((profile, e) -> profile == null ? Optional.<Property>empty()
                                : profile.flatMap(p -> Mc.properties(p).get("textures").stream().findFirst())))
                .thenCompose(textures -> gm.onMain(() -> {
                    check(spec, caller);
                    if (scope != null && gm.scopes().stoppedSince(scope, seq)) throw ua.zentix.almighty.scope.Scopes.refusal(scope);
                    return login(spec, textures.orElse(null));
                })).thenCompose(login -> login).thenCompose(bot -> gm.onMain(() -> prepare(bot, spec))
                .thenCompose(ready -> ready).thenCompose(lease -> gm.onMain(() -> {
                    try {
                        check(spec, caller);
                        // A stop of its scope while the bot was on its way: it never logs in.
                        if (scope != null && gm.scopes().stoppedSince(scope, seq)) throw ua.zentix.almighty.scope.Scopes.refusal(scope);
                        ua.zentix.almighty.engine.behavior.PathingBehavior.warm();
                        place(bot, spec);
                        bot.spawner = by;
                        bot.spawnedFor = caller.requester();
                        bot.scope = scope;
                        joining.remove(key(spec.name()), bot);
                    } catch (RpcException | RuntimeException e) {
                        if (lease != null) lease.release();
                        throw e;
                    }
                    // The player's own ticket retains chunks afterward; it is queued, so keep the lease a little longer.
                    if (lease != null) held.add(new Held(bot, lease, tickNow() + HOLD_AFTER));
                    JsonObject out = bot.describe(0);
                    if (spec.skinOf() != null && Mc.properties(bot.profile).get("textures").isEmpty()) out.addProperty("skin", "skin \"" + spec.skinOf() + "\" not found: default skin");
                    return out;
                })).whenComplete((out, e) -> {
                    // Passed the login but never joined: its connection closes, which tells mods holding its data.
                    if (e != null) gm.onMain(() -> {
                        joining.remove(key(spec.name()), bot);
                        bot.disconnect(Component.literal("failed to join"));
                        return null;
                    });
                }));
    }

    /**
     * One login per name at a time: mods get a player's login and its end by UUID, so the failed one of two would take
     * the other's data with it.
     */
    private void notJoining(Spec spec) throws RpcException {
        if (joining.containsKey(key(spec.name()))) throw RpcException.conflict("Bot " + spec.name() + " is already joining");
    }

    /** How long mods may hold a bot's login, in seconds: as long as vanilla gives a player's (600 ticks). No test waits this long. */
    static final int LOGIN_WAIT = 30;

    /**
     * A new bot through the loader's pre-login step ({@code Platform.preLogin}), where mods load a player's data off the
     * server thread before the player is in the world, or refuse them: the refusal fails the spawn with its reason.
     * Server thread.
     */
    private CompletableFuture<Bot> login(Spec spec, Property textures) throws RpcException {
        notJoining(spec);
        Bot bot = new Bot(this, Mc.profile(uuid(spec.name()), spec.name(), textures), spec.marker(), spec.autoRespawn());
        bot.loginTick = tickNow();
        joining.put(key(spec.name()), bot);
        CompletableFuture<Void> steps = preLogin(bot);
        return CompletableFuture.anyOf(steps, bot.connection().ended()).orTimeout(LOGIN_WAIT, TimeUnit.SECONDS)
                .handle((ok, e) -> gm.onMain(() -> {
                    // Refused or timed out: nothing waits for the mods any longer.
                    steps.cancel(false);
                    try {
                        refused(bot);
                        if (e != null) throw failure(spec, e);
                        return bot;
                    } catch (RpcException refusal) {
                        joining.remove(key(spec.name()), bot);
                        bot.disconnect(Component.literal("failed to join"));
                        throw refusal;
                    }
                })).thenCompose(joined -> joined);
    }

    private CompletableFuture<Void> preLogin(Bot bot) {
        try {
            return ua.zentix.almighty.platform.Platform.get().preLogin(gm.server(), bot.connection(), bot.profile, clientInformation());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** What the agent reads when a mod's part of the login failed or took too long. */
    private static RpcException failure(Spec spec, Throwable e) {
        Throwable why = e instanceof java.util.concurrent.CompletionException && e.getCause() != null ? e.getCause() : e;
        if (why instanceof java.util.concurrent.TimeoutException) {
            return RpcException.unavailable("Bot " + spec.name() + " did not join: a mod held its login for over " + LOGIN_WAIT + " s");
        }
        LOG.warn("GM: a mod failed in the login of bot {}", spec.name(), why);
        return RpcException.unavailable("Bot " + spec.name() + " did not join: a mod failed in its login (" + why + ")");
    }

    /** Throws when the server or a mod closed the bot's connection during its login: the reason a player would read. */
    private static void refused(Bot bot) throws RpcException {
        Component reason = bot.connection().ended().getNow(null);
        if (reason != null) throw RpcException.conflict("Bot " + bot.name + " was refused at login: " + reason.getString());
    }

    /** Like an ordinary client: all skin layers, right hand, listed among server players. */
    private static ClientInformation clientInformation() {
        //? if >=26.1 {
        /*return new ClientInformation("en_us", 8, ChatVisiblity.FULL, true, 0x7F, HumanoidArm.RIGHT, false, true,
                net.minecraft.server.level.ParticleStatus.ALL);
        *///?} else {
        return new ClientInformation("en_us", 8, ChatVisiblity.FULL, true, 0x7F, HumanoidArm.RIGHT, false, true);
        //?}
    }

    /**
     * Load the login destination before login: NeoForge teleportation loads the destination chunk immediately
     * ({@code Entity.setPosRaw}), stalling the server if done in a tick. A GM ticket loads the chunk and neighbor
     * ring in the background ({@link Areas}); null means no teleport (the bot stays where it logged in, near spawn).
     * Server thread.
     */
    private CompletableFuture<Areas.Lease> prepare(Bot bot, Spec spec) throws RpcException {
        MinecraftServer server = gm.server();
        ServerLevel level = spec.dimension() != null ? Dims.level(server, spec.dimension()) : server.overworld();
        if (spec.pos() == null && level == server.overworld()) return CompletableFuture.completedFuture(null);
        int x = spec.pos() != null ? Mth.floor(spec.pos()[0]) : Mc.spawnPos(level).getX();
        int z = spec.pos() != null ? Mth.floor(spec.pos()[2]) : Mc.spawnPos(level).getZ();
        Areas.Lease lease = gm.areas().acquire(level, "bot " + spec.name(), x, z, x, z, PLACE_WAIT + 200);
        if (lease.isReady()) return CompletableFuture.completedFuture(lease);
        CompletableFuture<Areas.Lease> ready = new CompletableFuture<>();
        waiting.add(new Waiting(lease, Math.max(bot.loginTick + PLACE_WAIT, tickNow() + PLACE_WAIT_MIN), ready));
        return ready;
    }

    private void check(Spec spec, ua.zentix.almighty.bridge.Caller caller) throws RpcException {
        MinecraftServer server = gm.server();
        if (byName.containsKey(key(spec.name()))) throw RpcException.conflict("Bot " + spec.name() + " is already online");
        if (byName.size() >= GmConfig.BOTS_MAX.get()) throw RpcException.conflict("Already " + byName.size() + " bots: that is the bots.max limit in " + ua.zentix.almighty.policy.ConfigFiles.SETTINGS_WHERE);
        if (server.getPlayerList().getPlayerByName(spec.name()) != null) throw RpcException.conflict("Player " + spec.name() + " is online: a bot cannot take their name");
        String disguise = disguise(spec);
        // The console and in-process callers act as the owner, who holds every row.
        if (disguise != null && caller != null && caller.agent() != null
                && !gm.gate().holds(caller.agent().name(), caller.requester(), ua.zentix.almighty.policy.Node.BOTS_DISGUISE)) {
            RpcException e = new RpcException(403, "policy", "Not allowed: " + ua.zentix.almighty.policy.Node.BOTS_DISGUISE.key() + " (" + disguise
                    + "): bots are labelled on this server; the owner lifts it in config/almighty/rights/");
            e.detail("node", ua.zentix.almighty.policy.Node.BOTS_DISGUISE.key());
            throw e;
        }
        if (spec.dimension() != null) Dims.level(server, spec.dimension());
    }

    /** How the bot would look like a player (a disguise), or null when it is labelled as a bot. */
    private String disguise(Spec spec) throws RpcException {
        if (!spec.marker()) return "a bot without the marker";
        if (known(spec.name())) return "the name " + spec.name() + " belongs to a player of this server";
        if (spec.skinOf() != null && known(spec.skinOf())) return "the skin of a player of this server";
        if (spec.textures() != null) {
            GameProfile owner = texturesOwner(spec.textures());
            if (known(Mc.name(owner)) || knownId(Mc.id(owner))) return "the skin of a player of this server";
        }
        return null;
    }

    /** Name known to the server: online player (not a bot), whitelist, operators, profile cache (excluding bots). */
    private boolean known(String name) {
        MinecraftServer server = gm.server();
        for (ServerPlayer p : server.getPlayerList().getPlayers()) {
            if (!byUuid.containsKey(p.getUUID()) && Mc.name(p.getGameProfile()).equalsIgnoreCase(name)) return true;
        }
        for (String n : server.getPlayerList().getWhiteListNames()) if (n.equalsIgnoreCase(name)) return true;
        for (String n : server.getPlayerList().getOpNames()) if (n.equalsIgnoreCase(name)) return true;
        GameProfile cached = ProfileCache.byName(Mc.profileCache(server), name);
        return cached != null && !Mc.id(cached).equals(uuid(name));
    }

    /** UUID known to the server: online player (not a bot), whitelist, operators, profile cache. */
    private boolean knownId(UUID id) {
        if (id == null || byUuid.containsKey(id)) return false;
        MinecraftServer server = gm.server();
        if (server.getPlayerList().getPlayer(id) != null) return true;
        //? if >=26.1 {
        /*var probe = new net.minecraft.server.players.NameAndId(id, "");
        *///?} else {
        GameProfile probe = new GameProfile(id, "");
        //?}
        if (server.getPlayerList().getWhiteList().get(probe) != null || server.getPlayerList().getOps().get(probe) != null) return true;
        return Mc.profileCache(server) != null && Mc.profileCache(server).get(id).isPresent();
    }

    /**
     * Skin owner in the {@code textures} property: its {@code value} is base64 JSON with the owner's
     * {@code profileId} and {@code profileName} (as signed by Mojang services). Unreadable data is a request error.
     */
    static GameProfile texturesOwner(Property textures) throws RpcException {
        try {
            JsonObject o = JsonParser.parseString(new String(Base64.getDecoder().decode(textures.value()), StandardCharsets.UTF_8)).getAsJsonObject();
            String name = o.has("profileName") ? o.get("profileName").getAsString() : "";
            UUID id = o.has("profileId") ? UndashedUuid.fromStringLenient(o.get("profileId").getAsString()) : null;
            return new GameProfile(id, name);
        } catch (RuntimeException e) {
            throw RpcException.badRequest("skin.value: not base64 JSON of Mojang textures (" + e.getMessage() + ")");
        }
    }

    private void place(Bot bot, Spec spec) throws RpcException {
        // Closed since its pre-login step (a mod's late refusal).
        refused(bot);
        MinecraftServer server = gm.server();
        GameProfile profile = bot.profile;
        ClientInformation info = clientInformation();
        CommonListenerCookie cookie = ua.zentix.almighty.platform.Platform.get().cookie(profile, info);
        ServerLevel level = spec.dimension() != null ? Dims.level(server, spec.dimension()) : server.overworld();
        //? if >=26.1 {
        /*// 26.x loads a player's data before login (PrepareSpawnTask, which a bot connection skips): the saved level,
        // position and rotation, else the world spawn (no search: it would load chunks; the bot then waits for them).
        ServerPlayer player;
        try (var reporter = new net.minecraft.util.ProblemReporter.ScopedCollector(LOG)) {
            var input = server.getPlayerList().loadPlayerData(new net.minecraft.server.players.NameAndId(profile))
                    .map(tag -> net.minecraft.world.level.storage.TagValueInput.create(reporter, server.registryAccess(), tag));
            // The fields of ServerPlayer.SavedPosition.
            ServerLevel home = input.flatMap(i -> i.read("Dimension", net.minecraft.world.level.Level.RESOURCE_KEY_CODEC))
                    .map(server::getLevel).orElse(server.overworld());
            net.minecraft.world.phys.Vec3 pos = input.flatMap(i -> i.read("Pos", net.minecraft.world.phys.Vec3.CODEC))
                    .orElseGet(() -> net.minecraft.world.phys.Vec3.atBottomCenterOf(Mc.spawnPos(home)));
            net.minecraft.world.phys.Vec2 rot = input.flatMap(i -> i.read("Rotation", net.minecraft.world.phys.Vec2.CODEC))
                    .orElse(net.minecraft.world.phys.Vec2.ZERO);
            player = new BotPlayer(server, home, profile, info);
            input.ifPresent(player::load);
            ua.zentix.almighty.platform.Platform.get().playerLoaded(player);
            player.snapTo(pos, rot.x, rot.y);
        }
        *///?} else {
        // Like player login (getPlayerForLogin): use the Overworld; the constructor searches near spawn, while in another
        // dimension with a sky it would search by loading chunks synchronously in the tick.
        ServerPlayer player = new BotPlayer(server, server.overworld(), profile, info);
        //?}
        bot.meter = spec.meter();
        // Before login: the tab name is computed during login, and the event must already know the bot.
        byName.put(key(spec.name()), bot);
        names.add(key(spec.name()));
        byUuid.put(Mc.id(profile), bot);
        ProfileCache.Snapshot cache = ProfileCache.snapshot(Mc.profileCache(server), spec.name(), Mc.id(profile));
        // Before login too (G76): the join line and the name the loader caches at login already see the team's marker.
        labelOverHead(bot, spec.name());
        try {
            server.getPlayerList().placeNewPlayer(bot.connection(), player, cookie);
            //? if >=26.1 {
            /*// As PrepareSpawnTask after placeNewPlayer: the vehicle and ender pearls saved with the player come back
            // (on 1.21.1 placeNewPlayer does this itself).
            try (var reporter = new net.minecraft.util.ProblemReporter.ScopedCollector(LOG)) {
                server.getPlayerList().loadPlayerData(new net.minecraft.server.players.NameAndId(profile))
                        .map(tag -> net.minecraft.world.level.storage.TagValueInput.create(reporter, server.registryAccess(), tag))
                        .ifPresent(saved -> {
                            player.loadAndSpawnEnderPearls(saved);
                            player.loadAndSpawnParentVehicle(saved);
                        });
            }
            *///?}
        } catch (RuntimeException e) {
            forget(bot);
            bot.disconnect(Component.literal("failed to join"));
            throw e;
        } finally {
            // Login wrote the bot to the profile cache: name to UUID; commands by name (/op, /whitelist) would find the bot.
            cache.restore();
        }
        if (!bot.online()) {
            // Refused by a join listener: the server took the player off its list, then login went on and put it back.
            bot.closed();
            if (server.getPlayerList().getPlayer(player.getUUID()) == player) server.getPlayerList().remove(player);
            forget(bot);
            refused(bot);
            throw RpcException.conflict("Bot " + bot.name + " was disconnected as it joined");
        }
        ServerPlayer p = bot.player();
        if (spec.gamemode() != null) p.setGameMode(spec.gamemode());
        if (spec.pos() != null) {
            Mc.teleport(p, level, spec.pos()[0], spec.pos()[1], spec.pos()[2], spec.yaw(), spec.pitch());
        } else if (spec.dimension() != null && p.level() != level) {
            Mc.teleport(p, level, Mc.spawnPos(level).getX() + 0.5, Mc.spawnPos(level).getY(), Mc.spawnPos(level).getZ() + 0.5, spec.yaw(), spec.pitch());
        }
        // Head faces with the body: vision (getViewYRot) uses head rotation, which its tick sets only later.
        p.setYHeadRot(p.getYRot());
        // Move the player ticket to the new location immediately: chunks start loading in the background while the bot waits (Controls.move).
        Mc.level(p).getChunkSource().move(p);
        bot.settle();
        LOG.info("GM: bot {} joined{}", spec.name(), spec.marker() ? "" : " without the marker");
    }

    /**
     * Bot UUID: from its name in its own namespace, distinct from real (v4) and offline player UUIDs
     * ({@code OfflinePlayer:<name>}). Independent of the mod id: a bot with the same name finds its data after a mod rename.
     */
    public static UUID uuid(String name) {
        return UUID.nameUUIDFromBytes(("AgentBot:" + name.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
    }

    private static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    public Bot find(String name) {
        return byName.get(key(name));
    }

    public Bot get(String name) throws RpcException {
        Bot bot = find(name);
        if (bot == null) throw RpcException.notFound("No bot " + name + " (bots: " + String.join(", ", names()) + ")");
        return bot;
    }

    public List<String> names() {
        List<String> out = new ArrayList<>();
        for (Bot b : byName.values()) out.add(b.name);
        return out;
    }

    static final int MINUTE_TICKS = 1200;

    private void chargeMinute(String agent) throws RpcException {
        // A row of the rights table's how_much column ([quotas] bot_minutes), charged like every other amount.
        gm.gate().chargeCounters(agent, null, java.util.Map.of("bot_minutes", 1L));
    }

    /** Whether {@code agent} is paused by the owner (its bots get no new programs). */
    boolean paused(String agent) {
        return gm.pause().paused(agent);
    }

    /** The scope a program given now joins. */
    String scopeHere() {
        return gm.scopes().here();
    }

    /** Whether a program's scope is paused: the bot holds in place. */
    boolean scopePaused(String scope) {
        return gm.scopes().paused(scope);
    }

    /** A scope's stop (server thread): its bots leave. Returns their names. */
    public List<String> removeIn(java.util.function.Predicate<String> in, String why) {
        List<String> gone = new java.util.ArrayList<>();
        for (Bot bot : all()) {
            if (!in.test(bot.scope)) continue;
            remove(bot, why);
            gone.add(bot.name());
        }
        return gone;
    }

    /** A scope's stop (server thread): its programs on any bot end. Returns them as {@code <bot>#<id>}. */
    public List<String> cancelProgramsIn(java.util.function.Predicate<String> in, String why) {
        List<String> ended = new java.util.ArrayList<>();
        for (Bot bot : all()) ended.addAll(bot.cancelIn(in, why));
        return ended;
    }

    /** Bots by name with the scope each joined; with {@code programs}, their programs ({@code <bot>#<id>}) instead. */
    public java.util.Map<String, String> scoped(boolean programs) {
        java.util.Map<String, String> out = new java.util.LinkedHashMap<>();
        for (Bot bot : all()) {
            if (programs) bot.programs(out);
            else if (bot.scope != null) out.put(bot.name(), bot.scope);
        }
        return out;
    }

    public boolean isBotName(String name) {
        return names.contains(key(name));
    }

    public List<Bot> all() {
        return new ArrayList<>(byName.values());
    }

    /** This player's bot; null if not a bot. */
    public Bot of(ServerPlayer player) {
        return byUuid.get(player.getUUID());
    }

    public boolean isEmpty() {
        return byName.isEmpty();
    }

    /**
     * A bot step program ({@code bot.act}): parse here (bridge thread), queue on the server thread; wait up to
     * {@code waitSeconds} for completion; if still running, return its description, with completion arriving
     * as a {@code bot_done} event.
     */
    public CompletableFuture<JsonElement> act(String name, JsonArray actions, boolean replace, int waitSeconds, com.google.gson.JsonObject params) throws RpcException {
        List<Steps.Step> steps = Steps.parse(actions);
        ua.zentix.almighty.bridge.Caller caller = ua.zentix.almighty.bridge.Dispatch.current();
        return gm.onMain(() -> drivable(get(name), caller, params).start(steps, replace)).thenCompose(program -> {
            CompletableFuture<JsonElement> out = new CompletableFuture<>();
            program.done().thenAccept(out::complete);
            if (!program.done().isDone()) {
                CompletableFuture.delayedExecutor(waitSeconds, TimeUnit.SECONDS).execute(() -> {
                    if (out.isDone()) return;
                    gm.onMain(() -> {
                        if (program.done().isDone()) return program.done().join();
                        program.detached = true;
                        return program.describe();
                    }).whenComplete((d, e) -> {
                        if (e != null) out.completeExceptionally(e);
                        else out.complete(d);
                    });
                });
            }
            return out;
        });
    }

    /**
     * Another agent's bot (rights audit M7): driving it needs bots.admin, as spawning a creative one does; otherwise any
     * agent could drive an owner's creative bot or take an autopilot off its aircraft. One agent's bots answer everyone
     * it talks to ("bot, follow me"), whoever they were spawned for: a program holds the driver's own rights, and only
     * removing the bot follows whose it is (#577, {@code Gate.requireOwn}).
     */
    private Bot drivable(Bot bot, ua.zentix.almighty.bridge.Caller caller, com.google.gson.JsonObject params) throws RpcException {
        if (caller.agent() != null && !bot.spawner.equals(caller.name())) {
            gm.gate().require(caller, params, ua.zentix.almighty.policy.Node.BOTS_ADMIN, "drive " + bot.name() + ", spawned by " + bot.spawner);
        }
        return bot;
    }

    public void remove(Bot bot, String reason) {
        bot.disconnect(Component.literal(reason));
        gone(bot, false);
    }

    public JsonArray describe() {
        JsonArray out = new JsonArray();
        for (Bot b : byName.values()) out.add(b.brief());
        return out;
    }

    /** Server tick end: tick bots; remove departed bots (kicked, error) from the list and emit a feed event. */
    public void tick() {
        if (!waiting.isEmpty()) places();
        if (!held.isEmpty()) held.removeIf(h -> {
            if (tickNow() < h.until()) return false;
            h.lease().release();
            return true;
        });
        if (byName.isEmpty()) return;
        // G90: once a second the marked bots' label is put back if a command took it off, or their own team is gone.
        if (tickNow() % 20 == 0) for (Bot bot : all()) if (bot.online()) labelOverHead(bot, bot.name());
        List<Bot> online = new ArrayList<>();
        for (Bot bot : all()) {
            // Plan F12: a bot spawned below owner costs its agent a minute of bot_minutes per online minute; when they
            // run out, the bot leaves (its chunks with it). Online time, so counted whether or not the bot gets its turn.
            if (bot.meter != null && ++bot.meteredTicks % MINUTE_TICKS == 0) {
                try {
                    chargeMinute(bot.meter);
                } catch (RpcException e) {
                    bot.disconnect(Component.literal("bot minutes of agent " + bot.meter + " used up ([quotas] bot_minutes)"));
                    gone(bot, true);
                    continue;
                }
            }
            online.add(bot);
        }
        // #654: the bots' ticks share bots.ms_per_tick in turns, whatever they do.
        // Wall time, not the jobs' clock: a GameTest holding that clock must not starve every other test's bots.
        java.util.function.ToLongFunction<Bot> cost = testCost;
        long[] extra = {0};
        ua.zentix.almighty.work.Budget budget = new ua.zentix.almighty.work.Budget(() -> System.nanoTime() + extra[0], budgetNanos());
        turns.run(online, budget::left, bot -> {
            // A bot acts like a player: what it mines, places or moves is not journaled and not undoable (undo reverts only
            // what the GM's own operations recorded); acts that touch others' things or spread ask as their acts are decided.
            // A bot that left is noticed at its next turn: its leave event may come a few ticks late while bots take turns.
            if (!bot.tick()) {
                bot.closed();
                gone(bot, true);
            }
            if (cost != null) extra[0] += cost.applyAsLong(bot);
        });
    }

    /** Bot ticks in turns within the budget (#654). */
    private final Turns turns = new Turns();

    /** The bots' time per tick: {@code bots.ms_per_tick}, fixed (no slow-down on lag: Artem, 20.12.2026). */
    private long budgetNanos() {
        return (long) (GmConfig.BOTS_MS_PER_TICK.get() * 1_000_000L);
    }

    /** GameTest: extra nanoseconds a bot's tick counts as (a heavy bot without a heavy world); null when none. */
    private volatile java.util.function.ToLongFunction<Bot> testCost;

    /** GameTest: count each tick of a bot as {@code cost} more nanoseconds of the budget; null to stop. */
    public void testCost(java.util.function.ToLongFunction<Bot> cost) {
        testCost = cost;
    }

    /** What a bot does in the world, as the loaders' interaction events report it (E2.12, ADR-15). */
    public enum Act { BREAK, PLACE, USE_BLOCK, USE_ITEM, ATTACK, USE_ENTITY }

    /**
     * The second decision point (ADR-15): a GM bot's break, place, use or attack, decided at the loader's event with the
     * driving subject's rights (the running program's requester capped by its agent's ceiling, else the agent unasked at
     * its floor; a bot the console or an in-process caller drives, the owner's): its effect kind at that place in the
     * rights table (zones as where), the build zones, and the claims the requester may build in (unasked: unclaimed
     * only). Refused: the event is cancelled, the bot's inbox says why. Null for players and allowed acts. Server thread.
     */
    public String refusal(ServerPlayer player, Act act, net.minecraft.server.level.ServerLevel level, net.minecraft.core.BlockPos pos,
                          net.minecraft.world.entity.Entity target) {
        Bot bot = of(player);
        if (bot == null) return null;
        String agent = bot.agent();
        // The console's and in-process callers' programs (agent "internal", Agents.RESERVED) act with the owner's rights.
        if (agent == null || ua.zentix.almighty.bridge.Agents.RESERVED.equals(agent)) return null;
        java.util.UUID requester = bot.requester();
        String kind = switch (act) {
            case BREAK -> "blocks";
            // G65: placing TNT (#almighty:explosive blocks) is an explosion waiting for a spark, not plain building.
            case PLACE -> explosivePlacement(player.getMainHandItem(), level.getBlockState(pos)) ? "world.explosive" : "blocks";
            // G33: whose the target is, read as the effect reader reads a command's targets: another player, their pet
            // or vehicle, or a named mob is someone's. Hitting it is what `damage` does to others (others.harm), using it
            // (mounting someone's horse) what `ride` does (others.move); mobs, bots and the requester's own are play.
            // G111: hitting what explodes (an end crystal, #almighty:explosive) is setting it off.
            case ATTACK, USE_ENTITY -> act == Act.ATTACK && target != null && net.minecraft.core.registries.BuiltInRegistries.ENTITY_TYPE.wrapAsHolder(target.getType()).is(ua.zentix.almighty.policy.effect.EffectReader.EXPLOSIVE)
                    ? "world.explosive"
                    : target != null && ua.zentix.almighty.policy.effect.EffectReader.whose(target, requester, this::isBotName)
                    == ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS ? othersKind(act == Act.ATTACK ? "damage" : "ride") : null;
            // G62: using an item is decided by what it does: lighting TNT (flint and steel, a fire charge on it) is an
            // explosion; pouring, setting fire and the like change blocks; eating, drawing a bow and the rest are play
            // (a projectile's hit on someone is decided where it lands, damageRefusal).
            case USE_ITEM, USE_BLOCK -> act == Act.USE_BLOCK && Mc.explodesWhenUsed(level, pos, level.getBlockState(pos))
                    ? "world.explosive" : useKind(player.getMainHandItem(), level.getBlockState(pos));
        };
        String dim = ua.zentix.almighty.world.Dims.id(level);
        int[] at = {pos.getX(), pos.getY(), pos.getZ()};
        // Zones denying bots hold for every act there, as the old standing check did; zones denying build for what
        // touches blocks (an item's use can pour or place).
        String why = gm.gate().actorRefusal(agent, requester, kind, ua.zentix.almighty.policy.Node.BOTS, dim, at);
        // Principle 5 (G5, E3.9's row at this decision point): hitting another player is harm undo cannot bring back, so
        // below the owner an owner decides first; the event cannot wait for an answer, so it is refused, saying so. So is
        // what spreads on its own, as a command's (Effect.spreads): an explosive lit, placed or set off, fire set, a fluid
        // poured.
        boolean spreads = "world.explosive".equals(kind)
                || (act == Act.USE_ITEM || act == Act.USE_BLOCK) && "blocks".equals(kind) && useSpreads(player.getMainHandItem());
        // Mounting someone's entity with empty hands, not sneaking, is a visit, as a command's ride onto it is
        // (Effect.visit): it changes nothing of theirs, so it is decided by the kind alone and never asks the owner. Any
        // other use (a bucket, a lead, a name tag, shears, a dye, opening its chest) may take or change it for good: asked.
        boolean mounts = act == Act.USE_ENTITY && player.getMainHandItem().isEmpty() && player.getOffhandItem().isEmpty()
                && !player.isShiftKeyDown();
        if (why == null && kind != null && (spreads || kind.startsWith("others.") && !mounts
                && gm.effects().table().undoable(kind) == ua.zentix.almighty.policy.effect.EffectTable.Undoable.NONE)) {
            why = gm.gate().unrestorableRefusal(agent, requester, kind);
        }
        if (why == null && act != Act.ATTACK && act != Act.USE_ENTITY) {
            why = gm.gate().actorRefusal(agent, requester, null, ua.zentix.almighty.policy.Node.BUILD, dim, at);
        }
        // G13: a bot's break or placement inside another request's hold, as a build there would be (409 busy).
        if (why == null && (act == Act.BREAK || act == Act.PLACE) && gm.consistency() != null
                && gm.gate().role(agent, requester) != ua.zentix.almighty.policy.Role.OWNER) {
            // Whose work it is: the mind whose program runs (the first listed), as the requester and agent above are its.
            java.util.Map<String, String> programs = new java.util.LinkedHashMap<>();
            bot.programs(programs);
            String mind = ua.zentix.almighty.scope.ScopePaths.mind(programs.isEmpty() ? bot.scope : programs.values().iterator().next());
            why = gm.consistency().heldAgainst(ua.zentix.almighty.world.Holds.owner(mind, requester, agent), dim, pos);
        }
        if (why == null) why = gm.claimRefusal(gm.gate().subject(agent, requester), requester, level, at[0], at[2], at[0], at[2]);
        // G124: what the act places or sets off is charged as a command placing it is (the hourly block quota, the
        // owner's blocks and explosives limits; all or nothing), so a bot is never a way around how much.
        // An explosion is charged once, when it is set off (lighting TNT, hitting a crystal, a bed or anchor that blows):
        // placing TNT or a crystal is a block or an item, not yet a blast (review of #542). The owner is never charged.
        // The crystal is named rather than the item tag #almighty:explosive: a TNT minecart set down stays charged as a blast.
        boolean explosive = "world.explosive".equals(kind) && act != Act.PLACE
                && !(act == Act.USE_BLOCK && player.getMainHandItem().getItem() == net.minecraft.world.item.Items.END_CRYSTAL);
        if (why == null && (act == Act.PLACE || explosive) && gm.gate().role(agent, requester) != ua.zentix.almighty.policy.Role.OWNER) {
            try {
                gm.gate().charge(agent, requester, new ua.zentix.almighty.policy.ContentLimits.Amounts(0, act == Act.PLACE ? 1 : 0, 0), explosive ? 1 : 0, 0);
            } catch (ua.zentix.almighty.bridge.RpcException e) {
                why = e.getMessage();
            }
        }
        if (why != null) refused(bot, act.name().toLowerCase(java.util.Locale.ROOT) + " at " + at[0] + " " + at[1] + " " + at[2], why, requester);
        return why;
    }

    /** G65: the block a bot places (in hand, or already where it lands) is an explosive one. */
    public static boolean explosivePlacement(net.minecraft.world.item.ItemStack held, net.minecraft.world.level.block.state.BlockState at) {
        return at.is(ua.zentix.almighty.policy.effect.EffectReader.EXPLOSIVE_BLOCK)
                || held.getItem() instanceof net.minecraft.world.item.BlockItem b && b.getBlock().defaultBlockState().is(ua.zentix.almighty.policy.effect.EffectReader.EXPLOSIVE_BLOCK);
    }

    /** Items that set fire or light TNT (flint and steel, a fire charge; listed, not vanilla's creeper tag, which mods widen for creepers). */
    public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> LIGHTERS = itemTag("lighters");
    /** Items whose use sets down an explosive (an end crystal, a TNT minecart). */
    public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> EXPLOSIVE_ITEMS = itemTag("explosive");
    /** Items whose use on a block changes it (G111: bone meal grows, axes strip, hoes till, shovels make paths). */
    public static final net.minecraft.tags.TagKey<net.minecraft.world.item.Item> CHANGES_BLOCKS = itemTag("changes_blocks");

    private static net.minecraft.tags.TagKey<net.minecraft.world.item.Item> itemTag(String path) {
        return net.minecraft.tags.TagKey.create(net.minecraft.core.registries.Registries.ITEM,
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(ua.zentix.almighty.Almighty.ID, path));
    }

    /**
     * G62: what using the held item on a block does, as a kind: lighting TNT ({@code #almighty:lighters} on it) or an
     * item in {@code #almighty:explosive} is {@code world.explosive}; a bucket, a lighter or an item in
     * {@code #almighty:changes_blocks} is {@code blocks}; anything else (food, a bow being drawn) null, play. A bed or
     * anchor that explodes is decided by the block ({@link Mc#explodesWhenUsed}). Buckets are read by class, not a tag:
     * every fluid's bucket (a mod's too) is one, and a tag would have to list each.
     */
    public static String useKind(net.minecraft.world.item.ItemStack held, net.minecraft.world.level.block.state.BlockState on) {
        boolean lighter = held.is(LIGHTERS);
        if (lighter && on.getBlock() instanceof net.minecraft.world.level.block.TntBlock) return "world.explosive";
        if (held.is(EXPLOSIVE_ITEMS)) return "world.explosive";
        if (lighter || held.getItem() instanceof net.minecraft.world.item.BucketItem || held.is(CHANGES_BLOCKS)) return "blocks";
        return null;
    }

    /**
     * Whether a use with {@code held} ({@link #useKind}'s {@code blocks}) sets down what changes the world on later ticks
     * by itself, as a command placing it does ({@code EffectReader.spreads}): fire from a lighter, a fluid from a full
     * bucket (lava, water, a fish's). Undo cannot take back its spread or flow.
     */
    public static boolean useSpreads(net.minecraft.world.item.ItemStack held) {
        var item = held.getItem();
        return held.is(LIGHTERS) || item instanceof net.minecraft.world.item.BucketItem && item != net.minecraft.world.item.Items.BUCKET;
    }

    /**
     * G62: damage a GM bot deals, directly or by what it shot, threw or lit (its arrows, potions, TNT it lit), decided
     * as its attack on that target is (others.harm on another player or what is theirs, the owner's row for harm undo
     * cannot restore). Null to let it through. Server thread, from the loaders' damage events.
     */
    public String damageRefusal(net.minecraft.world.entity.LivingEntity victim, net.minecraft.world.damagesource.DamageSource source) {
        net.minecraft.world.entity.Entity by = source.getEntity();
        if (!(by instanceof ServerPlayer p) || of(p) == null || by == victim || !(victim.level() instanceof net.minecraft.server.level.ServerLevel level)) {
            return null;
        }
        return refusal(p, Act.ATTACK, level, victim.blockPosition(), victim);
    }

    /**
     * A refused act (G64): the bot's inbox holds why and who can allow it, as a refused call's 403 says, and the player
     * the bot works for hears that plain line once a minute per bot.
     */
    void refused(Bot bot, String act, String why, java.util.UUID requester) {
        java.util.List<String> who = ua.zentix.almighty.policy.Nodes.deciders(ua.zentix.almighty.policy.Role.OWNER, requester);
        String plain = ua.zentix.almighty.policy.OwnerAsks.plain(why, who);
        bot.refused(act, plain);
        if (requester == null) return;
        long now = System.currentTimeMillis();
        Long last = toldRefused.get(bot.name());
        if (last != null && now - last < 60_000) return;
        ServerPlayer p = gm.server().getPlayerList().getPlayer(requester);
        if (p == null) return;
        toldRefused.put(bot.name(), now);
        p.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get("almighty.bot.refused", ua.zentix.almighty.feed.Inbox.lang(p), bot.name(), plain)
                .copy().withStyle(net.minecraft.ChatFormatting.GRAY, net.minecraft.ChatFormatting.ITALIC));
    }

    /** When each bot's requester was last told of a refused act (G64). */
    private final Map<String, Long> toldRefused = new java.util.HashMap<>();

    /** The kind the effect tables give command {@code literal} aimed at another player ({@code damage}, {@code ride}). */
    private String othersKind(String literal) {
        var m = gm.effects().table().lookup(List.of(literal));
        String kind = m == null ? null : m.entry().kind(ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS);
        return kind != null ? kind : literal.equals("damage") ? "others.harm" : "others.move";
    }

    /** Whether a bot is on its way in: its place loads or it logs in, both over ticks. */
    public boolean arriving() {
        return !waiting.isEmpty() || !joining.isEmpty();
    }

    /** Login destinations loaded or timed out; continuations (login) run after iteration. */
    private void places() {
        List<Runnable> after = new ArrayList<>();
        for (Iterator<Waiting> it = waiting.iterator(); it.hasNext(); ) {
            Waiting w = it.next();
            if (w.lease().isReady()) {
                it.remove();
                after.add(() -> w.ready().complete(w.lease()));
            } else if (tickNow() >= w.deadline() || w.lease().released() || w.lease().refusal() != null) {
                it.remove();
                String refusal = w.lease().refusal();
                w.lease().release();
                after.add(() -> w.ready().completeExceptionally(RpcException.unavailable(refusal != null
                        ? "Bot spawn position: " + refusal : "Bot spawn position did not load within " + PLACE_WAIT / 20 + " s")));
            }
        }
        after.forEach(Runnable::run);
    }

    /** Server shutdown: bots log out as players (saving, chat leave) before the server saves everyone else. */
    public void stop() {
        for (Waiting w : waiting) {
            w.lease().release();
            w.ready().completeExceptionally(RpcException.unavailable("The server is stopping"));
        }
        waiting.clear();
        held.forEach(h -> h.lease().release());
        held.clear();
        for (Bot bot : joining.values()) bot.disconnect(Component.translatable("multiplayer.disconnect.server_shutdown"));
        joining.clear();
        for (Bot bot : all()) {
            bot.disconnect(Component.translatable("multiplayer.disconnect.server_shutdown"));
            forget(bot);
        }
    }

    /** {@code unasked}: the server removed it by itself (kicked, quota spent), not a call: its owning mind hears it. */
    private void gone(Bot bot, boolean unasked) {
        // The bot left; it no longer needs its login destination chunks.
        if (!held.isEmpty()) held.removeIf(h -> {
            if (h.bot() != bot) return false;
            h.lease().release();
            return true;
        });
        if (!forget(bot)) return;
        JsonObject d = new JsonObject();
        d.addProperty("bot", bot.name);
        d.addProperty("event", "left");
        if (bot.leftReason() != null) d.addProperty("reason", bot.leftReason());
        if (bot.scope != null) d.addProperty("scope", bot.scope);
        if (unasked) d.addProperty("unasked", true);
        feed("bot", d);
    }

    private boolean forget(Bot bot) {
        unlabel(bot.name);
        byUuid.remove(bot.uuid);
        boolean removed = byName.remove(key(bot.name), bot);
        if (removed) names.remove(key(bot.name));
        return removed;
    }

    void feed(String type, JsonObject data) {
        gm.streams().append("game/" + type, ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.GmServer.typed(type, data));
    }

    long tickNow() {
        return gm.server().getTickCount();
    }

    // --- Markers and name protection: the loader calls these from its name and login events ---

    private static Bot botOf(net.minecraft.world.entity.player.Player player) {
        if (!(player instanceof ServerPlayer sp)) return null;
        GmServer gm = GmServer.of(Mc.server(sp));
        return gm == null ? null : gm.bots().of(sp);
    }

    private static Component marked(Component name) {
        // Beside the name, not around it: the name keeps its own colour (its team's) and takes nothing from the marker.
        return Component.empty().append(Component.literal(marker() + " ").withStyle(ChatFormatting.GRAY)).append(name);
    }

    /**
     * The marker shown before a bot's name; a blank setting is the default (G60): the label is lifted only per bot
     * through the {@code bots.disguise} row, which the players it concerns are told of, never for all bots by a config
     * line nobody sees.
     */
    public static String marker() {
        String m = GmConfig.BOTS_MARKER.get();
        return m == null || m.isBlank() || !visibleMarker(m) ? "[bot]" : m;
    }

    /**
     * G96: a marker players can read and never take for the server or a GM: at most 24 characters, a letter or digit,
     * no formatting, control or invisible characters, never spelling the server's marker or the mod's name.
     */
    public static boolean visibleMarker(String m) {
        if (m.length() > 24 || m.indexOf('§') >= 0 || m.codePoints().noneMatch(Character::isLetterOrDigit)) return false;
        if (m.codePoints().anyMatch(c -> Character.isISOControl(c) || Character.getType(c) == Character.FORMAT
                || Character.getType(c) == Character.PRIVATE_USE || Character.getType(c) == Character.UNASSIGNED)) return false;
        // Read as forged text is read (look-alike letters, accents, separators): the marker word, a GM speaking.
        if (ua.zentix.almighty.policy.Forgery.text(m, true) != null) return false;
        // Kept beside Forgery's spelling check, not in it: the mod's Russian name is refused only where the marker stands
        // (before a name, where the server's own label goes); Russian chat may name the mod.
        return !m.toLowerCase(java.util.Locale.ROOT).replaceAll("[^\\p{L}]", "").contains("алмайти");
    }

    /**
     * The scoreboard team whose prefix is the marker (G76): clients draw a player's floating nametag from its profile
     * name and team, never from the server's display name, so a marked bot wears the marker over its head only through
     * a team (vanilla's own way to decorate a nametag). A bot already in a team of the owner's keeps it.
     */
    static final String TEAM = "almighty_bots";

    /**
     * The marker over a marked bot's head (G76, G90): a bot in no team joins {@link #TEAM}, whose prefix is the marker,
     * put back if a command emptied it: the label is a default only the {@code bots.disguise} row lifts, per bot, by
     * spawning it unmarked. In another team its tab line and chat name still carry the marker. Server thread.
     */
    private void labelOverHead(Bot bot, String name) {
        if (!bot.marked) return;
        var board = gm.server().getScoreboard();
        var team = board.getPlayerTeam(TEAM);
        if (team == null) team = board.addPlayerTeam(TEAM);
        Component prefix = Component.literal(marker() + " ").withStyle(ChatFormatting.GRAY);
        if (!team.getPlayerPrefix().equals(prefix)) team.setPlayerPrefix(prefix);
        if (team.getNameTagVisibility() != net.minecraft.world.scores.Team.Visibility.ALWAYS) team.setNameTagVisibility(net.minecraft.world.scores.Team.Visibility.ALWAYS);
        if (board.getPlayersTeam(name) == null) board.addPlayerToTeam(name, team);
    }

    void unlabel(String name) {
        var board = gm.server().getScoreboard();
        var team = board.getPlayerTeam(TEAM);
        if (team != null && board.getPlayersTeam(name) == team) board.removePlayerFromTeam(name, team);
    }

    /** Whether the marker team labels this player already (its prefix shows in chat names too). */
    private static boolean labelled(net.minecraft.world.entity.player.Player player) {
        var team = Mc.server((ServerPlayer) player).getScoreboard().getPlayersTeam(player.getScoreboardName());
        return team != null && team.getName().equals(TEAM) && team.getPlayerPrefix().getString().contains(marker());
    }

    /** Tab line: marker before the name; null leaves the line as it is. */
    public static Component tabName(net.minecraft.world.entity.player.Player player, Component current) {
        Bot bot = botOf(player);
        if (bot == null || !bot.marked) return null;
        return marked(current != null ? current : player.getName());
    }

    /** Name in chat and server messages (join, death), with a marker, as the bot's team is now. */
    static Component displayName(BotPlayer player, Component current) {
        Bot bot = botOf(player);
        // The marker team's prefix already marks the name in chat (G76): never twice.
        return bot == null || !bot.marked || labelled(player) ? current : marked(current);
    }

    /** A real player logged in with a bot's name: the bot leaves; no two players on the server share a name. */
    public static void onLogin(ServerPlayer player) {
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm == null || gm.bots().of(player) != null) return;
        Bot bot = gm.bots().find(Mc.name(player.getGameProfile()));
        if (bot != null) gm.bots().remove(bot, "gave the name up to player " + Mc.name(player.getGameProfile()));
        // A real player never wears the bot marker (a name left in the team by a crash, G76 review).
        gm.bots().unlabel(player.getScoreboardName());
    }

    /** A player's name and UUID from the server's profile cache by name, or null; never asks Mojang. Any thread. */
    public static GameProfile cachedProfile(net.minecraft.server.MinecraftServer server, String name) {
        return ProfileCache.byName(Mc.profileCache(server), name);
    }

    /**
     * Server profile cache ({@code usercache.json}): player login writes "name to UUID", and commands by name
     * ({@code /op}, {@code /whitelist add}, {@code /ban}) read the UUID there. A bot removes its entry afterward,
     * restoring the previous entry for that name. No public API, so reflect cache fields; on failure, log a warning
     * and let the bot log in as is.
     */
    static final class ProfileCache {
        /** Set last, once the others are: read from any thread. */
        private static volatile Field byNameField;
        private static Field byUuidField, profileField;
        private static volatile boolean broken;

        record Snapshot(GameProfileCache cache, String name, UUID uuid, Object byName, Object byUuid) {
            @SuppressWarnings("unchecked")
            void restore() {
                if (cache == null) return;
                try {
                    Map<String, Object> names = (Map<String, Object>) byNameField.get(cache);
                    Map<UUID, Object> uuids = (Map<UUID, Object>) byUuidField.get(cache);
                    if (byName != null) names.put(name, byName);
                    else names.remove(name);
                    if (byUuid != null) uuids.put(uuid, byUuid);
                    else uuids.remove(uuid);
                    cache.save();
                } catch (ReflectiveOperationException | RuntimeException e) {
                    LOG.warn("Profile cache: the entry of bot {} was not removed", name, e);
                }
            }
        }

        private static boolean ready() {
            if (broken) return false;
            if (byNameField != null) return true;
            try {
                byUuidField = ua.zentix.almighty.platform.Reflect.field(GameProfileCache.class, "profilesByUUID");
                Class<?> info = Class.forName(GameProfileCache.class.getName() + "$GameProfileInfo");
                //? if >=26.1 {
                /*profileField = ua.zentix.almighty.platform.Reflect.field(info, "nameAndId");
                *///?} else {
                profileField = ua.zentix.almighty.platform.Reflect.field(info, "profile");
                //?}
                byNameField = ua.zentix.almighty.platform.Reflect.field(GameProfileCache.class, "profilesByName");
                return true;
            } catch (ReflectiveOperationException | RuntimeException e) {
                broken = true;
                byNameField = null;
                LOG.warn("Profile cache unavailable: bots will stay in usercache.json", e);
                return false;
            }
        }

        @SuppressWarnings("unchecked")
        static Snapshot snapshot(GameProfileCache cache, String name, UUID uuid) {
            if (cache == null || !ready()) return new Snapshot(null, name, uuid, null, null);
            try {
                String key = name.toLowerCase(Locale.ROOT);
                Object n = ((Map<String, Object>) byNameField.get(cache)).get(key);
                Object u = ((Map<UUID, Object>) byUuidField.get(cache)).get(uuid);
                return new Snapshot(cache, key, uuid, n, u);
            } catch (ReflectiveOperationException e) {
                return new Snapshot(null, name, uuid, null, null);
            }
        }

        /** Profile by name from cache, without a Mojang request (unlike some {@code GameProfileCache.get(name)} calls). */
        @SuppressWarnings("unchecked")
        static GameProfile byName(GameProfileCache cache, String name) {
            if (cache == null || !ready()) return null;
            try {
                Object info = ((Map<String, Object>) byNameField.get(cache)).get(name.toLowerCase(Locale.ROOT));
                //? if >=26.1 {
                /*if (info == null) return null;
                var known = (net.minecraft.server.players.NameAndId) profileField.get(info);
                return new GameProfile(known.id(), known.name());
                *///?} else {
                return info == null ? null : (GameProfile) profileField.get(info);
                //?}
            } catch (ReflectiveOperationException | RuntimeException e) {
                return null;
            }
        }
    }
}
