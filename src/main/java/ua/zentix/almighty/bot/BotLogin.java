package ua.zentix.almighty.bot;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.authlib.GameProfile;
import com.mojang.authlib.properties.Property;
import com.mojang.logging.LogUtils;
import com.mojang.util.UndashedUuid;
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
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.engine.behavior.PathingBehavior;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.platform.Reflect;
import ua.zentix.almighty.policy.ConfigFiles;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Dims;

import java.lang.reflect.Field;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/**
 * How a bot comes into the world: the checks, its skin, the mods' pre-login step, its place loaded, then vanilla's own
 * login. A bot cannot take a real player's UUID (its own comes from its name in its own namespace); unless the caller holds
 * {@code almighty.bots.disguise} it is always marked and cannot take the name or skin of a player known to the server
 * (online, whitelisted, operator, profile cache). Server thread except parameter parsing.
 */
public final class BotLogin {
    private static final Logger LOG = LogUtils.getLogger();
    /** A name commands recognize as a player name ({@code /tp Pilot_1}). */
    private static final Pattern NAME = Pattern.compile("[A-Za-z0-9_]{3,16}");
    /**
     * Login destination loading deadline, in ticks from the start of the login, and the least a slow login leaves for it:
     * together under the bridge's own timeout, so the agent reads the real reason.
     */
    private static final int PLACE_WAIT = 20 * 30, PLACE_WAIT_MIN = 20 * 10;

    /** Ticks the place stays held once the bot is there: the player's own ticket is queued. */
    private static final int HOLD_AFTER = 100;

    /** A bot whose place is loading. */
    private record Waiting(Areas.Lease lease, long deadline, CompletableFuture<Areas.Lease> ready) {}

    /** The place of a bot that is there, held until {@code until} or its logout. */
    private record Held(Bot bot, Areas.Lease lease, long until) {}

    private final GmServer gm;
    private final Bots bots;
    /** On their way in, by name key, from their pre-login step until they are in the world or failed. */
    private final Map<String, Bot> joining = new HashMap<>();
    private final List<Waiting> waiting = new ArrayList<>();
    private final List<Held> held = new ArrayList<>();

