package ua.zentix.almighty.bot;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.network.chat.Component;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmConfig;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.flow.Flow;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;
import ua.zentix.almighty.work.Budget;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Predicate;
import java.util.function.ToLongFunction;
import java.util.stream.Collectors;

/**
 * Bots for one server run: who is here, their ticks, their programs and their end. They come in through {@link BotLogin},
 * act in the world by {@link BotActs} and are told from people by {@link BotLabels}. A bot yields its name to a player
 * logging in with it. Server thread except where said.
 */
public final class Bots {
    static final int MINUTE_TICKS = 1200;

    private final GmServer gm;
    private final BotLogin login;
    private final BotActs acts;
    private final Map<String, Bot> byName = new LinkedHashMap<>();
    /** Names of the bots, readable from any thread (the gate tells a bot's eyes from a player's). */
    private final Set<String> names = ConcurrentHashMap.newKeySet();
    private final Map<UUID, Bot> byUuid = new HashMap<>();
    /** Bot ticks in turns within the budget (#654). */
    private final Turns turns = new Turns();

    public Bots(GmServer gm) {
        this.gm = gm;
        login = new BotLogin(gm, this);
        acts = new BotActs(gm, this);
    }

    /** What decides a bot's acts in the world. */
    public BotActs acts() {
        return acts;
    }

    /** Bot login; any thread. */
    public CompletableFuture<JsonObject> spawn(BotLogin.Spec spec) {
        return login.spawn(spec);
    }

    /** Whether a bot is on its way in. */
    public boolean arriving() {
        return login.arriving();
    }

    void add(Bot bot) {
        byName.put(key(bot.name), bot);
        names.add(key(bot.name));
        byUuid.put(bot.uuid, bot);
    }

    int size() {
        return byName.size();
    }

    boolean has(UUID id) {
        return byUuid.containsKey(id);
    }

    /**
     * Bot UUID: from its name in its own namespace, distinct from real (v4) and offline player UUIDs
     * ({@code OfflinePlayer:<name>}). Independent of the mod id: a bot with the same name finds its data after a mod rename.
     */
    public static UUID uuid(String name) {
        return UUID.nameUUIDFromBytes(("AgentBot:" + name.toLowerCase(Locale.ROOT)).getBytes(StandardCharsets.UTF_8));
    }

    static String key(String name) {
        return name.toLowerCase(Locale.ROOT);
    }

    public Bot find(String name) {
        return byName.get(key(name));
    }

    public Bot get(String name) throws RpcException {
        Bot bot = find(name);
        if (bot == null) throw RpcException.notFound("No bot " + name + " (bots: " + byName.values().stream().map(Bot::name).collect(Collectors.joining(", ")) + ")");
        return bot;
    }

    void chargeMinute(String agent) throws RpcException {
        // A row of the rights table's how_much column ([quotas] bot_minutes), charged like every other amount.
        gm.charges().chargeCounters(agent, null, Map.of("bot_minutes", 1L));
    }

    /**
     * Whether who gave a program may see other players wherever they are, as {@code player} and {@code entities} ask; through
     * the mind whose scope it joined, what that mind was denied it is denied here too.
     */
    boolean seesPlayers(String agent, UUID requester, String scope) {
        return agent == null || ua.zentix.almighty.bridge.Agents.RESERVED.equals(agent) || gm.gate().holds(agent, requester, Node.OBSERVE_PLAYERS, ua.zentix.almighty.scope.ScopePaths.mind(scope));
    }

    /** Whether a program of theirs acts with the owner's rights, as a call would. */
    boolean owner(String agent, UUID requester, String mind) {
        if (agent == null || ua.zentix.almighty.bridge.Agents.RESERVED.equals(agent)) return true;
        var subject = gm.gate().subject(agent, requester, mind);
        return subject != null && subject.role() == ua.zentix.almighty.policy.Role.OWNER;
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
    public List<String> removeIn(Predicate<String> in, String why) {
        List<String> gone = new ArrayList<>();
        for (Bot bot : all()) {
            if (!in.test(bot.scope)) continue;
            remove(bot, why);
            gone.add(bot.name());
        }
        return gone;
    }

    /** A scope's stop (server thread): its programs on any bot end. Returns them as {@code <bot>#<id>}. */
    public List<String> cancelProgramsIn(Predicate<String> in, String why) {
        List<String> ended = new ArrayList<>();
        for (Bot bot : all()) ended.addAll(bot.cancelIn(in, why));
        return ended;
    }

    /** Bots by name with the scope each joined; with {@code programs}, their programs ({@code <bot>#<id>}) instead. */
    public Map<String, String> scoped(boolean programs) {
        Map<String, String> out = new LinkedHashMap<>();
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
    public CompletableFuture<JsonElement> act(String name, JsonArray actions, boolean replace, int waitSeconds, JsonObject params) throws RpcException {
        Flow<Program.Leaf> steps = Program.parse(actions);
        Caller caller = Dispatch.current();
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
     * Another agent's bot: driving it needs bots.admin, as spawning a creative one does; otherwise any
     * agent could drive an owner's creative bot or take an autopilot off its aircraft. One agent's bots answer everyone
     * it talks to ("bot, follow me"), whoever they were spawned for: a program holds the driver's own rights, and only
     * removing the bot follows whose it is (#577, {@code Gate.requireOwn}).
     */
    private Bot drivable(Bot bot, Caller caller, JsonObject params) throws RpcException {
        if (caller.agent() != null && !bot.spawner.equals(caller.name())) {
            gm.gate().require(caller, params, Node.BOTS_ADMIN, "drive " + bot.name() + ", spawned by " + bot.spawner);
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
        login.tick();
        if (byName.isEmpty()) return;
        // Once a second the marked bots' label is put back if a command took it off, or their own team is gone.
        if (tickNow() % 20 == 0) for (Bot bot : byName.values()) if (bot.online()) BotLabels.overHead(gm.server(), bot);
        List<Bot> online = new ArrayList<>();
        for (Bot bot : all()) {
            // A bot spawned below owner costs its agent a minute of bot_minutes per online minute; when they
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
        ToLongFunction<Bot> cost = testCost;
        long[] extra = {0};
        Budget budget = new Budget(() -> System.nanoTime() + extra[0], budgetNanos());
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

    /** The bots' time per tick: {@code bots.ms_per_tick}, fixed (no slow-down on lag: Artem, 20.12.2026). */
    private long budgetNanos() {
        return (long) (GmConfig.BOTS_MS_PER_TICK.get() * 1_000_000L);
    }

    /** GameTest: extra nanoseconds a bot's tick counts as (a heavy bot without a heavy world); null when none. */
    private volatile ToLongFunction<Bot> testCost;

    /** GameTest: count each tick of a bot as {@code cost} more nanoseconds of the budget; null to stop. */
    public void testCost(ToLongFunction<Bot> cost) {
        testCost = cost;
    }

    /** Server shutdown: bots log out as players (saving, chat leave) before the server saves everyone else. */
    public void stop() {
        login.stop();
        for (Bot bot : all()) {
            bot.disconnect(Component.translatable("multiplayer.disconnect.server_shutdown"));
            forget(bot);
        }
    }

    /** {@code unasked}: the server removed it by itself (kicked, quota spent), not a call: its owning mind hears it. */
    private void gone(Bot bot, boolean unasked) {
        login.left(bot);
        if (!forget(bot)) return;
        JsonObject d = new JsonObject();
        d.addProperty("bot", bot.name);
        d.addProperty("event", "left");
        if (bot.leftReason() != null) d.addProperty("reason", bot.leftReason());
        if (bot.scope != null) d.addProperty("scope", bot.scope);
        if (!bot.ownReason()) Words.unknown(d, "reason");
        if (unasked) d.addProperty("unasked", true);
        feed("bot", d);
    }

    boolean forget(Bot bot) {
        BotLabels.remove(gm.server(), bot.name);
        byUuid.remove(bot.uuid);
        boolean removed = byName.remove(key(bot.name), bot);
        if (removed) names.remove(key(bot.name));
        return removed;
    }

    void feed(String type, JsonObject data) {
        gm.streams().append("game/" + type, Streams.Source.SERVER, GmServer.typed(type, data));
    }

    long tickNow() {
        return gm.server().getTickCount();
    }

    /** A real player logged in with a bot's name: the bot leaves; no two players on the server share a name. */
    public static void onLogin(ServerPlayer player) {
        GmServer gm = GmServer.of(Mc.server(player));
        if (gm == null || gm.bots().of(player) != null) return;
        Bot bot = gm.bots().find(Mc.name(player.getGameProfile()));
        if (bot != null) gm.bots().remove(bot, "gave the name up to player " + Mc.name(player.getGameProfile()));
        // A real player never wears the bot marker (a name left in the team by a crash).
        BotLabels.remove(Mc.server(player), player.getScoreboardName());
    }
}