    BotLogin(GmServer gm, Bots bots) {
        this.gm = gm;
        this.bots = bots;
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
        Caller caller = Dispatch.current();
        String by = caller.name();
        // The scope of the call that spawns it, while it is still known (the login continues in later stages).
        String scope = gm.scopes().here();
        // And the stop count then: the login stages run as futures, where no change is current to fence them.
        long seq = gm.scopes().seq();
        return gm.onMain(() -> {
            check(spec, caller);
            notJoining(spec);
            // The first minute up front: an agent whose bot minutes are used up gets 429 before anything loads.
            if (spec.meter() != null) bots.chargeMinute(spec.meter());
            return spec;
        }).thenCompose(s -> s.skinOf() == null
                ? CompletableFuture.completedFuture(Optional.ofNullable(s.textures()))
                : Mc.fetchProfile(gm.server(), s.skinOf())
                        .handle((profile, e) -> profile == null ? Optional.<Property>empty()
                                : profile.flatMap(p -> Mc.properties(p).get("textures").stream().findFirst())))
                .thenCompose(textures -> gm.onMain(() -> {
                    check(spec, caller);
                    if (scope != null && gm.scopes().stoppedSince(scope, seq)) throw Scopes.refusal(scope);
                    return login(spec, textures.orElse(null));
                })).thenCompose(login -> login).thenCompose(bot -> gm.onMain(() -> prepare(bot, spec))
                .thenCompose(ready -> ready).thenCompose(lease -> gm.onMain(() -> {
                    try {
                        check(spec, caller);
                        // A stop of its scope while the bot was on its way: it never logs in.
                        if (scope != null && gm.scopes().stoppedSince(scope, seq)) throw Scopes.refusal(scope);
                        PathingBehavior.warm();
                        place(bot, spec);
                        bot.spawner = by;
                        bot.spawnedFor = caller.requester();
                        bot.scope = scope;
                        joining.remove(Bots.key(spec.name()), bot);
                    } catch (RpcException | RuntimeException e) {
                        if (lease != null) lease.release();
                        throw e;
                    }
                    // The player's own ticket retains chunks afterward; it is queued, so keep the lease a little longer.
                    if (lease != null) held.add(new Held(bot, lease, bots.tickNow() + HOLD_AFTER));
                    JsonObject out = bot.describe(0);
                    if (spec.skinOf() != null && Mc.properties(bot.profile).get("textures").isEmpty()) out.addProperty("skin", "skin \"" + spec.skinOf() + "\" not found: default skin");
                    return out;
                })).whenComplete((out, e) -> {
                    // Passed the login but never joined: its connection closes, which tells mods holding its data.
                    if (e != null) gm.onMain(() -> {
                        joining.remove(Bots.key(spec.name()), bot);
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
        if (joining.containsKey(Bots.key(spec.name()))) throw RpcException.conflict("Bot " + spec.name() + " is already joining");
    }

    /** How long mods may hold a bot's login, in seconds: as long as vanilla gives a player's (600 ticks). */
    private static final int LOGIN_WAIT = 30;
    private static volatile int loginWait = LOGIN_WAIT;

    /** GameTest: the wait in seconds, so that no test lasts as long; 0 puts the real one back. */
    public static void testLoginWait(int seconds) {
        loginWait = seconds == 0 ? LOGIN_WAIT : seconds;
    }

    /**
     * A new bot through the loader's pre-login step ({@code Platform.preLogin}), where mods load a player's data off the
     * server thread before the player is in the world, or refuse them: the refusal fails the spawn with its reason.
     * Server thread.
     */
    private CompletableFuture<Bot> login(Spec spec, Property textures) throws RpcException {
        notJoining(spec);
        Bot bot = new Bot(bots, Mc.profile(Bots.uuid(spec.name()), spec.name(), textures), spec.marker(), spec.autoRespawn());
        bot.loginTick = bots.tickNow();
        joining.put(Bots.key(spec.name()), bot);
        CompletableFuture<Void> steps = preLogin(bot);
        int wait = loginWait;
        return CompletableFuture.anyOf(steps, bot.connection().ended()).orTimeout(wait, TimeUnit.SECONDS)
                .handle((ok, e) -> gm.onMain(() -> {
                    // Refused or timed out: nothing waits for the mods any longer.
                    steps.cancel(false);
                    try {
                        refused(bot);
                        if (e != null) throw failure(spec, e, wait);
                        return bot;
                    } catch (RpcException refusal) {
                        joining.remove(Bots.key(spec.name()), bot);
                        bot.disconnect(Component.literal("failed to join"));
                        throw refusal;
                    }
                })).thenCompose(joined -> joined);
    }

    private CompletableFuture<Void> preLogin(Bot bot) {
        try {
            return Platform.get().preLogin(gm.server(), bot.connection(), bot.profile, clientInformation());
        } catch (RuntimeException e) {
            return CompletableFuture.failedFuture(e);
        }
    }

    /** What the agent reads when a mod's part of the login failed or took too long. */
    private static RpcException failure(Spec spec, Throwable e, int wait) {
        Throwable why = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        if (why instanceof TimeoutException) {
            return RpcException.unavailable("Bot " + spec.name() + " did not join: a mod held its login for over " + wait + " s");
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
        waiting.add(new Waiting(lease, Math.max(bot.loginTick + PLACE_WAIT, bots.tickNow() + PLACE_WAIT_MIN), ready));
        return ready;
    }

    private void check(Spec spec, Caller caller) throws RpcException {
        MinecraftServer server = gm.server();
        if (bots.find(spec.name()) != null) throw RpcException.conflict("Bot " + spec.name() + " is already online");
        if (bots.size() >= GmConfig.BOTS_MAX.get()) throw RpcException.conflict("Already " + bots.size() + " bots: that is the bots.max limit in " + ConfigFiles.SETTINGS_WHERE);
        if (server.getPlayerList().getPlayerByName(spec.name()) != null) throw RpcException.conflict("Player " + spec.name() + " is online: a bot cannot take their name");
        String disguise = disguise(spec);
        // The console and in-process callers act as the owner, who holds every row.
        if (disguise != null && caller != null && caller.agent() != null
                && !gm.gate().holds(caller.agent().name(), caller.requester(), Node.BOTS_DISGUISE)) {
            RpcException e = new RpcException(403, "policy", "Not allowed: " + Node.BOTS_DISGUISE.key() + " (" + disguise
                    + "): bots are labelled on this server; the owner lifts it in config/almighty/rights/");
            e.detail("node", Node.BOTS_DISGUISE.key());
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
            if (!(p instanceof BotPlayer) && Mc.name(p.getGameProfile()).equalsIgnoreCase(name)) return true;
        }
        for (String n : server.getPlayerList().getWhiteListNames()) if (n.equalsIgnoreCase(name)) return true;
        for (String n : server.getPlayerList().getOpNames()) if (n.equalsIgnoreCase(name)) return true;
        GameProfile cached = Mc.cachedProfile(server, name);
        return cached != null && !Mc.id(cached).equals(Bots.uuid(name));
    }

    /** UUID known to the server: online player (not a bot), whitelist, operators, profile cache. */
    private boolean knownId(UUID id) {
        if (id == null || bots.has(id)) return false;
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
        CommonListenerCookie cookie = Platform.get().cookie(profile, info);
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
            Platform.get().playerLoaded(player);
            player.snapTo(pos, rot.x, rot.y);
        }
        *///?} else {
        // Like player login (getPlayerForLogin): use the Overworld; the constructor searches near spawn, while in another
        // dimension with a sky it would search by loading chunks synchronously in the tick.
        ServerPlayer player = new BotPlayer(server, server.overworld(), profile, info);
        //?}
        bot.meter = spec.meter();
        // Before login: the tab name is computed during login, and the event must already know the bot.
        bots.add(bot);
        ProfileCache.Snapshot cache = ProfileCache.snapshot(Mc.profileCache(server), spec.name(), Mc.id(profile));
        // Before login too: the join line and the name the loader caches at login already see the team's marker.
        BotLabels.overHead(server, bot);
        try {
            Logins.vouch(bot.connection(), profile);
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
            bots.forget(bot);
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
            bots.forget(bot);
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

    void tick() {
        if (!waiting.isEmpty()) places();
        if (!held.isEmpty()) release(h -> bots.tickNow() >= h.until());
    }

    /** The bot left: it no longer needs its place. */
    void left(Bot bot) {
        if (!held.isEmpty()) release(h -> h.bot() == bot);
    }

    private void release(Predicate<Held> which) {
        held.removeIf(h -> {
            if (!which.test(h)) return false;
            h.lease().release();
            return true;
        });
    }

    /** Whether a bot is on its way in: its place loads or it logs in, both over ticks. */
    boolean arriving() {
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
            } else if (bots.tickNow() >= w.deadline() || w.lease().released() || w.lease().refusal() != null) {
                it.remove();
                String refusal = w.lease().refusal();
                w.lease().release();
                after.add(() -> w.ready().completeExceptionally(RpcException.unavailable(refusal != null
                        ? "Bot spawn position: " + refusal : "Bot spawn position did not load within " + PLACE_WAIT / 20 + " s")));
            }
        }
        after.forEach(Runnable::run);
    }

    void stop() {
        for (Waiting w : waiting) {
            w.lease().release();
            w.ready().completeExceptionally(RpcException.unavailable("The server is stopping"));
        }
        waiting.clear();
        held.forEach(h -> h.lease().release());
        held.clear();
        for (Bot bot : joining.values()) bot.disconnect(Component.translatable("multiplayer.disconnect.server_shutdown"));
        joining.clear();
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
        private static Field byUuidField;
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
                byUuidField = Reflect.field(GameProfileCache.class, "profilesByUUID");
                byNameField = Reflect.field(GameProfileCache.class, "profilesByName");
                return true;
            } catch (RuntimeException e) {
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
    }
}
