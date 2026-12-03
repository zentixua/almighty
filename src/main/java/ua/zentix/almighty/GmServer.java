package ua.zentix.almighty;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.world.level.storage.LevelResource;
import org.slf4j.Logger;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Bridge;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.audit.Audit;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.audit.Pause;
import ua.zentix.almighty.feed.Feed;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.mcp.Mcp;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.policy.Decisions;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Policies;
import ua.zentix.almighty.policy.Policy;
import ua.zentix.almighty.policy.Tickets;
import ua.zentix.almighty.policy.DenyList;
import ua.zentix.almighty.rules.Rules;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.work.Jobs;
import ua.zentix.almighty.work.LagGuard;
import ua.zentix.almighty.world.Areas;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import com.google.gson.JsonArray;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Queue;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;
import java.util.function.LongSupplier;

/**
 * The game master for one server run: feed, job queue, chunks and bridge. Lives from {@code ServerStartedEvent} to
 * {@code ServerStoppedEvent}; each singleplayer world gets its own instance.
 */
public final class GmServer {
    private static final Logger LOG = LogUtils.getLogger();
    private static volatile GmServer current;

    /**
     * The jobs' clock: real time plus an offset that only grows, so it never runs backwards. While a GameTest holds
     * the test clock ({@link #testClock}), each reading also adds 1 ms to the offset: GameTest ticks run without
     * pauses, so a job slices by readings, a few portions per tick, whatever the machine's speed. A hold ends when its
     * test releases it or at its end tick, so a failed test (whose cleanup never runs) cannot leave every later
     * test's jobs crawling, and concurrent tests never restore each other's clock (26.x runs batches side by side).
     */
    public static long jobNanos() {
        long now = System.nanoTime();
        if (TEST_HOLDS.isEmpty()) return now + TEST_OFFSET.get();
        int tick = testTick;
        TEST_HOLDS.values().removeIf(until -> until < tick);
        return now + (TEST_HOLDS.isEmpty() ? TEST_OFFSET.get() : TEST_OFFSET.addAndGet(1_000_000L));
    }

    private static final java.util.concurrent.atomic.AtomicLong TEST_OFFSET = new java.util.concurrent.atomic.AtomicLong();
    private static final java.util.Map<Object, Integer> TEST_HOLDS = new java.util.concurrent.ConcurrentHashMap<>();
    private static volatile int testTick;

    /** GameTest: hold the 1 ms-per-reading job clock for at most {@code ticks} ticks; release it with the token. */
    public static Object testClock(int ticks) {
        Object token = new Object();
        TEST_HOLDS.put(token, testTick + ticks);
        return token;
    }

    public static void releaseTestClock(Object token) {
        TEST_HOLDS.remove(token);
    }

    /** Whether any test holds the clock now (expired holds dropped). */
    public static boolean testClockHeld() {
        int tick = testTick;
        TEST_HOLDS.values().removeIf(until -> until < tick);
        return !TEST_HOLDS.isEmpty();
    }

    /** Whether this hold is still live. */
    public static boolean testClockHeldBy(Object token) {
        testClockHeld();
        return TEST_HOLDS.containsKey(token);
    }
    /** {@code config/almighty} of the running server (policy, agents). */
    private static Path configDir;

    private final MinecraftServer server;
    private final Feed feed = new Feed();
    private final Jobs jobs;
    private final Areas areas;
    /** Shared by all scripts and rules until server shutdown (the {@code state} variable); server thread only. */
    private final Map<String, Object> state = new LinkedHashMap<>();
    private final Rules rules;
    private final Bots bots;
    private final ua.zentix.almighty.policy.effect.Effects effects;
    private final ua.zentix.almighty.audit.StrikeShots strikeShots;
    private final Dispatch dispatch;
    private final Tickets tickets = new Tickets(System::currentTimeMillis);
    /** Players' requests as leased work items (scaling X1). */
    private final ua.zentix.almighty.feed.Requests requests;
    /** The GM's memory of players, agreements, acts and projects (scaling X1, the study's E′). */
    private final ua.zentix.almighty.memory.Memory memory;
    private final Inbox inbox;
    private final ua.zentix.almighty.feed.Status status;
    private final ua.zentix.almighty.feed.Receipts receipts = new ua.zentix.almighty.feed.Receipts(System::currentTimeMillis);
    private final ua.zentix.almighty.feed.Mutes mutes;
    private final Pause pause;
    private final ua.zentix.almighty.policy.rights.Usage usage = new ua.zentix.almighty.policy.rights.Usage(System::currentTimeMillis);
    private final ua.zentix.almighty.bridge.CallRate callRate = new ua.zentix.almighty.bridge.CallRate(System::currentTimeMillis);
    private final ua.zentix.almighty.policy.Roles roles;
    private final ua.zentix.almighty.world.Claims claims = ua.zentix.almighty.compat.Compat.claims();
    private final Journal journal;
    private final ua.zentix.almighty.documents.DocumentChanges documents;
    private final ua.zentix.almighty.rules.RuleUndo ruleUndo;
    /** Memory the GM wrote in a change (agreements, observations, projects), undone by the inverse (G7). */
    private final ua.zentix.almighty.audit.ChangeLists memoryUndo;
    /** Box holds and the global lane (VISION V22): requests never silently overwrite each other. */
    private final ua.zentix.almighty.world.Consistency consistency;
    private final Policies policies;
    private final Gate gate;
    private final Decisions decisions;
    private ua.zentix.almighty.policy.ConfigFiles files;
    /** Resource packs on players (E6.6): {@code <world>/almighty/packs.json}, pushed on change and on join. */
    private ua.zentix.almighty.packs.Packs packs;
    /** The house norms of this world (feedback F11). */
    private final ua.zentix.almighty.knowledge.Norms norms;
    /** The profiles and the world's choice (feedback F11). */
    private final ua.zentix.almighty.policy.Profiles.Loaded profiles;
    private final ua.zentix.almighty.policy.rights.LiveTable rights;
    /** The owner's method defaults ({@code config/almighty/rights/}, E2.3). */
    private final Path rightsDir;
    private static final java.util.Set<String> PAUSE_ALLOWS = java.util.Set.of("cancel", "area.release", "rule.remove", "bot.remove");
    private final Audit audit;
    private Bridge bridge;
    private Mcp mcp;
    private long lastTick;
    /** World calls from bridge threads, run at tick end under the GM budget ({@link #runWorldCalls}). */
    private final Queue<Runnable> worldCalls = new ConcurrentLinkedQueue<>();
    private final LagGuard lagGuard = new LagGuard();
    /** E6.2: the GM's reload and datapack enable|disable, off the server thread; each run ends in a reload feed event. */
    private final ua.zentix.almighty.act.Reloads reloads;
    /** E6.3: the GM's datapacks, documents of the world's store written out to {@code <world>/datapacks}. */
    private final ua.zentix.almighty.packs.DataPacks dataPacks;
    private volatile boolean stopped;
    /** A drain of world calls is queued with the server's task queue (runs between ticks). */
    private final java.util.concurrent.atomic.AtomicBoolean drainQueued = new java.util.concurrent.atomic.AtomicBoolean();
    /** World-call time spent since this tick started (server thread only). */
    private long usedThisTick;
    /** Server thread: waits out a world call that ran past the tick length (BUG-329). */
    private final ua.zentix.almighty.work.Pacer pacer = new ua.zentix.almighty.work.Pacer();
    /**
     * Whether queued calls are paced: only where vanilla's watchdog runs, a dedicated server (Fabric's GameTest server
     * reports itself dedicated, so it is named). GameTest and single-player have no watchdog, and on 26.x GameTests run
     * side by side: the server's own heavy ticks would hold the queue far past a test's timeout (BUG-329's CI run).
     */
    private final boolean paced;
    /** When this tick started (server thread): the server's own work in it ends where ours begins. */
    private long tickStartNanos;

    private GmServer(MinecraftServer server) {
        this.paced = server.isDedicatedServer() && !(server instanceof net.minecraft.gametest.framework.GameTestServer);
        // The owner's pause survives a restart (E0.9); GameTest keeps it in memory, so a failed run never pauses the next.
        this.pause = new Pause(server instanceof net.minecraft.gametest.framework.GameTestServer || GmServer.configDir == null ? null
                : GmServer.configDir.resolve("pause.json"));
        this.server = server;
        this.jobs = new Jobs(feed, GmServer::jobNanos);
        jobs.bounds(GmConfig.JOBS_PER_WORKER.get(), GmConfig.JOBS_PER_AGENT.get());
        this.areas = new Areas(GmConfig.MAX_CHUNKS.get());
        this.rules = new Rules(server, ua.zentix.almighty.platform.Platform.get().events(), feed, state,
                server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("rules.json"));
        this.bots = new Bots(this);
        // F9: rules made below the owner pause under lag, unless the owner's default says they run on (G3).
        rules.lagging(() -> lagGuard.lagging() && ua.zentix.almighty.policy.Policy.Defaults.live().lagPausesRules());
        this.reloads = new ua.zentix.almighty.act.Reloads(server, lagGuard::lagging, r -> feed.add("reload", r));
        this.effects = new ua.zentix.almighty.policy.effect.Effects(server, bots::isBotName,
                (GmServer.configDir == null ? server.getServerDirectory().resolve("config").resolve("almighty") : GmServer.configDir).resolve("effects"));
        this.journal = new Journal(server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("changes"),
                journalBytes(), journalAge());
        // What an edited block entity holds when its change ends (E3.3): read on the server thread, in a loaded chunk only.
        Journal.reader(dim -> {
            net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, dim);
            return at -> {
                if (level == null) return null;
                net.minecraft.core.BlockPos p = net.minecraft.core.BlockPos.of(at);
                if (level.getChunkSource().getChunkNow(p.getX() >> 4, p.getZ() >> 4) == null) return null;
                net.minecraft.world.level.block.entity.BlockEntity be = level.getBlockEntity(p);
                return be == null ? null : be.saveWithFullMetadata(level.registryAccess());
            };
        });
        // G53: the entities a change's commands target are found again by UUID at its end and at undo (server thread);
        // a command whose path the effect tables call a read or chat keeps none of them.
        ua.zentix.almighty.audit.EntitySnapshots.finder(uuid -> {
            for (net.minecraft.server.level.ServerLevel l : server.getAllLevels()) {
                net.minecraft.world.entity.Entity e = l.getEntity(uuid);
                if (e != null) return e;
            }
            return null;
        });
        ua.zentix.almighty.audit.EntitySnapshots.touches(parsed -> {
            var dispatcher = server.getCommands().getDispatcher();
            // G102: an execute that stores into an entity writes it, whatever runs after run.
            if (ua.zentix.almighty.policy.CommandWalk.stores(dispatcher, parsed)) return true;
            var match = effects.cached().lookup(ua.zentix.almighty.policy.CommandWalk.path(dispatcher, parsed));
            if (match == null) return true;
            for (var t : ua.zentix.almighty.policy.effect.EffectTable.Target.values()) {
                String k = match.entry().kind(t);
                if (!k.equals(ua.zentix.almighty.policy.effect.Effect.READ) && !k.startsWith("chat.")) return true;
            }
            return false;
        });
        this.strikeShots = new ua.zentix.almighty.audit.StrikeShots(journal, areas);
        rules.declareDocument();
        // Document writes become file pointers of the change that made them (E4.3): undo {change} restores files too.
        this.documents = new ua.zentix.almighty.documents.DocumentChanges(journal,
                server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("changes"), server::execute, server::isSameThread);
        ua.zentix.almighty.documents.DocumentStore.listen(documents);
        // Rules added or removed by a change are undone by the action's inverse (E5.2, ADR-5).
        this.ruleUndo = new ua.zentix.almighty.rules.RuleUndo(journal, server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("changes"));
        rules.undoLog(ruleUndo);

        // Which chunks a change wrote in were claimed then (F7: only those can be a victim's claim later).
        journal.claims((dim, key) -> {
            if (!claims.active()) return false;
            var level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, dim);
            var cp = Mc.chunkPos(key);
            return level != null && claims.claimed(level, Mc.chunkX(cp), Mc.chunkZ(cp));
        });
        this.consistency = new ua.zentix.almighty.world.Consistency(this);
        // A request that leaves without a receipt (stopped, expired, nothing left) is answered all the same (V22).
        receipts.onDropped(consistency::answered);
        // GameTest keeps the audit in memory: no files in the test run directory.
        this.audit = new Audit(server instanceof net.minecraft.gametest.framework.GameTestServer ? null
                : server.getServerDirectory().resolve("logs").resolve("almighty"),
                GmConfig.AUDIT_DAYS.get());
        jobs.paused(pause::paused);
        rules.paused(pause::all);
        // One agent paused: all its rules stop; pause of all keeps the owner's (rules.paused above).
        rules.agentPaused(pause::pausedAlone);
        this.inbox = new Inbox(server, feed, tickets, () -> bridge == null ? null : bridge.agents());
        // F12: a message the server did not pass on is an audit line too (the owner's record of what was not heard).
        inbox.onDrop((p, reason, input) -> audit.dropped(ua.zentix.almighty.platform.Mc.name(p.getGameProfile()), p.getUUID(), reason, input));
        this.status = new ua.zentix.almighty.feed.Status(server, System::currentTimeMillis);
        this.mutes = new ua.zentix.almighty.feed.Mutes(server instanceof net.minecraft.gametest.framework.GameTestServer ? null
                : server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("mutes.json"));
        // A kept message follows the agent players are routed to now (lead's N6).
        tickets.handover((t, agent) -> inbox.handsOver(t.agent(), agent, t.player()));
        this.roles = new ua.zentix.almighty.policy.Roles(GmServer.configDir == null ? null : GmServer.configDir.resolve("roles.json"),
                System::currentTimeMillis);
        Nodes.granted(roles::of);
        // F10: rights the owner gave to whole roles by answering an ask ([Tonight], [Always]).
        Nodes.kindGrants(roles::kindHeld);
        this.policies = new Policies(GmServer.configDir == null ? null : GmServer.configDir.resolve("policy.toml"));
        audit.zone(() -> policies.current().timezone());
        // Bot names from a thread-safe set the bots keep (the gate runs on bridge threads).
        this.gate = new Gate(policies, tickets, Nodes::holds, bots::isBotName);
        gate.usage(usage);
        // F5: every world decides by effect, one path, from its profile.
        // F15: a kind node's default (what a permission plugin falls back to) is the world's profile at the player's role.
        Nodes.kindDefault(this::profileHolds);
        // Feedback F2: a request's command beyond the content limits is refused before anyone is asked to allow it.
        gate.contentCheck((caller, method, params, rights) -> {
            CompletableFuture<Object> checked = onMain(() -> {
                commandContent(caller, rights, method, params, commandAs(rights));
                return null;
            });
            try {
                checked.get(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                // A refusal is the answer; anything else (the requester went offline) is reported when the call runs.
                if (e.getCause() instanceof RpcException r && r.status() == 403) throw r;
            } catch (java.util.concurrent.TimeoutException e) {
                // The call itself checks again on the server thread before it runs.
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        this.decisions = new Decisions(server, new Confirmations(System::currentTimeMillis), tickets, feed);
        decisions.grants(roles, () -> policies.current().timezone() != null ? policies.current().timezone() : java.time.ZoneId.systemDefault());
        gate.confirmations(decisions.confirmations(), this::prompt);
        ua.zentix.almighty.memory.Personal.players(name -> Nodes.online(name));
        this.dispatch = new Dispatch(Api.methods(this), List.of(
                (caller, method, params) -> {
                    // Per worker, under the agent's ceiling; a standing feed poll (it parks) is not a call to count.
                    if (caller.agent() != null && !Api.standingPoll(feed, method, params)) {
                        var limits = policies.current().limits();
                        callRate.charge(caller.name(), caller.worker(), limits.callsPerMinute(), limits.agentCallsPerMinute());
                    }
                },
                (caller, method, params) -> {
                    DenyList.check(method, params);
                    if (DenyList.COMMAND_METHODS.contains(method)) denyCommands(method, params);
                },
                (caller, method, params) -> {
                    // Cancelling, releasing and removing only reduce effects: allowed, so a paused agent can clean up.
                    if (!Api.readOnly(method, params) && !PAUSE_ALLOWS.contains(method) && pause.paused(caller.name())) {
                        throw new RpcException(423, "paused", "Paused by the owner (/almighty resume): only reading is allowed");
                    }
                },
                gate),
                Api::readOnly);
        decisions.dispatch(dispatch);
        decisions.owners(() -> policies.current().owners());
        rules.guard(ruleGuard(), System::currentTimeMillis);
        Path almightyConfig = GmServer.configDir == null ? server.getServerDirectory().resolve("config").resolve("almighty") : GmServer.configDir;
        Path worldAlmighty = server.getWorldPath(LevelResource.ROOT).resolve("almighty");
        this.norms = new ua.zentix.almighty.knowledge.Norms(worldAlmighty);
        this.packs = new ua.zentix.almighty.packs.Packs(server, worldAlmighty, GmConfig.PACKS_PUBLIC_URL::get, p -> bots.of(p) != null);
        this.profiles = new ua.zentix.almighty.policy.Profiles.Loaded(almightyConfig.resolve("profiles"), worldAlmighty.resolve("world.toml"));
        this.rightsDir = almightyConfig.resolve("rights");
        this.dataPacks = new ua.zentix.almighty.packs.DataPacks(server, worldAlmighty, server.getWorldPath(LevelResource.DATAPACK_DIR),
                reloads, this::packChange);
        // E6.4: what a pack defines is read on the server thread (the dispatcher, tags and selectors live there).
        dataPacks.classifier(files -> onMain(() -> ua.zentix.almighty.packs.PackKinds.classify(server, effects, files)).join());
        this.files = new ua.zentix.almighty.policy.ConfigFiles(almightyConfig, policies, gate, ua.zentix.almighty.policy.ConfigFiles.digest(decisions))
                .world(norms, profiles).datapacks(dataPacks);
        // G91: what a GM datapack defines is decided by kind with the writer's rights, as their own calls are.
        files.kindCheck((r, kinds) -> onMain(() -> {
            decideKinds(r, kinds, "Not written");
            return null;
        }).join());
        // Read the profiles once now (server thread), so a profile can be chosen before anything asks for one.
        profiles.refresh(server.getResourceManager(), System.currentTimeMillis());
        // F10, E2.7: what a request beyond the player's rights does on this world's profile is a row of the ask column.
        // E2.2, ADR-1: one rights table decides nodes, zones, kinds, levels and amounts; a permission plugin is read per
        // player at evaluation. Rebuilt when the policy, a role, a grant or the profile changes.
        this.rights = new ua.zentix.almighty.policy.rights.LiveTable(policies::current, profiles::active, roles::kindGrants,
                Nodes.live(Nodes::holds));
        gate.table(rights);
        // E2.9: the places installed mods declare unsafe (Sable's plots), for the deny list; none without such a mod.
        ua.zentix.almighty.world.UnsafeRegions.set(ua.zentix.almighty.compat.Compat.unsafeRegions());
        dispatch.requester((caller, params) -> {
            try {
                return params.get("for").isJsonPrimitive() ? tickets.check(params.get("for").getAsString(), caller.name()).player() : null;
            } catch (RpcException e) {
                return null;
            }
        });
        dispatch.listen((caller, method, params, text, result, error, nanos, change) ->
                audit.ended(caller, method, params, text, result, error, nanos, Api.readOnly(method, params), change));
        // The change journal: every call with effects records its block writes, and its jobs continue the change.
        // G13: a guarded change's command whose box meets another owner's hold does not run (scripts, rules below owner).
        ua.zentix.almighty.act.CommandRunner.holdCheck((c, source, command) -> consistency == null ? null
                : consistency.heldAgainst(ua.zentix.almighty.world.Holds.owner(c.requester, c.agent), source, command));
        // G51: a script's or rule's command that changes a global setting leaves its change partly undoable, said so.
        ua.zentix.almighty.act.CommandRunner.globalCheck((source, command) -> consistency != null && consistency.unrecordedGlobal(source, command));
        // Principle 4 (G18): every policy refusal names who can allow it, in plain words.
        dispatch.explain((caller, e) -> ua.zentix.almighty.policy.Gate.explain(e,
                ua.zentix.almighty.policy.Nodes.deciders(ua.zentix.almighty.policy.Role.OWNER, caller.requester())));
        dispatch.around(new Dispatch.Around() {
            @Override
            public Object begin(ua.zentix.almighty.bridge.Caller caller, String method, JsonObject params) {
                // A script holds the server thread while it runs: "on it" goes out before it starts (brief X5).
                if (method.equals("script") && caller.requester() != null) {
                    java.util.UUID player = caller.requester();
                    server.execute(() -> status.onIt(player));
                }
                Journal.Change c = journal.begin(caller.name(), method, caller.requester());
                // G13: a script declares no box first, so its commands meet other requests' holds one by one; the owner's
                // and in-process work pass (as a build's override does).
                if (method.equals("script") && caller.agent() != null && !ownersWork(caller, params)) c.guarded = true;
                return c;
            }

            @Override
            public <T, E extends Exception> T within(Object token, Dispatch.ThrowingSupplier<T, E> work) throws E {
                return Journal.with((Journal.Change) token, work);
            }

            @Override
            public void end(Object token) {
                Journal.Change c = (Journal.Change) token;
                // Released on the server thread: the change's file is written there.
                if (server.isSameThread()) c.release();
                else server.execute(c::release);
            }

            @Override
            public long id(Object token) {
                return ((Journal.Change) token).id;
            }

            @Override
            public String partial(Object token) {
                return ((Journal.Change) token).partial();
            }
        });
        // Receipts (plan 4.2, lead's P2/P11): one per request, once every job its calls started has finished.
        dispatch.listen((caller, method, params, text, result, error, nanos, change) -> {
            if (method.equals("say") && error == null) {
                // A reply: the "thinking" line stops (blanked unless the reply is itself on the actionbar), and the
                // request it answers may now give its receipt.
                boolean bar = params.get("style") instanceof com.google.gson.JsonPrimitive st && st.getAsString().equals("actionbar");
                java.util.List<String> to = new ArrayList<>();
                if (params.get("to") instanceof com.google.gson.JsonArray a) a.forEach(e -> { if (e.isJsonPrimitive()) to.add(e.getAsString()); });
                else if (params.get("to") instanceof com.google.gson.JsonPrimitive one) to.add(one.getAsString());
                String ticket = caller.requester() != null ? ticket(params) : null;
                if (ticket != null) inbox.friction().replied(ticket);
                // The request's messages up to this one are answered: a new holder after a lost lease never repeats it.
                if (ticket != null) requests().answered(ticket, to);
                // A question back to the player before acting (say {ask: true}): counted, so needless ones show.
                if (caller.requester() != null && params.get("ask") instanceof com.google.gson.JsonPrimitive ask
                        && ask.isBoolean() && ask.getAsBoolean()) {
                    inbox.friction().askedBack(caller.requester());
                }
                // The line ends for the players the reply reaches: those in to; without to, the request's own player
                // (brief X5: a public line for one request is no answer to another's), or everyone when it answers
                // no request (an agent that does not pass for).
                java.util.UUID asker = caller.requester();
                server.execute(() -> {
                    if (ticket != null) receipts.replied(ticket);
                    if (to.isEmpty() && asker != null) status.end(asker, !bar);
                    else if (to.isEmpty()) server.getPlayerList().getPlayers().forEach(pl -> status.end(pl.getUUID(), !bar));
                    for (String name : to) {
                        var pl = Mc.playerByName(server, name);
                        if (pl != null) status.end(pl.getUUID(), !bar);
                    }
                });
            }
            if (caller.requester() == null) return;
            // A request is answered when one of its calls returns with no receipt left waiting (its agent closed it
            // with a reply, or nothing of it makes a receipt): a global setting of it that another request overrode,
            // or overrides later, is told to its player then (VISION V22), after the reply. Queued after the receipt
            // bookkeeping below, so a call that starts a receipt is not taken for an answered request.
            String answers = Api.readOnly(method, params) ? null : ticket(params);
            try {
                if (error instanceof RpcException r && r.status() == 403 && r.code().equals("policy")) {
                    // F3: only refusals of what the GM tried to do for the player count as friction; the GM's own
                    // lookups (reads) never do. A request the owner was asked about (F10, asked: true) is not the
                    // player misbehaving either.
                    boolean asked = r.details().get("asked") instanceof com.google.gson.JsonPrimitive a && a.isBoolean() && a.getAsBoolean();
                    // Nor a command above the player's vanilla level: refused before it runs, as the game would refuse it.
                    boolean level = r.details().get("layer") instanceof com.google.gson.JsonPrimitive l
                            && l.getAsString().equals(ua.zentix.almighty.policy.effect.Decide.LEVEL);
                    if (!Api.readOnly(method, params) && !asked && !level) {
                        inbox.friction().refused(caller.requester());
                    }
                    return;
                }
                // A question put to the player about their own request (F12 friction).
                if (error instanceof RpcException r && r.status() == 202 && r.details().get("kind") instanceof com.google.gson.JsonPrimitive k
                        && k.getAsString().equals("requester")) {
                    inbox.friction().question(caller.requester());
                }
                if (error != null || Api.readOnly(method, params)) return;
                java.util.UUID player = caller.requester();
                if (ua.zentix.almighty.feed.Receipts.bookkeeping(method)) return;
                // Work for the player: a line still showing says "on it" (brief X5); only their reply or done ends it.
                server.execute(() -> status.onIt(player));
                // Commands report per command; a receipt only for what actually happened.
                if (ua.zentix.almighty.policy.Decisions.failed(result)) return;
                String ticket = ticket(params);
                if (ticket == null) return;
                JsonObject kept = params.deepCopy();
                JsonElement res = result instanceof JsonElement e ? e.deepCopy() : null;
                long recorded = change;
                server.execute(() -> receipts.call(ticket, player, method, kept, res, recorded));
            } finally {
                if (answers != null) server.execute(() -> {
                    if (!receipts.waiting(answers)) consistency.answered(answers);
                });
            }
        });
        // Requests and memory (scaling X1): GameTest keeps them in memory, as the audit.
        boolean test = server instanceof net.minecraft.gametest.framework.GameTestServer;
        this.requests = new ua.zentix.almighty.feed.Requests(System::currentTimeMillis, test ? null : worldAlmighty.resolve("requests.json"));
        // E2.7, ADR-2: an ask with nobody online who could allow it: the player hears it at once, their request ends.
        gate.notOnline((ticket, names) -> {
            boolean closed = requests.closeQueued(ticket.player(), ticket.agent());
            server.execute(() -> {
                var player = server.getPlayerList().getPlayer(ticket.player());
                if (player == null) return;
                status.end(ticket.player(), true);
                player.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get("almighty.ask.not_online",
                        ua.zentix.almighty.feed.GmMessages.language(player), names));
            });
            return closed;
        });
        status.requests(requests::view);
        requests.tickets(tickets);
        // E8.5: the owner's ceilings; the tickets of every open request stay held whatever the ceiling.
        requests.ceilings(GmConfig.MAX_OPEN_REQUESTS.get(), GmConfig.REQUEST_IDLE_MINUTES.get() * 60_000L, GmConfig.KEPT_LINES.get());
        if (requests.maxOpen() > 512) tickets.capacity(requests.maxOpen() * ua.zentix.almighty.feed.Requests.MAX_MESSAGES + 8192);
        int restored = requests.load(tickets::restore);
        if (restored > 0) LOG.info("Almighty: {} open requests from the last run are back in the queue", restored);
        this.memory = new ua.zentix.almighty.memory.Memory(test ? null : worldAlmighty.resolve("memory"),
                () -> policies.current().timezone());
        this.memoryUndo = new ua.zentix.almighty.audit.ChangeLists(journal, worldAlmighty.resolve("changes"), "memory");
        memory.undoLog(memoryUndo::record);
        dispatch.leases((caller, lease) -> {
            var b = requests.bound(lease, caller.name());
            // The request holds its tickets while open, and bound() mints one if none lives (ADR-6).
            return new Dispatch.Binding(b.player(), b.name(), b.ticket() != null && tickets.peek(b.ticket()) != null ? b.ticket() : null,
                    b.system() && b.creator() == null);
        });
        // A reply is no work that could stand half done; any other call with effects is (G129).
        dispatch.leaseActed((lease, method) -> {
            if (!method.equals("say")) requests.acted(lease);
        });
        // G39: a ticket of a request another lease holds answers only through that lease. A call the server runs again
        // after its player's confirmation is the player's own yes, whoever holds the request now.
        dispatch.held(ticket -> Confirmations.running() != null ? null : requests.leaseHolding(ticket));
        dispatch.listen(this::remember);
    }

    /** Methods whose success is not an act of the GM in the world (the action log leaves them out). */
    private static final java.util.Set<String> NOT_ACTS = java.util.Set.of("file", "role", "grant");

    /**
     * The memory's side of every call (scaling X1): a line the GM said to a player joins that player's transcript (the
     * requester's, or each player named in {@code to}); an act with effects joins the action log with who it was for,
     * where, the server's own description and the request's secrecy flags.
     */
    private void remember(ua.zentix.almighty.bridge.Caller caller, String method, JsonObject params, String text, JsonElement result,
                          Throwable error, long nanos, long change) {
        // The agents' calls: in-process ones (the console's confirmations run as the asking agent) are not the GM's.
        if (error != null || caller.agent() == null) return;
        long now = System.currentTimeMillis();
        java.util.UUID player = caller.requester();
        Tickets.Ticket t = player == null ? null : tickets.peek(ticket(params) == null ? "" : ticket(params));
        String name = t != null ? t.name() : null;
        if (method.equals("say")) {
            String line = params.get("text") instanceof com.google.gson.JsonPrimitive tx ? tx.getAsString()
                    : params.has("component") ? params.get("component").toString() : "";
            java.util.List<String> to = new ArrayList<>();
            if (params.get("to") instanceof com.google.gson.JsonArray a) a.forEach(e -> { if (e.isJsonPrimitive()) to.add(e.getAsString()); });
            else if (params.get("to") instanceof com.google.gson.JsonPrimitive one) to.add(one.getAsString());
            // A line joins the transcripts of those who got it: the requester's when it names no one (a reply), else
            // each player named (at most 8), the requester only if named; never someone it was not sent to.
            if (to.isEmpty()) {
                if (player != null) memory.said(player, name, line, now);
                return;
            }
            if (to.size() > 8) return;
            // The player list is read on the server thread.
            server.execute(() -> {
                for (String n : to) {
                    var online = Mc.playerByName(server, n);
                    java.util.UUID id = online != null ? online.getUUID() : memory.uuidOf(n);
                    if (id != null) memory.said(id, online != null ? Mc.name(online.getGameProfile()) : n, line, now);
                }
            });
            return;
        }
        if (Api.readOnly(method, params) || ua.zentix.almighty.feed.Receipts.bookkeeping(method) || NOT_ACTS.contains(method)
                || method.startsWith("requests.") || method.startsWith("memory.")) return;
        if (ua.zentix.almighty.policy.Decisions.failed(result)) return;
        // The request the act belongs to: open, or closed while its work still ran (done before the build ended).
        String request = player == null ? null : requests.currentFor(player);
        ua.zentix.almighty.memory.Privacy.Flags flags = request == null ? ua.zentix.almighty.memory.Privacy.Flags.NONE : requests.flags(request);
        String detail;
        if (method.equals("command") || method.equals("function")) {
            detail = Confirmations.render(method, params);
        } else {
            String facts = ua.zentix.almighty.policy.Facts.english(ua.zentix.almighty.policy.Facts.of(method, params, name == null ? "" : name));
            detail = facts.isBlank() ? Confirmations.render(method, params) : facts;
        }
        int[] pos = position(params);
        String dim = params.get("dimension") instanceof com.google.gson.JsonPrimitive d ? (d.getAsString().contains(":") ? d.getAsString() : "minecraft:" + d.getAsString()) : "minecraft:overworld";
        if (pos == null && request != null && requests.lastMessage(request) instanceof ua.zentix.almighty.feed.Requests.Message m && m.pos() != null) {
            pos = m.pos();
            dim = m.dim();
        }
        boolean personal = player != null && ua.zentix.almighty.memory.Personal.personal(method, params, name == null ? "" : name, player);
        memory.log(new ua.zentix.almighty.memory.Memory.Entry(now, player, name, request, method,
                ua.zentix.almighty.policy.Summary.of(params), detail, dim, pos, personal, flags));
    }

    /** Where a call acts: its {@code pos}, or the first point of its first build op; null if neither. */
    static int[] position(JsonObject params) {
        if (params.get("pos") instanceof com.google.gson.JsonArray a && a.size() == 3) return ints(a);
        if (params.get("ops") instanceof com.google.gson.JsonArray ops && !ops.isEmpty() && ops.get(0) instanceof JsonObject op) {
            for (var e : op.entrySet()) if (e.getValue() instanceof com.google.gson.JsonArray a && a.size() == 3) return ints(a);
        }
        return null;
    }

    private static int[] ints(com.google.gson.JsonArray a) {
        int[] out = new int[3];
        for (int i = 0; i < 3; i++) {
            if (!(a.get(i) instanceof com.google.gson.JsonPrimitive n) || !n.isNumber()) return null;
            out[i] = (int) Math.floor(n.getAsDouble());
        }
        return out;
    }

    /**
     * A message addressed to the GM (server thread): its request (a follow-up joins the open one) and the player's
     * transcript, with the language of their game. Not for a GM bot's messages. Secrecy is the agent's to say
     * ({@code keep_private}, ADR-11): the server reads no words for it. False when the message was dropped (every open
     * request is being worked on: told to the player at once, nothing else should follow).
     */
    public boolean heard(net.minecraft.server.level.ServerPlayer player, JsonObject d, String ticket, String agent, String via, boolean named, boolean verified) {
        String text = d.get("text") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : "";
        String name = Mc.name(player.getGameProfile());
        long now = System.currentTimeMillis();
        int[] pos = {player.getBlockX(), player.getBlockY(), player.getBlockZ()};
        String input = d.get("input") instanceof com.google.gson.JsonPrimitive i ? i.getAsString() : null;
        String request = requests.message(player.getUUID(), name, agent,
                new ua.zentix.almighty.feed.Requests.Message(ticket, text, now, via, input, Mc.id(player.level().dimension()).toString(), pos),
                verified, named);
        memory.heard(player.getUUID(), name, text, now, ua.zentix.almighty.feed.GmMessages.language(player));
        // A capacity drop of this very message: told at once.
        if (request == null) tellDrops();
        return request != null;
    }

    /**
     * Tell each player whose request was dropped without an answer, in their language (ADR-6): once per drop, through
     * the notices' throttle; an offline player's drop is only logged (by {@code Requests}).
     */
    public void tellDrops() {
        for (var d : requests.drops()) {
            var p = server.getPlayerList().getPlayer(d.player());
            if (p != null) inbox.notice(p, "almighty.request.dropped." + d.reason());
            else requests.untold(d.player(), d.reason());
        }
    }

    /** A player joined: a drop they missed while offline is told now. Server thread. */
    public void tellMissedDrop(net.minecraft.server.level.ServerPlayer p) {
        String lang = ua.zentix.almighty.feed.GmMessages.language(p);
        for (JsonObject line : requests.missed(p.getUUID())) {
            if (line.has("text")) {
                // The agent's own words in its reply shape, never under the server's marker (review of #495).
                p.sendSystemMessage(ua.zentix.almighty.act.Chat.whisper(net.minecraft.network.chat.Component.literal(line.get("text").getAsString()), lang));
                continue;
            }
            String key = line.get("key").getAsString();
            if (key.startsWith("almighty.request.dropped.")) {
                inbox.notice(p, key);
                continue;
            }
            Object[] args = new Object[line.has("args") ? line.getAsJsonArray("args").size() : 0];
            for (int i = 0; i < args.length; i++) args[i] = line.getAsJsonArray("args").get(i).getAsString();
            p.sendSystemMessage(ua.zentix.almighty.policy.Prompts.line(key, lang, args));
        }
    }

    /** G87: a line for a player who left keeps for their next join (the GM's reply as its words). */
    public void keepFor(java.util.UUID player, String text) {
        JsonObject o = new JsonObject();
        o.addProperty("text", text);
        requests.untold(player, o);
    }

    /** A call's ticket ({@code for}), or null. */
    private static String ticket(JsonObject params) {
        return params.get("for") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : null;
    }

    /** Tick end: requests whose work is all done hear their one receipt. */
    private void sendReceipts() {
        if (server.getTickCount() % 10 != 0) return;
        for (var done : receipts.due(this::jobState, id -> journal.describe(id) instanceof JsonObject m && m.has("open"))) {
            inbox.friction().done(done.ticket());
            receipt(done);
        }
    }

    /**
     * The agent's closing reply ({@code say {done: true}}, design 4.3): when the request's work is all finished, its
     * receipt is this reply, so the server sends no "Done for you" line; returns the change its [Undo] reverts (with
     * the rest of the request, as the receipt's would), or null when nothing can be undone. {@code state} gets
     * {@code closed}, {@code working} (the server's receipt still comes when the work ends) or {@code none}. Server thread.
     */
    public Long closeByReply(String ticket, java.util.function.Consumer<String> state) {
        Long[] undo = {null};
        var close = receipts.closeByReply(ticket, this::jobState,
                id -> journal.describe(id) instanceof JsonObject m && m.has("open"), done -> {
                    inbox.friction().done(done.ticket());
                    if (!done.calls().isEmpty()) undo[0] = group(done);
                });
        state.accept(close.name().toLowerCase(java.util.Locale.ROOT));
        return undo[0];
    }

    private ua.zentix.almighty.feed.Receipts.JobState jobState(long id) {
        ua.zentix.almighty.work.Job j = jobs.get(id);
        if (j == null) return ua.zentix.almighty.feed.Receipts.JobState.GONE;
        if (!j.state().finished()) return ua.zentix.almighty.feed.Receipts.JobState.GOING;
        return j.state() == ua.zentix.almighty.work.Job.State.DONE ? ua.zentix.almighty.feed.Receipts.JobState.DONE
                : ua.zentix.almighty.feed.Receipts.JobState.ENDED;
    }

    /**
     * A finished request's undoable changes, newest first, registered so one [Undo] (and /gm undo) reverts them all;
     * returns the newest (the button's), or null.
     */
    private Long group(ua.zentix.almighty.feed.Receipts.Done done) {
        Long undoable = null;
        List<Long> changes = new ArrayList<>();
        for (var c : done.calls()) {
            JsonObject meta = c.change() > 0 ? journal.describe(c.change()) : null;
            // G85: an undo call of the request is no member: its target already is not (undone), and reverting it would
            // redo the target (a redo is the owner's).
            if (meta != null && !meta.has("open") && !meta.has("undone_by") && !"undo".equals(meta.has("method") ? meta.get("method").getAsString() : null)) {
                undoable = c.change();
                changes.addFirst(c.change());
            }
        }
        // [Undo] (and /gm undo) reverts the whole request, newest change first, not just the last call's change.
        List<Long> group = List.copyOf(changes);
        for (long id : group) requestChanges.put(id, group);
        // Kept in the journal's index too: [Undo] after a restart still reverts the whole request (E3.11).
        journal.group(group);
        for (var it = requestChanges.keySet().iterator(); requestChanges.size() > 4000 && it.hasNext(); ) {
            it.next();
            it.remove();
        }
        return undoable;
    }

    /** "Done for you: … [Undo]" for a finished request: its last call that wrote blocks leads, with its undo. */
    private void receipt(ua.zentix.almighty.feed.Receipts.Done done) {
        net.minecraft.server.level.ServerPlayer p = server.getPlayerList().getPlayer(done.player());
        if (p == null) {
            // G87: the player left: the request's [Undo] group is recorded all the same (so /gm undo reverts all of it),
            // and the receipt waits for their next join.
            group(done);
            String summary = null;
            for (var c : done.calls()) if (summary == null) summary = ua.zentix.almighty.policy.Summary.of(c.params());
            if (summary == null) summary = Confirmations.render(done.calls().getLast().method(), done.calls().getLast().params());
            JsonObject o = new JsonObject();
            o.addProperty("key", "almighty.receipt.done");
            JsonArray args = new JsonArray();
            args.add(summary);
            o.add("args", args);
            requests.untold(done.player(), o);
            return;
        }
        ua.zentix.almighty.feed.Receipts.Call lead = null;
        for (var c : done.calls()) {
            JsonObject meta = c.change() > 0 ? journal.describe(c.change()) : null;
            if (meta != null && !meta.has("open") && !meta.has("undone_by")) lead = c;
        }
        Long undoable = group(done);
        if (lead == null) lead = done.calls().getLast();
        String summary = ua.zentix.almighty.policy.Summary.of(lead.params());
        StringBuilder exact = new StringBuilder();
        for (var c : done.calls()) {
            if (summary == null) summary = ua.zentix.almighty.policy.Summary.of(c.params());
            if (!exact.isEmpty()) exact.append('\n');
            exact.append(Confirmations.render(c.method(), c.params()));
        }
        // @s of a request is the requester (it runs as their own source).
        var facts = ua.zentix.almighty.policy.Facts.of(lead.method(), lead.params(), Mc.name(p.getGameProfile()));
        // A change of it that is not fully undoable (truncated, failed: E0.11) is said beside [Undo].
        boolean partial = false;
        for (var c : done.calls()) {
            JsonObject meta = c.change() > 0 ? journal.describe(c.change()) : null;
            if (meta != null && meta.has("undo")) partial = true;
        }
        p.sendSystemMessage(ua.zentix.almighty.policy.Prompts.receipt(summary, facts, exact.toString(), undoable, partial,
                ua.zentix.almighty.feed.GmMessages.language(p)));
        ua.zentix.almighty.feed.Status.chime(p, false);
        // The receipt is a real answer: a line still showing ends with it.
        status.end(p.getUUID(), true);
        receiptsSent++;
        // A global setting another request changed after this one: the player hears what holds now, beside the receipt.
        consistency.answered(done.ticket());
    }

    /** Each change of a receipt's request → all of that request's undoable changes, newest first (bounded). */
    private final Map<Long, List<Long>> requestChanges = new LinkedHashMap<>();

    /** Tests: forget the request groups held in memory, as a restart does (the journal's index keeps them). */
    public void forgetRequestGroups() {
        requestChanges.clear();
    }

    /**
     * The changes one undo of change {@code id} reverts, newest first: every undoable change of the request whose
     * receipt it was on, or the change alone. Server thread.
     */
    public List<Long> requestChanges(long id) {
        List<Long> group = requestChanges.get(id);
        if (group == null) group = journal.groupOf(id);
        return group == null || group.isEmpty() ? List.of(id) : group;
    }

    /** Receipts sent this run (tests). */
    private int receiptsSent;

    public int receiptsSent() {
        return receiptsSent;
    }

    public ua.zentix.almighty.act.Reloads reloads() {
        return reloads;
    }

    public ua.zentix.almighty.packs.DataPacks dataPacks() {
        return dataPacks;
    }

    /** This server's game master; null if the server has not started yet or has already stopped. */
    public static GmServer of(MinecraftServer server) {
        GmServer gm = current;
        return gm != null && gm.server == server ? gm : null;
    }

    static GmServer start(MinecraftServer server, Path configDir) {
        // GameTest sets its own policies per test and starts private.
        boolean gametest0 = server instanceof net.minecraft.gametest.framework.GameTestServer;
        GmServer.configDir = configDir;
        GmServer gm = new GmServer(server);
        current = gm;
        // Decision D1: a new install starts as a friends' server.
        gm.policies.load(gametest0 ? Policy.Preset.PRIVATE : Policy.Preset.FRIENDS);
        Nodes.start(server, gm.policies::current);
        // E2.3: the method kinds' default rows (the mod's, datapacks', the owner's), read again after /reload or an edit.
        ua.zentix.almighty.policy.rights.MethodDefaults.refresh(server.getResourceManager(), gm.rightsDir, System.currentTimeMillis());
        // F16: a world that chose no profile starts on the template its facts suggest, setup open.
        gm.setupFresh();
        Nodes.refresh(server);
        ua.zentix.almighty.policy.Identity.onlineMode(server.usesAuthentication());
        gm.rules.load();
        // GameTest never runs the bridge (Fabric API's test server calls itself dedicated).
        boolean gametest = server instanceof net.minecraft.gametest.framework.GameTestServer;
        boolean integrated = !server.isDedicatedServer();
        // E6.6: packs are served on the game port of a dedicated server (players of a LAN world reach no such port).
        if (!gametest && !integrated && GmConfig.PACKS_HOST.get()) ua.zentix.almighty.packs.PackHost.install(server, gm.packs.dir());
        if (gametest) {
            LOG.info("Almighty bridge: off on a GameTest server");
        } else if (integrated && GmConfig.BRIDGE_INTEGRATED.get() && !loopback(GmConfig.BRIDGE_HOST.get())) {
            LOG.error("Almighty bridge: bridge.integrated works only on loopback; bridge.host is {}", GmConfig.BRIDGE_HOST.get());
        } else if ((!integrated || GmConfig.BRIDGE_INTEGRATED.get()) && GmConfig.BRIDGE_ENABLED.get()) {
            try {
                InetSocketAddress address = new InetSocketAddress(GmConfig.BRIDGE_HOST.get(), GmConfig.BRIDGE_PORT.get());
                Agents agents = Agents.load(configDir);
                javax.net.ssl.SSLContext tls = tls(server);
                String refusal = ua.zentix.almighty.bridge.Tls.plainRefusal(GmConfig.BRIDGE_HOST.get(), tls != null,
                        GmConfig.BRIDGE_PLAIN_OFF_LOOPBACK.get());
                if (refusal != null) {
                    LOG.error("Almighty bridge not started: {}", refusal);
                    return gm;
                }
                if (tls == null && !loopback(GmConfig.BRIDGE_HOST.get())) {
                    LOG.warn("Almighty bridge listens on {} without TLS (bridge.allow_plain_http_off_loopback): tokens and calls cross"
                            + " the network in plain text, so keep that address reachable only from this machine", GmConfig.BRIDGE_HOST.get());
                }
                gm.bridge = new Bridge(address, agents, gm.dispatch, lanes(), new HashSet<>(GmConfig.BRIDGE_ALLOWED_ORIGINS.get()), tls);
                gm.mcp = Mcp.mount(server, gm.bridge, configDir, GmConfig.BRIDGE_HOST.get(), GmConfig.BRIDGE_PUBLIC_URL.get(),
                        new HashSet<>(GmConfig.BRIDGE_ALLOWED_ORIGINS.get()));
                gm.bridge.start();
                LOG.info("Almighty bridge listening on {}; agents {} (token of {} in {})", gm.bridge.address(), agents.names(),
                        Agents.DEFAULT, configDir.resolve("token").toAbsolutePath());
            } catch (IOException | RuntimeException e) {
                LOG.error("Almighty bridge failed to start", e);
                gm.bridge = null;
            }
        }
        return gm;
    }

    /** The owner's certificate when both TLS files are set; null for plain HTTP. A broken setting stops the bridge. */
    private static javax.net.ssl.SSLContext tls(MinecraftServer server) throws IOException {
        String cert = GmConfig.BRIDGE_TLS_CERT.get().strip(), key = GmConfig.BRIDGE_TLS_KEY.get().strip();
        if (cert.isEmpty() && key.isEmpty()) return null;
        if (cert.isEmpty() || key.isEmpty()) throw new IOException("bridge.tls_cert and bridge.tls_key go together");
        Path dir = server.getServerDirectory();
        try {
            return ua.zentix.almighty.bridge.Tls.context(dir.resolve(cert), dir.resolve(key));
        } catch (java.security.GeneralSecurityException e) {
            throw new IOException("TLS: " + e.getMessage(), e);
        }
    }

    static boolean loopback(String host) {
        return ua.zentix.almighty.mcp.signin.SignIn.loopback(host);
    }

    /** Tick start: a pause longer than {@code lag_ms} since the previous tick emits a {@code lag} event. */
    void tickStart() {
        usedThisTick = 0;
        tickStartNanos = System.nanoTime();
        testTick = server.getTickCount();
        long now = System.nanoTime();
        if (lastTick != 0) {
            long ms = (now - lastTick) / 1_000_000L;
            if (ms > GmConfig.LAG_MS.get()) {
                JsonObject d = new JsonObject();
                d.addProperty("ms", ms);
                feed.add("lag", d);
            }
        }
        lastTick = now;
    }

    /**
     * Tick end: bots (where the server ticks player connections), world calls and jobs within one shared budget
     * (the minimum while the lag guard holds), then chunk expiry and release.
     */
    /**
     * The lag guard's reading (plan 4.11) at the end of a tick. On a change: a {@code lag_guard} event; while on, rules
     * made below the owner pause (F9), and the event names them with the live mobs the GM summoned, so the agent can
     * tell who to ask. Server thread.
     */
    public void lagUpdate(double mspt, double targetMspt, long now) {
        var defaults = ua.zentix.almighty.policy.Policy.Defaults.live();
        if (!lagGuard.update(mspt, targetMspt, now, defaults.lagMarginMs(), defaults.lagHoldSeconds() * 1000L)) return;
        requests.lagging(lagGuard.lagging());
        JsonObject d = new JsonObject();
        d.addProperty("on", lagGuard.lagging());
        d.addProperty("mspt", Math.round(mspt * 100) / 100.0);
        if (lagGuard.lagging() && defaults.lagPausesRules()) {
            JsonObject paused = rules.pauseForLag();
            paused.entrySet().forEach(e -> d.add(e.getKey(), e.getValue()));
            long mobs = 0;
            for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
                for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                    if (e instanceof net.minecraft.world.entity.Mob && Mc.tags(e).stream().anyMatch(t -> t.startsWith("almighty.c"))) mobs++;
                }
            }
            d.addProperty("gm_mobs", mobs);
        }
        feed.add("lag_guard", d);
        LOG.info("Almighty: lag guard {} (average tick {} ms)", lagGuard.lagging()
                        ? "on: GM work at its minimum" + (defaults.lagPausesRules() ? ", rules made below the owner paused" : "") : "off",
                d.get("mspt"));
    }

    void tickEnd() {
        // One long tick (an autosave, a GC pause) counts as at most two tick lengths: it never stretches the next wait.
        if (tickStartNanos != 0) pacer.own(Math.min(System.nanoTime() - tickStartNanos, 2 * server.tickRateManager().nanosecondsPerTick()));
        bots.tick();
        // The gate reads the last profile read (bridge threads): keep it within 5 s of world.toml and /reload.
        if (server.getTickCount() % 100 == 0) profile();
        lagUpdate(server.getAverageTickTimeNanos() / 1e6, server.tickRateManager().millisecondsPerTick(), System.currentTimeMillis());
        long budget = budget();
        runWorldCalls(Math.max(0, budget - usedThisTick), true);
        long jobsStart = System.nanoTime();
        jobs.tick(Math.max(0, budget - usedThisTick));
        // Jobs count too: calls answered between ticks get only what this tick left.
        usedThisTick += System.nanoTime() - jobsStart;
        areas.tick(server.getTickCount());
        closeRuleChanges(false);
        ua.zentix.almighty.audit.Afterwards.unwind();
        try {
            strikeShots.tick();
        } catch (RuntimeException e) {
            LOG.warn("Almighty strike: comparing a snapshot failed: {}", e.toString());
        }
        // The owner's journal bounds, read again as the config file changes (E3.7).
        if (server.getTickCount() % 20 == 0) journal.limits(journalBytes(), journalAge());
        journal.flush();
        inbox.tick(server.getTickCount());
        if (server.getTickCount() % 20 == 0) {
            requests.tick(System.currentTimeMillis());
            tellDrops();
        }
        if (server.getTickCount() % 100 == 0) requests.saveSoon();
        status.tick(server.getTickCount(), jobs.active());
        // Settled global changes answer before receipts are due (VISION V22).
        consistency.tick();
        sendReceipts();
        decisions.tick(server.getTickCount());
        if (server.getTickCount() % 20 == 0) {
            lifted.tick(this, server.getPlayerList().getPlayers());
            Nodes.refresh(server);
            ua.zentix.almighty.policy.rights.MethodDefaults.refresh(server.getResourceManager(), rightsDir, System.currentTimeMillis());
        }
        if (server.getTickCount() % 72_000 == 0) usage.prune();
    }

    /** The GM budget per tick; a quarter of it while the lag guard holds, so builds and views slow down but go on. */
    private static long journalBytes() {
        return (long) GmConfig.JOURNAL_MAX_MB.get() << 20;
    }

    private static long journalAge() {
        return GmConfig.JOURNAL_MAX_DAYS.get() * 86_400_000L;
    }

    private long budget() {
        return lagGuard.lagging() ? GmConfig.workNanosPerTick() / 4 : GmConfig.workNanosPerTick();
    }

    /** A revert splits into at most this many pieces of consecutive writes (exact reverse order); more: by region. */
    static final int REVERT_PIECES = 64;

    /**
     * Run queued world calls while {@code nanos} last; {@code atLeastOne} at tick end, so the queue always progresses,
     * except while it waits out a call that ran past the tick length ({@link Pacer}: the server catches up meanwhile,
     * so back-to-back heavy calls cannot push it behind its tick schedule until vanilla's watchdog stops it, BUG-329).
     * Time used counts against this tick's GM budget.
     */
    private void runWorldCalls(long nanos, boolean atLeastOne) {
        if (worldCalls.isEmpty() || (!atLeastOne && nanos <= 0)) return;
        long start = System.nanoTime();
        if (paced && !pacer.ready(server.getTickCount())) return;
        long tick = server.tickRateManager().nanosecondsPerTick();
        Runnable call;
        while ((call = worldCalls.poll()) != null) {
            long t = System.nanoTime();
            call.run();
            long end = System.nanoTime();
            long wait = paced ? pacer.ran(t, end, tick, server.getTickCount()) : 0;
            if (end - t >= 1_000_000_000L) {
                LOG.info("Almighty: a call held the server thread {} ms; queued calls wait {} ticks so the server catches up",
                        (end - t) / 1_000_000L, wait);
            }
            if (end - start >= nanos || wait > 0) break;
        }
        usedThisTick += System.nanoTime() - start;
    }

    /** Between ticks: answer queued calls at once while this tick's budget lasts; the rest wait for tick end. */
    private void drainBetweenTicks() {
        drainQueued.set(false);
        runWorldCalls(budget() - usedThisTick, false);
    }

    /** Whether the lag guard holds GM work at its minimum. */
    public boolean lagging() {
        return lagGuard.lagging();
    }

    /**
     * Shutdown: close the bridge, log out bots (saved as players), remove rules from the bus, cancel jobs and remove
     * all tickets immediately (before Incoming's {@code StopDrain}).
     */
    void stop() {
        reloads.stop();
        dataPacks.stop();
        stopped = true;
        ua.zentix.almighty.packs.PackHost.uninstall();
        ua.zentix.almighty.documents.DocumentStore.listen(null);
        if (bridge != null) bridge.stop();
        bridge = null;
        for (Runnable call; (call = worldCalls.poll()) != null; ) call.run();
        bots.stop();
        rules.stop();
        jobs.cancelAll();
        status.stop();
        closeRuleChanges(true);
        strikeShots.stop();
        consistency.stop();
        journal.stop();
        audit.stop();
        requests.close();
        memory.close();
        areas.releaseAll();
    }

    static void stopped(MinecraftServer server) {
        Nodes.stop(server);
        ua.zentix.almighty.policy.rights.MethodDefaults.reset();
        if (current != null && current.server == server) current = null;
    }

    public MinecraftServer server() {
        return server;
    }

    public Feed feed() {
        return feed;
    }

    /** The bridge's lanes at the owner's sizes ({@code [bridge]} in almighty-common.toml, E8.5). */
    static ua.zentix.almighty.bridge.Lanes lanes() {
        java.util.Map<ua.zentix.almighty.bridge.Lanes.Lane, ua.zentix.almighty.bridge.Lanes.Size> sizes =
                new java.util.EnumMap<>(ua.zentix.almighty.bridge.Lanes.Lane.class);
        sizes.put(ua.zentix.almighty.bridge.Lanes.Lane.CALL, new ua.zentix.almighty.bridge.Lanes.Size(GmConfig.BRIDGE_CALL_THREADS.get(), GmConfig.BRIDGE_CALL_QUEUE.get()));
        sizes.put(ua.zentix.almighty.bridge.Lanes.Lane.WAIT, new ua.zentix.almighty.bridge.Lanes.Size(GmConfig.BRIDGE_WAIT_THREADS.get(), GmConfig.BRIDGE_WAIT_QUEUE.get()));
        sizes.put(ua.zentix.almighty.bridge.Lanes.Lane.POLL, new ua.zentix.almighty.bridge.Lanes.Size(GmConfig.BRIDGE_POLL_THREADS.get(), GmConfig.BRIDGE_POLL_QUEUE.get()));
        return Api.LANES.sized(sizes);
    }

    public ua.zentix.almighty.feed.Requests requests() {
        return requests;
    }

    public ua.zentix.almighty.memory.Memory memory() {
        return memory;
    }

    public Jobs jobs() {
        return jobs;
    }

    public Areas areas() {
        return areas;
    }

    public Rules rules() {
        return rules;
    }

    /**
     * G118: the change behind damage whose source carries no change tag, or 0: a mob a change acted on within the last two
     * minutes ({@link Journal#actedOn}), the owner of what hit (a summoned evoker's vex, a tagged skeleton's arrow), a
     * blast centred in a change's strike window. Only for victims that are someone's (others' players and pets): a
     * mob's fight with a mob costs nothing more. Server thread.
     */
    long attributed(net.minecraft.world.entity.LivingEntity victim, net.minecraft.world.damagesource.DamageSource source) {
        if (!(victim instanceof net.minecraft.server.level.ServerPlayer) && !(victim instanceof net.minecraft.world.entity.OwnableEntity)) return 0;
        for (net.minecraft.world.entity.Entity e : new net.minecraft.world.entity.Entity[] {source.getEntity(), source.getDirectEntity()}) {
            if (e == null || e instanceof net.minecraft.server.level.ServerPlayer) continue;
            long id = journal.actedOn(e.getUUID());
            if (id > 0) return id;
            net.minecraft.world.entity.Entity owner = e instanceof net.minecraft.world.entity.OwnableEntity o ? o.getOwner()
                    : e instanceof net.minecraft.world.entity.TraceableEntity t ? t.getOwner() : null;
            if (owner != null && !(owner instanceof net.minecraft.server.level.ServerPlayer)) {
                id = Math.max(ua.zentix.almighty.audit.Afterwards.changeOf(owner), journal.actedOn(owner.getUUID()));
                if (id > 0) return id;
            }
        }
        if (source.is(net.minecraft.tags.DamageTypeTags.IS_EXPLOSION) && source.getEntity() == null) {
            return journal.strikeAt(ua.zentix.almighty.world.Dims.id((net.minecraft.server.level.ServerLevel) victim.level()), victim.getX(), victim.getZ());
        }
        return 0;
    }

    /**
     * G110: damage by what change {@code change} summoned (its mob, their arrow, its TNT) on {@code victim}, decided
     * as that change's requester's blow: on another player or what is theirs it is others.harm through the rights table,
     * and harm undo cannot bring back is the owner's first (principle 5; the event cannot wait, so below the owner it is
     * refused unless the profile lifts it). Null to let it through. Server thread.
     */
    public String summonedDamageRefusal(net.minecraft.world.entity.LivingEntity victim, long change) {
        JsonObject meta = journal.describe(change);
        if (meta == null || !meta.has("agent")) return null;
        String agent = meta.get("agent").getAsString();
        if (ua.zentix.almighty.bridge.Agents.RESERVED.equals(agent)) return null;
        java.util.UUID requester = meta.has("requester") ? java.util.UUID.fromString(meta.get("requester").getAsString()) : null;
        if (ua.zentix.almighty.policy.effect.EffectReader.whose(victim, requester, bots::isBotName)
                != ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS) return null;
        String dim = ua.zentix.almighty.world.Dims.id((net.minecraft.server.level.ServerLevel) victim.level());
        net.minecraft.core.BlockPos p = victim.blockPosition();
        String why = gate.actorRefusal(agent, requester, "others.harm", ua.zentix.almighty.policy.Node.COMMAND, dim, new int[]{p.getX(), p.getY(), p.getZ()});
        if (why == null) why = gate.unrestorableRefusal(agent, requester, "others.harm");
        return why;
    }

    public Bots bots() {
        return bots;
    }

    public ua.zentix.almighty.world.Claims claims() {
        return claims;
    }

    /**
     * G30 (principle 2): others' claims are a liftable default, the content kind {@code others.claims}: no default row
     * grants it, so below the owner a box goes only where {@code player} may build (unasked, null: unclaimed chunks
     * only), unless a row names the kind for subject {@code s}. Why claims refuse the box, naming the kind; null if
     * nothing refuses. Server thread.
     */
    public String claimRefusal(ua.zentix.almighty.policy.rights.RightsTable.Subject s, java.util.UUID player,
                               net.minecraft.server.level.ServerLevel level, int minX, int minZ, int maxX, int maxZ) {
        if (!claims.active() || s.role() == ua.zentix.almighty.policy.Role.OWNER) return null;
        String why = claims.refusal(player, level, minX, minZ, maxX, maxZ);
        if (why == null || claimsLifted(s)) return null;
        return why + " (" + ua.zentix.almighty.policy.ContentLimits.CLAIMS + ")";
    }

    /** Whether a row lifts others' claims ({@code others.claims}) for subject {@code s}. */
    public boolean claimsLifted(ua.zentix.almighty.policy.rights.RightsTable.Subject s) {
        return s.role() == ua.zentix.almighty.policy.Role.OWNER || gate.contentLifted(s).test(ua.zentix.almighty.policy.ContentLimits.CLAIMS);
    }

    /** A rule creator as the table's subject: their role under the agent's ceiling (the agent at its floor unasked). */
    private ua.zentix.almighty.policy.rights.RightsTable.Subject creator(ua.zentix.almighty.rules.Declarative.Creator c,
                                                                          ua.zentix.almighty.policy.Role role) {
        return new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, c.player(),
                c.player() == null || ua.zentix.almighty.policy.Identity.verified(c.player()), c.agent(), policies.current().ceiling(c.agent()), 0);
    }

    public ua.zentix.almighty.policy.Roles roles() {
        return roles;
    }

    private final ua.zentix.almighty.feed.LiftedNotices lifted = new ua.zentix.almighty.feed.LiftedNotices();

    /** G130: the lifted rows each online player was told; new ones are told as they are lifted. */
    public ua.zentix.almighty.feed.LiftedNotices lifted() {
        return lifted;
    }

    public ua.zentix.almighty.packs.Packs packs() {
        return packs;
    }

    public ua.zentix.almighty.policy.ConfigFiles files() {
        return files;
    }

    public ua.zentix.almighty.knowledge.Norms norms() {
        return norms;
    }

    /** The world's profile, re-read when packs reload or the files change; server thread. */
    /**
     * Why {@code sender} (an agent speaking for its requester, or unasked at its floor) could not run {@code command}
     * itself, or null (E2.15: a run button is never more than its sender may do). The same layers its own call would
     * meet, without asking anyone: the forgery guard, then the decision by effect (content limits, kinds, the command
     * level, mod commands only at the player's own level, what undo cannot restore); the sender's rights as they are now. Server thread.
     */
    public String senderRefusal(ua.zentix.almighty.bridge.Caller sender, net.minecraft.commands.CommandSourceStack source, String command) {
        var policy = policies.current();
        String agent = sender.name();
        java.util.UUID requester = sender.requester();
        ua.zentix.almighty.policy.Role ceiling = policy.ceiling(agent);
        ua.zentix.almighty.policy.Role role = requester == null ? policy.floor(agent)
                : ua.zentix.almighty.policy.Role.min(Nodes.role(requester), ceiling);
        if (role == ua.zentix.almighty.policy.Role.OWNER) return null;
        String forged = ua.zentix.almighty.policy.Forgery.refusal(server.getCommands().getDispatcher(), source, command);
        if (forged != null) return forged;
        java.util.List<String> cmds = java.util.List.of(command);
        var list = effects.read(source, cmds, requester);
        net.minecraft.server.level.ServerPlayer player = requester == null ? null : server.getPlayerList().getPlayer(requester);
        int op = player == null ? 0 : Mc.opLevel(server, player.getGameProfile());
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance(profile(), role, op, ceiling, effects.levelNeeded(source, cmds), requester, agent));
        // An owner's question (principle 5) is not the sender's refusal: the click asks it as the clicker's own request.
        return d.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.REFUSE ? d.reason() : null;
    }

    /**
     * The allowance a command call runs with in {@code profile} (E2.2: from the rights table): {@code role} the requester's under the ceiling, or the agent's floor ({@code requester} null),
     * the requester's own op level, the level the commands need.
     */
    public ua.zentix.almighty.policy.effect.Decide.Allowance allowance(ua.zentix.almighty.policy.Profiles.Profile profile,
                                                                       ua.zentix.almighty.policy.Role role, int op,
                                                                       ua.zentix.almighty.policy.Role ceiling, int needed,
                                                                       java.util.UUID requester, String agent) {
        var s = new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester,
                requester == null || ua.zentix.almighty.policy.Identity.verified(requester), agent, ceiling, op);
        return ua.zentix.almighty.policy.effect.Effects.allowance(rights.table(profile), profile, s, needed, rights.now());
    }

    /**
     * E2.4, the {@code where} column by kind: below the owner, a zone denying a kind the command has where it acts (its
     * named coordinates, else its source's place) refuses it (403 {@code policy}, layer {@code zone}); unasked, a kind
     * the agent lacks is held for this call when every place of every effect with it lies wholly inside a zone whose
     * {@code agent_may} lists it. Commands that move where they run are refused before this while a zone denies a kind
     * ({@code Policy.Zone.guards}, {@code CommandZones}). Server thread.
     */
    ua.zentix.almighty.policy.effect.Decide.Allowance kindZones(ua.zentix.almighty.policy.Profiles.Profile profile,
                                                                ua.zentix.almighty.policy.effect.Decide.Allowance a,
                                                                ua.zentix.almighty.policy.rights.RightsTable.Subject s,
                                                                java.util.List<ua.zentix.almighty.policy.effect.Effect> list,
                                                                net.minecraft.commands.CommandSourceStack source) throws RpcException {
        if (a.owner() || policies.current().zones().isEmpty()) return a;
        var t = rights.table(profile);
        long now = rights.now();
        net.minecraft.world.phys.Vec3 at = source.getPosition();
        int[] here = {(int) Math.floor(at.x), (int) Math.floor(at.y), (int) Math.floor(at.z)};
        java.util.Set<String> held = new java.util.LinkedHashSet<>(a.kinds());
        java.util.Map<String, Boolean> inside = new java.util.HashMap<>();
        var dispatcher = server.getCommands().getDispatcher();
        // The shape is read as the parse alone sees it (level 4: a level-2 summon parses), with the call's own source.
        var parseAs = Mc.withLevel(source, 4);
        for (var e : list) {
            if (!e.parsed()) continue;
            // Where it acts, as one box: what it writes (CommandZones.shape: fill/clone/place extents), else the hull of
            // the points it names, else its source. A deny meets the box; an agent_may grant must hold all of it.
            var shape = ua.zentix.almighty.policy.CommandZones.shape(dispatcher, parseAs, e.command(), ua.zentix.almighty.policy.effect.EffectTable.EMPTY);
            int[] lo, hi;
            if (shape != null && shape.lo() != null) {
                lo = shape.lo();
                hi = shape.hi();
            } else {
                java.util.List<int[]> pts = shape != null && !shape.points().isEmpty() ? shape.points()
                        : !e.places().isEmpty() ? e.places() : java.util.List.of(here);
                lo = pts.get(0).clone();
                hi = pts.get(0).clone();
                for (int[] p : pts) {
                    for (int i = 0; i < 3; i++) {
                        lo[i] = Math.min(lo[i], p[i]);
                        hi[i] = Math.max(hi[i], p[i]);
                    }
                }
            }
            // A command that moves where it runs or forks is not known to stay in the box: never granted by a zone.
            boolean pinned = shape != null && !shape.moved() && e.forks() <= 1;
            var place = new ua.zentix.almighty.policy.rights.RightsTable.Place(e.dim(), lo, hi);
            for (String k : e.kinds()) {
                var row = t.refusedHere(s, k, place, now);
                if (row != null) {
                    String zone = row.where() instanceof ua.zentix.almighty.policy.rights.RightsTable.Meets m ? m.z().name() : row.source();
                    RpcException x = new RpcException(403, "policy", "Not allowed: zone " + zone + " denies "
                            + ua.zentix.almighty.policy.effect.Effect.words(k) + " (" + k + ") at " + lo[0] + " " + lo[1] + " " + lo[2]
                            + (java.util.Arrays.equals(lo, hi) ? "" : " .. " + hi[0] + " " + hi[1] + " " + hi[2]));
                    x.detail("layer", "zone");
                    com.google.gson.JsonArray kinds = new com.google.gson.JsonArray();
                    kinds.add(k);
                    x.detail("kinds", kinds);
                    x.detail("zone", zone);
                    throw x;
                }
                if (s.player() == null && !held.contains(k)) {
                    inside.merge(k, pinned && t.evaluate(s, java.util.Set.of(k), place, now).allowed(), Boolean::logicalAnd);
                }
            }
        }
        boolean more = false;
        for (var e : inside.entrySet()) if (e.getValue() && held.add(e.getKey())) more = true;
        return !more ? a : new ua.zentix.almighty.policy.effect.Decide.Allowance(a.profile(), a.role(), false, java.util.Set.copyOf(held),
                a.maxLevel(), a.opLevel(), a.ceilingLevel(), a.levelNeeded(), a.ownerDecidesUnrestorable());
    }

    /**
     * The restart wrapper on vanilla {@code stop} (E6.1, ADR-8): a countdown line to every player in their language, then
     * vanilla's stop, and the supervisor's exit code when the owner set {@code [restart] supervised}. What the agent is
     * told says whether the server comes back by itself. Server thread; 409 on a GameTest or single-player server.
     */
    public JsonObject stopServer() throws RpcException {
        var plan = new ua.zentix.almighty.work.Restart.Plan(GmConfig.RESTART_SUPERVISED.get(), GmConfig.RESTART_EXIT_CODE.get(),
                GmConfig.RESTART_COUNTDOWN.get());
        String key = plan.supervised() ? "almighty.restart" : "almighty.stop";
        ua.zentix.almighty.work.Restart.schedule(server, plan, left -> {
            for (var p : server.getPlayerList().getPlayers()) {
                if (p instanceof ua.zentix.almighty.bot.BotPlayer) continue;
                String lang = ua.zentix.almighty.feed.GmMessages.language(p);
                p.sendSystemMessage(left > 0 ? ua.zentix.almighty.policy.Prompts.line(key + ".countdown", lang, left)
                        : left < 0 ? ua.zentix.almighty.policy.Prompts.line("almighty.stop.cancelled", lang)
                        : ua.zentix.almighty.policy.Prompts.line(key + ".now", lang));
            }
        });
        return plan.json();
    }

    /** The owner's method defaults directory ({@code config/almighty/rights/}, E2.3). */
    public Path rightsDir() {
        return rightsDir;
    }

    /** The rights table (E2.2). */
    public ua.zentix.almighty.policy.rights.LiveTable rights() {
        return rights;
    }

    public ua.zentix.almighty.policy.Profiles.Profile profile() {
        profiles.refresh(server.getResourceManager(), System.currentTimeMillis());
        return profiles.active();
    }

    public ua.zentix.almighty.policy.Profiles.Loaded profiles() {
        return profiles;
    }

    /**
     * A world that chose no profile ({@code world.toml} missing) starts on the template its facts suggest with setup
     * open (F16): the agent asks the owner for two sentences, and without an answer the template stays. A single-player
     * world gets the singleplayer profile, setup done, and its host is the owner. GameTest writes its own profile.
     */
    void setupFresh() {
        boolean integrated = !server.isDedicatedServer();
        if (!(server instanceof net.minecraft.gametest.framework.GameTestServer) && !java.nio.file.Files.isRegularFile(profiles.worldToml())) {
            String profile = ua.zentix.almighty.policy.Setup.suggest(integrated, server.getDefaultGameType() == net.minecraft.world.level.GameType.CREATIVE,
                    server.getMaxPlayers(), server.getPlayerList().isUsingWhitelist());
            try {
                ua.zentix.almighty.policy.Setup.write(profiles.worldToml(), new ua.zentix.almighty.policy.Setup.World(profile, !integrated, false));
            } catch (java.io.IOException e) {
                LOG.warn("Almighty: could not write world.toml: {}", e.getMessage());
            }
            profiles.reread();
        }
        hostOwner();
    }

    /** On a single-player (integrated) world its host is the owner of their game (F16), whatever profile it chose since. */
    void hostOwner() {
        if (server.isDedicatedServer()) return;
        profiles.refresh(server.getResourceManager(), System.currentTimeMillis());
        com.mojang.authlib.GameProfile host = server.getSingleplayerProfile();
        if (host != null) Nodes.host(ua.zentix.almighty.platform.Mc.id(host));
    }

    /** Whether setup by conversation is still open for this world (F16): {@code {pending, profile, hint}} or null when done. */
    public JsonObject setup() {
        ua.zentix.almighty.policy.Setup.World w = profiles.world();
        if (!w.setupPending()) return null;
        JsonObject out = new JsonObject();
        out.addProperty("pending", true);
        out.addProperty("profile", w.profile());
        out.addProperty("hint", "Setup not done: read notes {id: \"almighty:setup\"}, then ask the owner once to tell you in two sentences "
                + "what this server is and how they play; from the answer write the norms and choose the profile (world.toml, the "
                + "same one if it fits): setup ends with that choice. Until then the " + w.profile() + " profile stays.");
        return out;
    }

    /**
     * A LAN guest (F16): on a single-player world opened to LAN, the first other player who joins makes the server
     * tell the agent, once per world, to ask the host whether friends may do everything here (a {@code setup} feed
     * event; the host's answer comes as their own /gm, and the profile is applied with their click).
     */
    public void lanGuest(net.minecraft.server.level.ServerPlayer guest, java.util.UUID host, boolean published) {
        if (!published || host == null || host.equals(guest.getUUID()) || bots.of(guest) != null) return;
        synchronized (profiles) {
            ua.zentix.almighty.policy.Setup.World w = profiles.world();
            if (w.lanAsked()) return;
            try {
                ua.zentix.almighty.policy.Setup.write(profiles.worldToml(), new ua.zentix.almighty.policy.Setup.World(w.profile(), w.setupPending(), true));
            } catch (java.io.IOException e) {
                LOG.warn("Almighty: could not write world.toml: {}", e.getMessage());
                return;
            }
        }
        net.minecraft.server.level.ServerPlayer hostPlayer = server.getPlayerList().getPlayer(host);
        JsonObject e = new JsonObject();
        e.addProperty("kind", "lan_guest");
        e.addProperty("host", hostPlayer == null ? host.toString() : ua.zentix.almighty.platform.Mc.name(hostPlayer.getGameProfile()));
        e.addProperty("guest", ua.zentix.almighty.platform.Mc.name(guest.getGameProfile()));
        e.addProperty("ask", "Ask the host once, in one short line, whether friends may do everything here; on yes, propose the "
                + (server.getDefaultGameType() == net.minecraft.world.level.GameType.CREATIVE ? "creative-friends" : "survival-friends")
                + " profile with their ticket (they apply it with a click); on no, survival-friends.");
        feed.add("setup", e);
    }

    public Decisions decisions() {
        return decisions;
    }

    /**
     * Declarative rules act for their creator (plan 4.12), asked again at every fire: rules need almighty.rules now;
     * a cancel only where the creator may build (zones, claims; an event without a place: only the owner); say and
     * commands with the creator's own rights, commands at the creator's level and through zones.
     */
    /** A rule's zones and claims: its commands' boxes where the creator's role is denied, or a claim they may not build in. */
    private void ruleZones(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.policy.Role role,
                           net.minecraft.commands.CommandSourceStack source, String command) throws RpcException {
        var subject = creator(c, role);
        ua.zentix.almighty.policy.CommandZones.check(server.getCommands().getDispatcher(), source, command, (node, dim, lo, hi) -> {
            String d = gate.zoneDenies(role, c.agent(), node, dim, lo, hi);
            if (d != null) throw new RpcException(403, "policy", d);
            // A rule's block edits go only where its creator may build (claims, unless others.claims is lifted), as its cancels do.
            if (node == ua.zentix.almighty.policy.Node.BUILD) {
                String refusal = claimRefusal(subject, c.player(), source.getLevel(), lo[0], lo[2], hi[0], hi[2]);
                if (refusal != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not run: " + refusal);
            }
        });
    }

    /** A rule's command decided by effect: who it runs as, what it takes, what it does. */
    record RuleDecision(ua.zentix.almighty.act.CommandRunner.As as, ua.zentix.almighty.policy.ContentLimits.Amounts takes,
                        java.util.List<ua.zentix.almighty.policy.effect.Effect> effects, long explosions, double size) {}

    /**
     * E1.2: a rule's (filled) command decided by effect as its creator below the owner, at add time and at each fire: the
     * creator's own source (the agent at its floor unasked), the allowance by kind in the world's profile (with the
     * owner's kind grants), the role's level under the ceiling, content limits; what undo cannot restore and the owner's {@code
     * confirm_first} kinds are refused (nobody is there to ask when a rule fires). A refusal for rights (allowance,
     * level, reset) carries {@link ua.zentix.almighty.rules.Guard#TURNS_OFF}: a command without fields then turns the
     * rule off at that fire, as when its creator loses {@code almighty.rules}. The amounts are read at the decided level (E0.6). Server thread.
     */
    RuleDecision decideRule(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.policy.Role role,
                            net.minecraft.server.level.ServerLevel level, net.minecraft.world.phys.Vec3 pos, String command) throws RpcException {
        // E2.6: a content kind a row grants the creator is not refused (none by default).
        return ua.zentix.almighty.policy.ContentLimits.lifting(gate.contentLifted(creator(c, role)), () -> decideRuleLifted(c, role, level, pos, command));
    }

    private RuleDecision decideRuleLifted(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.policy.Role role,
                            net.minecraft.server.level.ServerLevel level, net.minecraft.world.phys.Vec3 pos, String command) throws RpcException {
        net.minecraft.server.level.ServerPlayer player = c.player() == null ? null : server.getPlayerList().getPlayer(c.player());
        if (c.player() != null && player == null) throw RpcException.conflict(c.name() + " is offline: the rule's command runs as them");
        java.util.List<String> cmds = java.util.List.of(command);
        net.minecraft.commands.CommandSourceStack probe = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos,
                new ua.zentix.almighty.act.CommandRunner.As(0, player));
        var list = new java.util.ArrayList<>(effects.read(probe, cmds, c.player()));
        // G126: a rule's change never records players, so what it does to another player undo cannot bring back.
        list.replaceAll(e -> e.target() == ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS && e.kind() != null
                && e.kind().startsWith("others.") && !e.kind().equals("others.observe") ? e.withUndoable("none") : e);
        // A rule's fill runs in one go each fire, as a command call's: the same volume bound, from the parse (E2.10).
        ua.zentix.almighty.act.CommandVolume.check(ua.zentix.almighty.act.CommandVolume.of(list));
        // The owner's [safety] confirm_first: nobody is there to confirm when a rule fires.
        String listed = ua.zentix.almighty.policy.effect.Effects.listed(gate.confirmFirst(), list);
        if (listed != null) {
            throw new RpcException(403, "policy", "Not in a rule: \"" + command + "\" is something the owner wants confirmed each time (confirm_first: " + listed + ")");
        }
        int op = player == null ? 0 : Mc.opLevel(server, player.getGameProfile());
        var profile = profile();
        var allowance = allowance(profile, role, op, policies.current().ceiling(c.agent()), effects.levelNeeded(probe, cmds), c.player(), c.agent());
        allowance = kindZones(profile, allowance, new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, c.player(),
                c.player() == null || ua.zentix.almighty.policy.Identity.verified(c.player()), c.agent(), policies.current().ceiling(c.agent()), op),
                list, ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, new ua.zentix.almighty.act.CommandRunner.As(0, player)));
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance);
        if (d.outcome() != ua.zentix.almighty.policy.effect.Decide.Outcome.RUN) {
            boolean reset = d.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.ASK_OWNER;
            RpcException e = new RpcException(403, "policy", reset
                    ? "Not in a rule: \"" + command + "\" is " + d.reason() + " each time"
                    : "Not allowed: " + d.reason() + " (\"" + command + "\")");
            e.detail("layer", d.layer());
            if (!d.missing().isEmpty()) {
                com.google.gson.JsonArray m = new com.google.gson.JsonArray();
                d.missing().forEach(m::add);
                e.detail("kinds", m);
            }
            if (reset || !d.layer().equals(ua.zentix.almighty.policy.effect.Decide.CONTENT)) {
                e.detail(ua.zentix.almighty.rules.Guard.TURNS_OFF, new com.google.gson.JsonPrimitive(true));
            }
            throw e;
        }
        ua.zentix.almighty.act.CommandRunner.As as = new ua.zentix.almighty.act.CommandRunner.As(d.level(), player);
        net.minecraft.commands.CommandSourceStack runs = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, as);
        ua.zentix.almighty.policy.ContentLimits.Amounts takes = ua.zentix.almighty.policy.ContentLimits.command(server.getCommands().getDispatcher(), server, runs, command, effects.table());
        long explosions = 0;
        double size = 0;
        for (var x : list) {
            explosions += x.explosions();
            size += x.size();
        }
        return new RuleDecision(as, takes, list, explosions, size);
    }

    /**
     * E1.2: a new rule's command templates decided by effect as its creator at add time, where the creator stands (or at
     * the world spawn): a template without {@code {fields}} is the command that will run, so a kind the creator lacks is
     * refused now; one with fields is decided at each fire, once filled. Only below the owner. Server thread.
     */
    public void decideRuleTemplates(ua.zentix.almighty.rules.Declarative.Creator c, java.util.List<String> templates) throws RpcException {
        ua.zentix.almighty.policy.Role role = c.agent() == null ? ua.zentix.almighty.policy.Role.OWNER : gate.role(c.agent(), c.player());
        if (role == ua.zentix.almighty.policy.Role.OWNER) return;
        net.minecraft.server.level.ServerPlayer player = c.player() == null ? null : server.getPlayerList().getPlayer(c.player());
        net.minecraft.server.level.ServerLevel level = player == null ? server.overworld() : (net.minecraft.server.level.ServerLevel) player.level();
        net.minecraft.world.phys.Vec3 pos = player == null ? net.minecraft.world.phys.Vec3.atBottomCenterOf(Mc.spawnPos(level)) : player.position();
        net.minecraft.commands.CommandSourceStack at = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos,
                new ua.zentix.almighty.act.CommandRunner.As(0, player));
        for (String t : templates) {
            // The same forgery guard a command call gets below owner, on the template's parse (one with fields that do
            // not parse yet is read again filled, each time it runs).
            String forged = ua.zentix.almighty.policy.Forgery.refusal(server.getCommands().getDispatcher(), at, t);
            if (forged != null) throw new RpcException(403, "policy", forged);
            if (ua.zentix.almighty.rules.Declarative.hasFields(t)) continue;
            decideRule(c, role, level, pos, t);
        }
    }

    /** The last wake event told per request and rule (server thread): a burst within the merge window is told once. */
    private final java.util.Map<String, Long> wakesTold = new java.util.LinkedHashMap<>();

    /** G13: whether a call is the owner's own work (its rights are the owner's), so holds never stop it. */
    private boolean ownersWork(ua.zentix.almighty.bridge.Caller caller, JsonObject params) {
        try {
            return gate.rights(caller, params).effective() == ua.zentix.almighty.policy.Role.OWNER;
        } catch (RpcException | RuntimeException e) {
            return false;
        }
    }

    /** G22: when each player was last told that a rule stopped them (player and rule), at most once a minute. */
    private final Map<String, Long> canceledTold = new java.util.concurrent.ConcurrentHashMap<>();

    /** Whether {@code player} was told within the minute that rule {@code rule} stopped them (G22; tests). */
    public boolean toldCanceled(java.util.UUID player, String rule) {
        return canceledTold.containsKey(player + "\u0000" + rule);
    }

    private ua.zentix.almighty.rules.Guard ruleGuard() {
        return new ua.zentix.almighty.rules.Guard() {
            /** G22 (principle 7): the player a rule stopped hears which rule and whose, at most once a minute per rule. */
            public void canceled(ua.zentix.almighty.rules.Declarative.Creator c, Object event, String rule) {
                if (!ua.zentix.almighty.platform.Platform.present()) return;
                var who = ua.zentix.almighty.platform.Platform.get().events().player(event);
                if (!(who instanceof net.minecraft.server.level.ServerPlayer p) || bots.of(p) != null) return;
                long now = System.currentTimeMillis();
                String key = p.getUUID() + "\u0000" + rule;
                Long last = canceledTold.get(key);
                if (last != null && now - last < 60_000) return;
                canceledTold.put(key, now);
                if (canceledTold.size() > 4096) canceledTold.entrySet().removeIf(e -> now - e.getValue() >= 60_000);
                p.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get("almighty.rule.canceled",
                        ua.zentix.almighty.feed.GmMessages.language(p), rule, c.describe()));
            }

            /** E5.3: a wake is a system request of the creator's agent; a player's rule carries a ticket of the creator. */
            public void wake(ua.zentix.almighty.rules.Declarative.Creator c, String rule, String note, String key, JsonObject fields, int used,
                             int perHour) {
                String agent = c.agent() != null ? c.agent() : GmConfig.FEED_DEFAULT_AGENT.get();
                // Minted only when the wake starts a new message (Requests.system): never one per fire.
                java.util.function.Supplier<String> ticket = c.player() == null ? null : () -> {
                    String id = ua.zentix.almighty.policy.Tickets.newId();
                    tickets.mint(id, c.player(), c.name(), agent, 0, ua.zentix.almighty.policy.Identity.verified(c.player()), true);
                    return id;
                };
                String event = fields == null ? "" : fields.toString();
                String text = note + "\nEvent: " + (event.length() > 1500 ? event.substring(0, 1500) + "…" : event);
                long now = System.currentTimeMillis();
                String request = requests.system(rule, agent, c.agent(), c.player(), c.name(), ticket, text, key, now, used, perHour);
                if (request == null) return;   // dropped (every open request is being worked on): nothing to take
                // E5.6: a harness that follows the feed (the chat channel) wakes its session on this; the request itself
                // is taken with requests.take (only by this agent). A burst merged into one request wakes it once.
                String last = request + "@" + rule;
                Long seen = wakesTold.put(last, now);
                if (seen != null && now - seen < ua.zentix.almighty.feed.Requests.WAKE_MERGE_MS) return;
                wakesTold.keySet().removeIf(k -> !k.equals(last) && wakesTold.size() > 256);
                JsonObject e = new JsonObject();
                e.addProperty("agent", agent);
                e.addProperty("rule", rule);
                e.addProperty("request", request);
                feed.add("wake", e);
            }

            /** E3.5: every fire, a script's included, writes into the rule's minute change (stability M9). */
            public <T> T recorded(ua.zentix.almighty.rules.Declarative.Creator c, String rule, java.util.function.Supplier<T> work) {
                return Journal.with(ruleChange(c, rule), work::get);
            }

            public boolean owner(ua.zentix.almighty.rules.Declarative.Creator c) {
                return c.agent() == null || gate.role(c.agent(), c.player()) == ua.zentix.almighty.policy.Role.OWNER;
            }

            public String lacks(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.policy.Node node) {
                return gate.holds(c.agent(), c.player(), node) ? null : "no " + node.key() + " any more";
            }

            /** The event's place: a block event's position, else its entity's; null for an event without one. */
            private Object[] place(Object e) {
                ua.zentix.almighty.platform.GameEvents.Place at = ua.zentix.almighty.platform.Platform.get().events().place(e);
                return at == null ? null : new Object[]{at.level(), at.pos()};
            }

            public String cancel(ua.zentix.almighty.rules.Declarative.Creator c, Object e) {
                if (owner(c)) return null;
                Object[] at = place(e);
                if (at == null) return "this event has no place in the world; server-wide cancels need the owner";
                if (!gate.holds(c.agent(), c.player(), ua.zentix.almighty.policy.Node.BUILD)) return c.describe() + " may not build";
                net.minecraft.server.level.ServerLevel level = (net.minecraft.server.level.ServerLevel) at[0];
                net.minecraft.core.BlockPos pos = (net.minecraft.core.BlockPos) at[1];
                int[] p = {pos.getX(), pos.getY(), pos.getZ()};
                String zone = gate.zoneDenies(gate.role(c.agent(), c.player()), c.agent(), ua.zentix.almighty.policy.Node.BUILD,
                        ua.zentix.almighty.world.Dims.id(level), p, p);
                if (zone != null) return zone;
                return claimRefusal(creator(c, gate.role(c.agent(), c.player())), c.player(), level, p[0], p[2], p[0], p[2]);
            }

            public void say(ua.zentix.almighty.rules.Declarative.Creator c, String text, String to, String style) throws RpcException {
                // Only a chat line to the creator themself is a reply; anyone else, or a title, speaks to all.
                boolean all = ua.zentix.almighty.rules.Declarative.speaksToAll(to, style, c);
                if (!owner(c)) {
                    if (ua.zentix.almighty.policy.Forgery.prefix(text)) throw new RpcException(403, "policy", "Rule text may not carry " + ua.zentix.almighty.act.Chat.RESERVED);
                    ua.zentix.almighty.policy.Node node = all ? ua.zentix.almighty.policy.Node.SPEAK_ALL : ua.zentix.almighty.policy.Node.SPEAK_REPLY;
                    if (!gate.holds(c.agent(), c.player(), node)) throw new RpcException(403, "policy", c.describe() + " may not " + node.description());
                }
                JsonObject p = new JsonObject();
                p.addProperty("text", text);
                p.addProperty("style", style);
                if (to != null) p.addProperty("to", to);
                ua.zentix.almighty.act.Chat.say(server, new ua.zentix.almighty.bridge.Args(p));
            }

            public void command(ua.zentix.almighty.rules.Declarative.Creator c, Object e, String command, String rule) throws RpcException {
                Object[] at = place(e);
                if (at == null) {
                    // A player event's commands run where the player stands (checked there); only a cancel ignores it.
                    ua.zentix.almighty.platform.GameEvents.Place actor = ua.zentix.almighty.platform.Platform.get().events().actor(e);
                    if (actor != null) at = new Object[]{actor.level(), actor.pos()};
                }
                net.minecraft.server.level.ServerLevel level = at == null ? server.overworld() : (net.minecraft.server.level.ServerLevel) at[0];
                net.minecraft.world.phys.Vec3 pos = net.minecraft.world.phys.Vec3.atBottomCenterOf(at == null ? Mc.spawnPos(level) : (net.minecraft.core.BlockPos) at[1]);
                ua.zentix.almighty.policy.Role role = c.agent() == null ? ua.zentix.almighty.policy.Role.OWNER : gate.role(c.agent(), c.player());
                // The owner's rule: as the GM, or as the owner's own player at level 4 while they are online. Below the
                // owner the decision by effect picks the source and level (decideRule).
                ua.zentix.almighty.act.CommandRunner.As as = c.player() == null || server.getPlayerList().getPlayer(c.player()) == null
                        ? ua.zentix.almighty.act.CommandRunner.As.GM : new ua.zentix.almighty.act.CommandRunner.As(4, server.getPlayerList().getPlayer(c.player()));
                if (role != ua.zentix.almighty.policy.Role.OWNER) {
                    // The filled command, not only the template: plain-name fills could still complete a forged prefix.
                    String forged = ua.zentix.almighty.policy.Forgery.refusal(server.getCommands().getDispatcher(),
                            ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, as), command);
                    if (forged != null) throw new RpcException(403, "policy", forged);
                    // E1.2, E1.3 (every world): by effect the filled command is decided as the creator's own request (allowance
                    // by kind, the role's level under the ceiling, content limits), its zones and claims checked, its amounts
                    // and owner limits charged; it runs at the decided level.
                    RuleDecision d = decideRule(c, role, level, pos, command);
                    net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, d.as());
                    ruleZones(c, role, source, command);
                    liveCaps(c.player(), c.agent(), d.effects(), source);
                    gate.charge(c.agent(), c.player(), d.takes(), d.explosions(), d.size());
                    final ua.zentix.almighty.act.CommandRunner.As decided = d.as();
                    Journal.with(ruleChange(c, rule), () -> {
                        ua.zentix.almighty.act.CommandRunner.runAs(server, level, pos, java.util.List.of(command), decided);
                        return null;
                    });
                    return;
                }
                // Stability M9: the rule's block writes are journaled like a call's, so `changes` lists them and
                // `undo {change}` reverts them. A change collects one rule's writes for up to a minute (a rule may
                // fire every tick; one change per fire would push agents' own changes out of the index).
                final ua.zentix.almighty.act.CommandRunner.As runAs = as;
                Journal.with(ruleChange(c, rule), () -> {
                    ua.zentix.almighty.act.CommandRunner.runAs(server, level, pos, java.util.List.of(command), runAs);
                    return null;
                });
            }
        };
    }

    /**
     * {@code role {player, role, duration? | until?}} (plan 4.10, O17): give a player a role of the ladder (or
     * {@code clear}) in {@code config/almighty/roles.json}, as {@code /almighty role} does. Friction follows origin:
     * in-process (the console) as the owner; for a request, with that player's rights (admins and owners only, and
     * only roles below their own); the agent's own initiative applies at once only when it restricts (owners online
     * are told), and a grant waits for the owner's approval (a holder of {@code almighty.policy.approve}). Server thread.
     */
    public JsonObject role(ua.zentix.almighty.bridge.Args a, com.mojang.authlib.GameProfile looked) throws RpcException {
        String name = a.string("player");
        String roleName = a.string("role").toLowerCase(java.util.Locale.ROOT);
        ua.zentix.almighty.policy.Role role = roleName.equals("clear") ? null : ua.zentix.almighty.policy.Role.parse(roleName);
        if (role == null && !roleName.equals("clear")) throw RpcException.badRequest("role: guest, member, builder, admin, or clear");
        if (a.has("duration") && a.has("until")) throw RpcException.badRequest("duration or until, not both");
        long until = 0;
        if (a.has("duration")) {
            java.time.Duration d = ua.zentix.almighty.policy.Roles.parse(a.string("duration"));
            if (d == null) throw RpcException.badRequest("duration such as 30m, 3h, 2d");
            until = System.currentTimeMillis() + d.toMillis();
        } else if (a.has("until")) {
            until = ua.zentix.almighty.policy.RoleCalls.until(a.string("until"), policies.current().timezone(), java.time.Instant.now());
        }
        net.minecraft.server.level.ServerPlayer online = Mc.playerByName(server, name);
        // The cache lookup (which may ask Mojang) ran on the bridge thread: `looked`.
        com.mojang.authlib.GameProfile profile = online != null ? online.getGameProfile() : looked;
        if (profile == null) throw RpcException.notFound("No player " + name + " (they must have joined this server)");
        java.util.UUID id = Mc.id(profile);
        ua.zentix.almighty.policy.Roles.Grant before = roles.grant(id);
        ua.zentix.almighty.policy.Role granter;
        String by;
        Confirmations.Pending approved = Confirmations.running();
        boolean ownerApproved = approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.method.equals("role")
                && approved.node == ua.zentix.almighty.policy.Node.POLICY_APPROVE && approved.decider != null;
        // An approval is bound to the player it was shown for, not to whoever holds that name now.
        if (ownerApproved && (!a.raw().has(ROLE_PLAYER) || !a.raw().get(ROLE_PLAYER).getAsString().equals(id.toString()))) {
            throw RpcException.conflict(name + " is not the player this was proposed for: not applied");
        }
        if (ownerApproved) {
            // G128: an approval gives what its decider could give themself, never more (an admin holding a delegated
            // almighty.policy.approve gives roles below their own, bound by their own grant's end).
            granter = Nodes.role(approved.decider);
            by = approved.deciderName + " (approved)";
        } else if (a.caller().agent() == null) {
            granter = ua.zentix.almighty.policy.Role.OWNER;
            by = a.caller().name();
        } else if (a.caller().requester() != null) {
            Gate.Rights r = gate.rights(a.caller(), a.raw());
            granter = r.effective();
            by = r.ticket().name() + " via " + a.caller().name();
            if (!granter.atLeast(ua.zentix.almighty.policy.Role.ADMIN)) throw new RpcException(403, "policy", "Only admins and owners give roles");
        } else {
            by = a.caller().name() + " (on its own)";
            if (ua.zentix.almighty.policy.RoleCalls.grants(before, role, until)) {
                // A grant on the agent's own initiative: one owner's approval, as for a granting policy edit.
                String text = "role: the agent proposes " + Mc.name(profile) + " → " + roleName
                        + (until == 0 ? "" : " until " + java.time.Instant.ofEpochMilli(until).atZone(policies.current().timezone())
                        .toLocalDateTime().withSecond(0).withNano(0));
                JsonObject proposal = a.raw().deepCopy();
                proposal.addProperty(ROLE_PLAYER, id.toString());
                Confirmations.Pending pending = decisions.confirmations().ask(Confirmations.Kind.ADMIN, a.caller(), "role", proposal,
                        null, ua.zentix.almighty.policy.Node.POLICY_APPROVE, null, "the agent", text);
                // G128 (principle 3): whoever approves it holds a role above both the one given and the one replaced.
                ua.zentix.almighty.policy.Role reach = role == null ? ua.zentix.almighty.policy.Role.GUEST : role;
                if (before != null && before.role().compareTo(reach) > 0) reach = before.role();
                pending.needed = ua.zentix.almighty.policy.Role.values()[Math.min(reach.ordinal() + 1, ua.zentix.almighty.policy.Role.OWNER.ordinal())];
                if (pending.count() == 1) decisions.prompt(pending);
                throw Confirmations.waiting(pending, "the owner (it grants a role)");
            }
            granter = ua.zentix.almighty.policy.Role.OWNER;
        }
        String why = roles.setUntil(id, Mc.name(profile), role, until, granter,
                ownerApproved ? ua.zentix.almighty.policy.Roles.boundBy(approved.decider, granter)
                        : a.caller().agent() != null ? ua.zentix.almighty.policy.Roles.boundBy(a.caller().requester(), granter) : null, by);
        if (why != null) throw new RpcException(403, "policy", why);
        Nodes.refresh(server);
        // G52: a grant on a ticket applies at once (an owner or admin asked), and the requester gets the server's own
        // rendering of it with [Undo], as grant's receipt: the GM's reading of their words, which others' text could steer.
        if (a.caller().agent() != null && a.caller().requester() != null && !ownerApproved
                && ua.zentix.almighty.policy.RoleCalls.grants(before, role, until)) {
            String words = "the " + roleName + " role for " + Mc.name(profile) + (until == 0 ? ", always" : ", until "
                    + java.time.Instant.ofEpochMilli(until).atZone(policies.current().timezone()).toLocalDateTime().withSecond(0).withNano(0)
                    .toString().replace('T', ' '));
            decisions.grantReceipt(List.of(a.caller().requester()), words, by);
        }
        if (a.caller().agent() != null && a.caller().requester() == null && !ownerApproved) {
            decisions.tellOwners("The agent " + a.caller().name() + " changed " + Mc.name(profile) + "'s role on its own (only restricting): "
                    + roleName + ". Change back: /almighty role " + Mc.name(profile) + " " + (before == null ? "clear" : before.role().id()));
        }
        JsonObject out = new JsonObject();
        out.addProperty("player", Mc.name(profile));
        out.addProperty("uuid", id.toString());
        out.addProperty("role", roleName);
        if (until != 0) out.addProperty("until", java.time.Instant.ofEpochMilli(until).atZone(policies.current().timezone()).toOffsetDateTime().toString());
        JsonObject undo = new JsonObject();
        undo.addProperty("player", Mc.name(profile));
        undo.addProperty("role", before == null ? "clear" : before.role().id());
        if (before != null && before.until() != 0) {
            out.addProperty("previous_until", java.time.Instant.ofEpochMilli(before.until()).atZone(policies.current().timezone()).toOffsetDateTime().toString());
        }
        out.addProperty("previous", before == null ? "none" : before.role().id());
        out.add("undo", undo);
        return out;
    }

    /**
     * {@code grant {kind, role, until? ("HH:MM" | "tonight") | duration? | always?}} (E2.14, L4 "words never grant
     * rights"): the agent proposes a time-bound row of the rights table from the owner's words ("members may use
     * explosives tonight"), stored in {@code kind-grants.json} beside the owner's clicked grants. {@code kind} is an
     * effect kind or a method node; never one of {@link ua.zentix.almighty.policy.Roles#NEVER_GRANTED}, never to guests
     * or owners. Origin friction: from the console, an in-process call or the owner's own request it applies at once,
     * and the owner always gets a server-rendered receipt of the row with [Undo] (the row is the GM's reading of the
     * words, which others' text in its context could steer); from any other origin it waits for the owner's click on a
     * server-rendered summary ({@code almighty.policy.approve}). Server thread.
     */
    public JsonObject grant(ua.zentix.almighty.bridge.Args a) throws RpcException {
        String kind = a.string("kind");
        ua.zentix.almighty.policy.Role role = ua.zentix.almighty.policy.Role.parse(a.string("role").toLowerCase(java.util.Locale.ROOT));
        if (role == null || role == ua.zentix.almighty.policy.Role.GUEST || role == ua.zentix.almighty.policy.Role.OWNER) {
            throw RpcException.badRequest("role: member, builder or admin (that role and up)");
        }
        ua.zentix.almighty.policy.Node node = null;
        if (!ua.zentix.almighty.policy.Profiles.KINDS.contains(kind)) {
            node = ua.zentix.almighty.policy.Nodes.node(ua.zentix.almighty.policy.rights.RightsCompiler.NODE + kind);
            if (node == null) throw RpcException.badRequest("kind: an effect kind (" + String.join(", ", ua.zentix.almighty.policy.Profiles.KINDS)
                    + ") or a method node such as web.read");
        }
        int given = (a.has("until") ? 1 : 0) + (a.has("duration") ? 1 : 0) + (a.bool("always", false) ? 1 : 0);
        if (given != 1) throw RpcException.badRequest("one of until (\"HH:MM\" or \"tonight\"), duration (30m, 3h, 2d) or always: true");
        long until = 0;
        java.time.ZoneId zone = policies.current().timezone();
        if (a.has("until")) {
            String u = a.string("until");
            until = ua.zentix.almighty.policy.RoleCalls.until(u.equalsIgnoreCase("tonight") ? "06:00" : u, zone, java.time.Instant.now());
        } else if (a.has("duration")) {
            java.time.Duration d = ua.zentix.almighty.policy.Roles.parse(a.string("duration"));
            if (d == null) throw RpcException.badRequest("duration such as 30m, 3h, 2d");
            until = System.currentTimeMillis() + d.toMillis();
        }
        Confirmations.Pending approved = Confirmations.running();
        boolean ownerApproved = approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.method.equals("grant")
                && approved.node == ua.zentix.almighty.policy.Node.POLICY_APPROVE && approved.decider != null;
        // The end the owner was shown, fixed when it was proposed (server-set; never from the agent's own call).
        if (ownerApproved && a.raw().get(GRANT_UNTIL) instanceof com.google.gson.JsonPrimitive u) until = u.getAsLong();
        String words = (node == null ? ua.zentix.almighty.policy.effect.Effect.words(kind) + " (" + kind + ")" : node.description() + " (" + node.key() + ")")
                + " for " + role.id() + "s and up, " + (until == 0 ? "always" : "until "
                + java.time.Instant.ofEpochMilli(until).atZone(zone).toLocalDateTime().withSecond(0).withNano(0).toString().replace('T', ' '));
        boolean ownersRequest = a.caller().requester() != null
                && gate.rights(a.caller(), a.raw()).effective() == ua.zentix.almighty.policy.Role.OWNER;
        String by;
        if (a.caller().agent() == null) by = a.caller().name();
        else if (ownerApproved) by = approved.deciderName + " (approved)";
        else if (ownersRequest) by = gate.rights(a.caller(), a.raw()).ticket().name() + "'s words via " + a.caller().name();
        else {
            // Any other origin: the owner's own click on the server's summary, never the agent's words.
            JsonObject proposal = a.raw().deepCopy();
            proposal.addProperty(GRANT_UNTIL, until);
            Confirmations.Pending pending = decisions.confirmations().ask(Confirmations.Kind.ADMIN, a.caller(), "grant", proposal,
                    null, ua.zentix.almighty.policy.Node.POLICY_APPROVE, null, "the agent", "grant: the agent proposes " + words);
            // G128: a right lifted for a role is the owner's table: only an owner approves it.
            pending.needed = ua.zentix.almighty.policy.Role.OWNER;
            if (pending.count() == 1) decisions.prompt(pending);
            throw Confirmations.waiting(pending, "the owner (it grants a right)");
        }
        String why = node == null ? roles.grantEffect(kind, role, until, by) : roles.grantKind(node, role, until, by);
        if (why != null) throw new RpcException(403, "policy", why);
        Nodes.refresh(server);
        // The receipt: the server's own rendering of the row, with [Undo] (the call's journal change restores the file).
        Journal.Change change = Journal.current();
        decisions.grantReceipt(ownersRequest ? List.of(a.caller().requester()) : policies.current().owners(), words, by);
        LOG.info("Almighty: granted {} (by {})", words, by);
        JsonObject out = new JsonObject();
        out.addProperty("kind", kind);
        out.addProperty("role", role.id());
        if (until != 0) out.addProperty("until", java.time.Instant.ofEpochMilli(until).atZone(zone).toOffsetDateTime().toString());
        out.addProperty("receipt", words);
        if (change != null) out.addProperty("change", change.id);
        return out;
    }

    /** The end of a proposed grant as the owner was shown it (set by the server at ask time, read at the approved replay). */
    static final String GRANT_UNTIL = "_grant_until";

    /** The UUID a role proposal was made for (set by the server at ask time, checked at the approved replay). */
    static final String ROLE_PLAYER = "_role_player";

    /** How long one journal change collects a rule's writes before the next fire opens a new one. */
    static final long RULE_CHANGE_TICKS = 1200;
    /** Open journal changes of declarative rules, by creator and rule; closed after {@link #RULE_CHANGE_TICKS}. */
    private final java.util.Map<String, Journal.Change> ruleChanges = new java.util.HashMap<>();
    private final java.util.Map<String, Long> ruleChangeOpened = new java.util.HashMap<>();

    /**
     * The open change for a GM datapack's functions (E6.3, server thread): one per pack, open for up to
     * {@link #RULE_CHANGE_TICKS} as a rule's (method {@code pack <name>}, agent {@code internal}: the pack is the owner's,
     * what its functions do is the GM's work, so {@code undo since … all} reverts it).
     */
    private Journal.Change packChange(String pack) {
        String key = "pack/" + pack;
        Journal.Change open = ruleChanges.get(key);
        if (open != null) return open;
        Journal.Change change = journal.begin(ua.zentix.almighty.bridge.Caller.INTERNAL.name(), "pack " + pack, null);
        ruleChanges.put(key, change);
        ruleChangeOpened.put(key, (long) server.getTickCount());
        return change;
    }

    /** The open change for this rule's writes (server thread), opening one if none is open. */
    private Journal.Change ruleChange(ua.zentix.almighty.rules.Declarative.Creator c, String rule) {
        String key = (c.agent() == null ? "" : c.agent()) + "/" + (c.player() == null ? "" : c.player()) + "/" + rule;
        Journal.Change open = ruleChanges.get(key);
        if (open != null) return open;
        Journal.Change change = journal.begin(c.agent() == null ? ua.zentix.almighty.bridge.Caller.INTERNAL.name() : c.agent(),
                "rule " + rule, c.player());
        // G13: a rule's commands meet other requests' holds (its creator owns what it writes); the owner's rules pass.
        change.guarded = c.agent() != null && !ruleGuard().owner(c);
        ruleChanges.put(key, change);
        ruleChangeOpened.put(key, (long) server.getTickCount());
        return change;
    }

    /**
     * The open change for a bot's work (E3.6, server thread): one per bot, agent and requester, open for up to
     * {@link #RULE_CHANGE_TICKS} as a rule's (method {@code bot <name>}, the program's requester), so undo reverts what the
     * bot did for that request.
     */
    public Journal.Change botChange(String bot, String agent, java.util.UUID requester) {
        String key = "bot " + bot + "/" + agent + "/" + (requester == null ? "" : requester);
        Journal.Change open = ruleChanges.get(key);
        if (open != null) return open;
        Journal.Change change = journal.begin(agent, "bot " + bot, requester);
        ruleChanges.put(key, change);
        ruleChangeOpened.put(key, (long) server.getTickCount());
        return change;
    }

    /** Close rule changes older than {@link #RULE_CHANGE_TICKS} (every change when {@code all}), server thread. */
    private void closeRuleChanges(boolean all) {
        if (ruleChanges.isEmpty()) return;
        long now = server.getTickCount();
        for (var it = ruleChanges.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!all && now - ruleChangeOpened.get(entry.getKey()) < RULE_CHANGE_TICKS) continue;
            entry.getValue().release();
            ruleChangeOpened.remove(entry.getKey());
            it.remove();
        }
    }

    /** Close every open rule change now, so it can be reverted at once (GameTest, server stop). */
    public void closeRuleChanges() {
        closeRuleChanges(true);
    }

    /**
     * Who a command runs as (plan 4.3): in-process at level 4; unasked at the trust floor's level; for a request, as
     * that player (their entity, at the higher of their op level and their role's level, capped by the ceiling).
     */
    public ua.zentix.almighty.act.CommandRunner.As commandAs(Gate.Rights r) throws RpcException {
        if (r == null) return ua.zentix.almighty.act.CommandRunner.As.GM;
        if (r.ticket() == null) return new ua.zentix.almighty.act.CommandRunner.As(r.floor().commandLevel(), null);
        Confirmations.Pending approved = Confirmations.running();
        if (approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.decider != null) {
            // An admin approved this one command: it runs as the player who asked, with the admin's level.
            net.minecraft.server.level.ServerPlayer asker = server.getPlayerList().getPlayer(approved.requester);
            net.minecraft.server.level.ServerPlayer admin = server.getPlayerList().getPlayer(approved.decider);
            if (asker == null) throw RpcException.conflict(approved.requesterName + " is offline");
            int level = Math.max(admin == null ? 0 : Mc.opLevel(server, admin.getGameProfile()), Nodes.role(approved.decider).commandLevel());
            return new ua.zentix.almighty.act.CommandRunner.As(Math.min(level, r.ceiling().commandLevel()), asker);
        }
        net.minecraft.server.level.ServerPlayer p = server.getPlayerList().getPlayer(r.ticket().player());
        if (p == null) throw RpcException.conflict(r.ticket().name() + " is offline: a request runs as its player, who must be online");
        int level = Math.max(Mc.opLevel(server, p.getGameProfile()), Nodes.role(p.getUUID()).commandLevel());
        return new ua.zentix.almighty.act.CommandRunner.As(Math.min(level, r.ceiling().commandLevel()), p);
    }

    /**
     * Feedback F8 (and F8a's answer): before a {@code command} or {@code function} call runs, its commands are read by
     * effect; each one the reader classifies {@code world.explosive} opens a strike window of the call's change around
     * every place it acts at (its source's position if it names none), so a delayed strike's untagged blasts there
     * are journaled too ({@link Journal#strike}). Any command whose effect-table entry names a {@code reach}, whatever
     * its kind (a mod's terraform as much as its nuke, E3.10), also gets an area snapshot of that reach
     * ({@link ua.zentix.almighty.audit.StrikeShots}): what it changes there without the write hook (sections written
     * straight, swapped section objects) is recorded when the window closes; an explosive command without one gets the
     * window's own reach. Returns the explosive commands (empty: none, or no change records this call), for the
     * result's {@code explosions} line. Server thread; never fails the call.
     */
    public java.util.List<String> strikes(ua.zentix.almighty.bridge.Caller caller, String method, JsonObject params,
                                          ua.zentix.almighty.act.CommandRunner.As as) {
        Journal.Change change = Journal.current();
        if (change == null) return java.util.List.of();
        try {
            java.util.List<String> commands = Confirmations.commands(method, params);
            if (commands.size() > ua.zentix.almighty.policy.effect.Effects.MAX_READ_COMMANDS) return java.util.List.of();
            net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server,
                    new ua.zentix.almighty.bridge.Args(params, caller), as);
            java.util.List<String> out = new ArrayList<>();
            for (var e : effects.read(source, commands, caller.requester())) {
                boolean explosive = e.kinds().contains("world.explosive");
                // The table's reach for this command (a nuke's ruins reach far beyond a missile's crater; a mod's
                // terraform names its own), else the window's for an explosive one; no reach and not explosive: nothing.
                var match = e.matched() == null ? null : effects.table().lookup(java.util.List.of(e.matched().split("\\.")));
                int named = match != null ? match.entry().reach() : 0;
                if (!explosive && named <= 0) continue;
                int reach = named > 0 ? named : Journal.STRIKE_REACH;
                if (explosive) out.add(e.command());
                // Kept even if the call itself writes nothing: a delayed strike records into it later (F8 review).
                change.keep();
                String dim = e.dim() != null ? e.dim() : ua.zentix.almighty.platform.Mc.id(source.getLevel().dimension()).toString();
                // F8b: the box is copied too, so what a mod breaks without an Explosion is recorded when the window closes.
                net.minecraft.server.level.ServerLevel level = dim.equals(ua.zentix.almighty.platform.Mc.id(source.getLevel().dimension()).toString())
                        ? source.getLevel() : ua.zentix.almighty.world.Dims.level(server, dim);
                java.util.List<int[]> at = new ArrayList<>(e.places().subList(0, Math.min(16, e.places().size())));
                if (at.isEmpty()) at.add(new int[] {(int) Math.floor(source.getPosition().x), 0, (int) Math.floor(source.getPosition().z)});
                for (int[] p : at) {
                    // Untagged explosions centred near it belong to an explosive command's change only.
                    if (explosive) journal.strike(change.id, dim, p[0], p[2]);
                    if (level != null) strikeShots.take(change.id, level, p[0], p[2], reach);
                }
            }
            return out;
        } catch (RpcException | RuntimeException e) {
            LOG.debug("Almighty: strike windows skipped: {}", e.toString());
            return java.util.List.of();
        }
    }

    /** The {@code explosions} line of an explosive command's result: what its undo covers. */
    public static JsonObject explosions() {
        JsonObject o = new JsonObject();
        o.addProperty("undo", true);
        o.addProperty("within", Journal.STRIKE_REACH);
        o.addProperty("seconds", Journal.STRIKE_TICKS / 20);
        return o;
    }

    public ua.zentix.almighty.audit.StrikeShots strikeShots() {
        return strikeShots;
    }

    public ua.zentix.almighty.policy.effect.Effects effects() {
        return effects;
    }


    /** A call's commands decided by effect: who they run as, what they take from the quotas, and the decision. */
    public record ByEffect(ua.zentix.almighty.act.CommandRunner.As as, ua.zentix.almighty.policy.ContentLimits.Amounts takes,
                           java.util.List<ua.zentix.almighty.policy.effect.Effect> effects,
                           ua.zentix.almighty.policy.effect.Decide.Decision decision, long explosions, double size) {}

    /** The server tick of the last decision by effect (GameTest: decided and run in the same task). */
    private volatile int decidedAt = -1;

    public int decidedAt() {
        return decidedAt;
    }

    /**
     * Feedback F5 (design 3.1): {@code commands} decided by effect on the server thread, in the task that then runs
     * them (selectors are resolved once; nothing changes between the check and the run). Content limits, the allowance
     * by kind in the world's profile, the command level (the role's {@code max_level}, never below the player's own op
     * level, under the ceiling; an unclassified mod command only at the player's own level), then what undo cannot
     * restore on others or the world asks an owner first (principle 5, E3.9); everything else runs at once as the requester's own source, or the agent at its floor unasked.
     * Refused: 403 {@code policy} with the deciding layer and the missing kinds.
     */
    public ByEffect decide(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r, String method, JsonObject params,
                           java.util.List<String> commands, boolean mayAsk) throws RpcException {
        // E2.6: content kinds a row of the rights table grants these rights are not refused (none by default).
        return ua.zentix.almighty.policy.ContentLimits.lifting(gate.contentLifted(r), () -> decideLifted(caller, r, method, params, commands, mayAsk));
    }

    private ByEffect decideLifted(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r, String method, JsonObject params,
                           java.util.List<String> commands, boolean mayAsk) throws RpcException {
        ua.zentix.almighty.policy.Role role = r.effective();
        java.util.UUID requester = r.ticket() == null ? null : r.ticket().player();
        // F10: the one call an owner or admin allowed ([Allow] on an ask) is decided with the decider's role and level,
        // but it is the asker's request: their effects, their own source (as commandAs).
        Confirmations.Pending approved = Confirmations.running();
        int deciderOp = -1;
        if (approved != null && approved.kind == Confirmations.Kind.ADMIN && approved.decider != null
                && r.ticket() != null && approved.decider.equals(r.ticket().player())) {
            // Never as the decider's own entity: an approved call with no asker runs nowhere (as commandAs).
            if (approved.requester == null) throw RpcException.conflict("Not run: an approved call without the player who asked");
            requester = approved.requester;
            var admin = server.getPlayerList().getPlayer(approved.decider);
            deciderOp = admin == null ? 0 : Mc.opLevel(server, admin.getGameProfile());
        }
        net.minecraft.server.level.ServerPlayer player = requester == null ? null : server.getPlayerList().getPlayer(requester);
        if (requester != null && player == null) {
            throw RpcException.conflict((deciderOp >= 0 ? approved.requesterName : r.ticket().name()) + " is offline: a request runs as its player, who must be online");
        }
        ua.zentix.almighty.act.CommandRunner.As probe = new ua.zentix.almighty.act.CommandRunner.As(0, player);
        net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server,
                new ua.zentix.almighty.bridge.Args(params, caller), probe);
        // Plan 4.8: below owner no command fakes the server's prefix or the GM as a speaker (tellraw, title, signs,
        // books, data, say under the marker's name): a forged "[Almighty] … [Allow]" would run as the admin who clicks
        // it. Read on each command's parse, before anyone is asked.
        if (role != ua.zentix.almighty.policy.Role.OWNER) {
            for (String c : commands) {
                String forged = ua.zentix.almighty.policy.Forgery.refusal(server.getCommands().getDispatcher(), source, c);
                if (forged != null) throw new RpcException(403, "policy", forged);
            }
        }
        var list = effects.read(source, commands, requester);
        // E2.10: one call's fill/clone volume from the parse, every fork counted (the owner's too: the bound is the tick's).
        ua.zentix.almighty.act.CommandVolume.check(ua.zentix.almighty.act.CommandVolume.of(list));
        int op = deciderOp >= 0 ? deciderOp : player == null ? 0 : Mc.opLevel(server, player.getGameProfile());
        var profile = profile();
        var allowance = allowance(profile, role, op, r.ceiling(), effects.levelNeeded(source, commands), requester, r.agent());
        allowance = kindZones(profile, allowance, new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester,
                requester == null || ua.zentix.almighty.policy.Identity.verified(requester), r.agent(), r.ceiling(), op), list, source);
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance);
        decidedAt = server.getTickCount();
        switch (d.outcome()) {
            case REFUSE -> {
                // [safety] ask_admin (E1.6): a listed kind beyond the requester's rights or level waits for an admin, who
                // decides with their own rights for that one call.
                if (mayAsk && deciderOp < 0 && r.ticket() != null && Confirmations.running() == null
                        && (d.layer().equals(ua.zentix.almighty.policy.effect.Decide.ALLOWANCE) || d.layer().equals(ua.zentix.almighty.policy.effect.Decide.LEVEL))
                        && ua.zentix.almighty.policy.effect.Effects.listed(gate.askAdmin(), list) != null) {
                    gate.askAdmins(caller, method, params, r, ua.zentix.almighty.policy.Node.APPROVE);
                }
                RpcException e = new RpcException(403, "policy", "Not allowed: " + d.reason());
                e.detail("layer", d.layer());
                if (!d.missing().isEmpty()) {
                    com.google.gson.JsonArray m = new com.google.gson.JsonArray();
                    d.missing().forEach(m::add);
                    e.detail("kinds", m);
                    // F10's fields: the right in plain words and who could give it (the lowest role holding it here).
                    java.util.List<String> words = new java.util.ArrayList<>();
                    ua.zentix.almighty.policy.Role needed = ua.zentix.almighty.policy.Role.GUEST;
                    for (String k : d.missing()) {
                        words.add(ua.zentix.almighty.policy.effect.Effect.words(k));
                        needed = ua.zentix.almighty.policy.Role.values()[Math.max(needed.ordinal(), lowestHolding(profile, k).ordinal())];
                    }
                    gate.notYours(e, r, String.join(", ", words), needed);
                    // F10: the owner's one line for these kinds; [Members, tonight/always] give them to the asker's role
                    // only where a role up to a builder holds every one of them here, and never the kinds no click gives.
                    if (mayAsk && deciderOp < 0 && d.layer().equals(ua.zentix.almighty.policy.effect.Decide.ALLOWANCE)) {
                        boolean grantable = needed.compareTo(ua.zentix.almighty.policy.Role.BUILDER) <= 0;
                        for (String k : d.missing()) if (ua.zentix.almighty.policy.Roles.NEVER_GRANTED.contains(k)) grantable = false;
                        gate.ownerAsk(caller, method, params, r, needed, "effect:" + String.join(",", d.missing()),
                                String.join(", ", words), grantable ? java.util.List.copyOf(d.missing()) : null, e);
                    }
                }
                if (d.layer().equals(ua.zentix.almighty.policy.effect.Decide.LEVEL)) {
                    e.detail("needs_level", new com.google.gson.JsonPrimitive(allowance.levelNeeded()));
                    // Who could allow it: the lowest role whose level reaches it here.
                    gate.notYours(e, r, "commands at permission level " + allowance.levelNeeded(), lowestLevel(profile, allowance.levelNeeded()));
                }
                throw e;
            }
            case ASK_OWNER -> {
                // The owner asking is the permission: a request whose player is an owner runs, whatever the agent's
                // ceiling caps its role to (the allowance was decided with the capped role). So does an owner's [Allow]
                // from the inbox, whose run carries the deciding owner's ticket. Otherwise only an owner's yes to this very
                // call passes (a requester's or an admin's answer to another question does not).
                Confirmations.Pending running = Confirmations.running();
                boolean ownersOwn = r.ticket() != null && Nodes.role(r.ticket().player()) == ua.zentix.almighty.policy.Role.OWNER;
                boolean ownersYes = running != null && method.equals(running.method) && running.kind == Confirmations.Kind.REQUESTER
                        && running.confirmer != null && Nodes.role(running.confirmer) == ua.zentix.almighty.policy.Role.OWNER;
                if (!ownersOwn && !ownersYes) {
                    if (!mayAsk) throw RpcException.conflict("Not run: " + d.reason() + ", and a function asks only before its first line; send it as a call of its own");
                    askOwner(caller, r, method, params, d);
                }
            }
            case RUN -> {}
        }
        confirmFirst(caller, r, method, params, list, mayAsk);
        ua.zentix.almighty.policy.ContentLimits.Amounts takes = ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
        long explosions = 0, live = 0;
        double size = 0;
        if (role != ua.zentix.almighty.policy.Role.OWNER) {
            // The effects were read with a probe source at level 0, where a level-2 command (give, fill, setblock, clone,
            // summon) cannot run, so its amounts read as nothing (ContentLimits.command charges only what the source can
            // run). What it takes is what it takes as it will run: read the amounts again at the decided level (E0.6).
            var dispatcher = server.getCommands().getDispatcher();
            net.minecraft.commands.CommandSourceStack runs = d.level() == probe.level() ? source
                    : ua.zentix.almighty.act.CommandRunner.sourceFor(server, new ua.zentix.almighty.bridge.Args(params, caller),
                    new ua.zentix.almighty.act.CommandRunner.As(d.level(), player));
            for (var e : list) {
                takes = takes.plus(runs == source ? e.amounts() : ua.zentix.almighty.policy.ContentLimits.command(dispatcher, server, runs, e.command(), effects.table()));
                explosions += e.explosions();
                size += e.size();
                live += e.liveSummons();
            }
            if (live > 0) liveCaps(requester, caller.name(), list, source);
        }
        return new ByEffect(new ua.zentix.almighty.act.CommandRunner.As(d.level(), player), takes, list, d, explosions, size);
    }

    /**
     * G66: a build below the owner decided by kind as a command's block writes are (one mechanism, the allowance by
     * kind and its zones): {@code blocks} over the plan's box in the world's profile, the owner's kind grants, agent
     * rows and a permission plugin's {@code almighty.kind.blocks}; a plan placing an explosive block (G65,
     * {@code #almighty:explosive}) also {@code world.explosive}, charged to the owner's {@code explosives} limit by the
     * caller. Refused: 403 {@code policy} with the layer, the missing kinds and who could allow it. Server thread.
     */
    public void decideBuild(Gate.Rights r, JsonObject params, net.minecraft.server.level.ServerLevel level, int[] lo, int[] hi, long explosives) throws RpcException {
        ua.zentix.almighty.policy.Role role = r.effective();
        if (role == ua.zentix.almighty.policy.Role.OWNER) return;
        java.util.UUID requester = r.ticket() == null ? null : r.ticket().player();
        net.minecraft.server.level.ServerPlayer player = requester == null ? null : server.getPlayerList().getPlayer(requester);
        int op = player == null ? 0 : Mc.opLevel(server, player.getGameProfile());
        String dim = ua.zentix.almighty.world.Dims.id(level);
        var effect = new ua.zentix.almighty.policy.effect.Effect("build", true, java.util.List.of("build"), "build", "blocks",
                explosives > 0 ? java.util.Set.of("world.explosive") : java.util.Set.of(), ua.zentix.almighty.policy.effect.EffectTable.Target.NONE,
                java.util.Map.of(), false, dim, java.util.List.of(lo.clone(), hi.clone()), ua.zentix.almighty.policy.ContentLimits.Amounts.NONE,
                explosives, 1, null, 0, 0, "journal");
        var list = java.util.List.of(effect);
        var profile = profile();
        var allowance = allowance(profile, role, op, r.ceiling(), 0, requester, r.agent());
        var source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, net.minecraft.world.phys.Vec3.atCenterOf(
                new net.minecraft.core.BlockPos(lo[0], lo[1], lo[2])), new ua.zentix.almighty.act.CommandRunner.As(0, player));
        allowance = kindZones(profile, allowance, new ua.zentix.almighty.policy.rights.RightsTable.Subject(role, requester,
                requester == null || ua.zentix.almighty.policy.Identity.verified(requester), r.agent(), r.ceiling(), op), list, source);
        // A build the gate let through for a zone that grants it (agent_may, a plugin's almighty:zone) is that grant:
        // only the zones' denies by kind (thrown above) still hold.
        if (params.has(Gate.ZONE_ONLY) || params.has(Gate.ZONE_GRANT)) return;
        var d = ua.zentix.almighty.policy.effect.Decide.decide(list, allowance);
        if (d.outcome() != ua.zentix.almighty.policy.effect.Decide.Outcome.REFUSE) return;
        throw kindRefusal(d, profile, r, "Not built");
    }

    /**
     * G91: kinds something defines (a GM datapack's classified kinds), decided with these rights as a command call's are:
     * content kinds unless a row lifts them, effect kinds by the allowance in the world's profile (the owner's grants,
     * agent rows, a permission plugin). The owner passes. Server thread.
     */
    public void decideKinds(Gate.Rights r, java.util.Set<String> kinds, String verb) throws RpcException {
        ua.zentix.almighty.policy.Role role = r.effective();
        if (role == ua.zentix.almighty.policy.Role.OWNER || kinds.isEmpty()) return;
        var lifted = gate.contentLifted(r);
        for (String k : kinds) {
            if (ua.zentix.almighty.policy.rights.RightsTable.CONTENT.contains(k) && !lifted.test(k)) {
                throw ua.zentix.almighty.policy.ContentLimits.refusal(k, verb + ": it holds " + k + ", which no right of " + role.id() + " here lifts");
            }
        }
        // G121: what undo cannot restore (or explodes without bound) is the owner's first, as a command's would be.
        if (kinds.contains(ua.zentix.almighty.policy.effect.Effect.UNRESTORABLE)) {
            String named = kinds.stream().filter(k -> k.startsWith("others.") || k.startsWith("world.")).findFirst().orElse("world.rules");
            String why = gate.unrestorableRefusal(r.agent(), r.ticket() == null ? null : r.ticket().player(), named);
            if (why != null) throw new RpcException(403, "policy", verb + ": a function in it does what " + why);
        }
        java.util.List<String> effectKinds = new ArrayList<>();
        for (String k : kinds) if (ua.zentix.almighty.policy.Profiles.KINDS.contains(k)) effectKinds.add(k);
        if (effectKinds.isEmpty()) return;
        java.util.UUID requester = r.ticket() == null ? null : r.ticket().player();
        net.minecraft.server.level.ServerPlayer player = requester == null ? null : server.getPlayerList().getPlayer(requester);
        int op = player == null ? 0 : Mc.opLevel(server, player.getGameProfile());
        var effect = new ua.zentix.almighty.policy.effect.Effect(verb, true, java.util.List.of("datapack"), "datapack", effectKinds.getFirst(),
                java.util.Set.copyOf(effectKinds.subList(1, effectKinds.size())), ua.zentix.almighty.policy.effect.EffectTable.Target.NONE,
                java.util.Map.of(), false, "minecraft:overworld", java.util.List.of(), ua.zentix.almighty.policy.ContentLimits.Amounts.NONE,
                0, 1, null, 0, 0, "journal");
        var profile = profile();
        var d = ua.zentix.almighty.policy.effect.Decide.decide(java.util.List.of(effect), allowance(profile, role, op, r.ceiling(), 0, requester, r.agent()));
        if (d.outcome() == ua.zentix.almighty.policy.effect.Decide.Outcome.REFUSE) throw kindRefusal(d, profile, r, verb);
    }

    /** A refusal by kind: the layer, the missing kinds in plain words and who could allow them (G18). */
    private RpcException kindRefusal(ua.zentix.almighty.policy.effect.Decide.Decision d, ua.zentix.almighty.policy.Profiles.Profile profile,
                                     Gate.Rights r, String verb) {
        RpcException e = new RpcException(403, "policy", verb + ": " + d.reason());
        e.detail("layer", d.layer());
        if (!d.missing().isEmpty()) {
            com.google.gson.JsonArray m = new com.google.gson.JsonArray();
            java.util.List<String> words = new java.util.ArrayList<>();
            ua.zentix.almighty.policy.Role needed = ua.zentix.almighty.policy.Role.GUEST;
            for (String k : d.missing()) {
                m.add(k);
                words.add(ua.zentix.almighty.policy.effect.Effect.words(k));
                needed = ua.zentix.almighty.policy.Role.values()[Math.max(needed.ordinal(), lowestHolding(profile, k).ordinal())];
            }
            e.detail("kinds", m);
            gate.notYours(e, r, String.join(", ", words), needed);
        }
        return e;
    }

    /** A live mob with AI the GM summoned: its summon tags, level and chunk. */
    private record GmMob(java.util.Set<String> tags, net.minecraft.server.level.ServerLevel level, int cx, int cz) {}

    private int gmMobsTick = Integer.MIN_VALUE;
    private java.util.List<GmMob> gmMobs = java.util.List.of();

    /**
     * Loaded mobs with AI that carry a GM summon tag, scanned at most once per tick and again after a call that passed
     * the caps (it summons): refused calls in a tick share one scan. Server thread.
     */
    private java.util.List<GmMob> gmMobs() {
        int tick = server.getTickCount();
        if (tick == gmMobsTick) return gmMobs;
        java.util.List<GmMob> out = new ArrayList<>();
        for (net.minecraft.server.level.ServerLevel level : server.getAllLevels()) {
            for (net.minecraft.world.entity.Entity e : level.getAllEntities()) {
                if (!(e instanceof net.minecraft.world.entity.Mob m) || !m.isAlive() || m.isNoAi()) continue;
                java.util.Set<String> tags = null;
                for (String t : Mc.tags(e)) {
                    if (!t.startsWith("almighty.c")) continue;
                    if (tags == null) tags = new java.util.HashSet<>();
                    tags.add(t);
                }
                if (tags != null) out.add(new GmMob(tags, level, net.minecraft.core.SectionPos.blockToSectionCoord(e.getX()),
                        net.minecraft.core.SectionPos.blockToSectionCoord(e.getZ())));
            }
        }
        gmMobsTick = tick;
        gmMobs = out;
        return out;
    }

    /**
     * F9 (design 3.5): the caps on live mobs the GM summoned, counted from the summon tags (loaded mobs with AI):
     * {@code live_mobs} for one requester's requests (the agent's own, unasked, count as its), and
     * {@code live_mobs_area} for anyone's within the 4×4 chunks around where each command summons (its own place and
     * dimension, not the caller's). Over: 429 {@code limit} with the alternative ({@code try}: fewer, or NoAI ones,
     * which do not count). The caps are the rights table's {@code live} rows for this subject (E2.5: the profile's
     * {@code [limits]}, the most specific {@code who}). Server thread; only for calls that summon mobs below the owner.
     */
    void liveCaps(java.util.UUID requester, String agent,
                  java.util.List<ua.zentix.almighty.policy.effect.Effect> effects, net.minecraft.commands.CommandSourceStack source) throws RpcException {
        long adding = 0;
        for (var e : effects) adding += e.liveSummons();
        if (adding <= 0) return;
        Integer perPlayer = null, perArea = null;
        for (var h : gate.amounts(agent, requester).values()) {
            if (!h.type().equals("live")) continue;
            int n = (int) Math.min(Integer.MAX_VALUE, h.n());
            if (h.counter().equals("live_mobs")) perPlayer = n;
            else if (h.counter().equals("live_mobs_area")) perArea = n;
        }
        if (perPlayer == null && perArea == null) return;
        java.util.List<GmMob> mobs = gmMobs();
        if (perPlayer != null) {
            java.util.Set<String> mine = journal.summonTags(requester, agent);
            long ofMine = 0;
            for (GmMob m : mobs) if (!java.util.Collections.disjoint(m.tags(), mine)) ofMine++;
            if (ofMine + adding > perPlayer) throw liveRefusal(perPlayer, ofMine, adding, "for one player's requests");
        }
        if (perArea != null) {
            for (var e : effects) {
                if (e.liveSummons() <= 0) continue;
                net.minecraft.server.level.ServerLevel level = source.getLevel();
                for (net.minecraft.server.level.ServerLevel l : server.getAllLevels()) if (ua.zentix.almighty.world.Dims.id(l).equals(e.dim())) level = l;
                double x = source.getPosition().x, z = source.getPosition().z;
                if (!e.places().isEmpty()) {
                    x = e.places().get(0)[0];
                    z = e.places().get(0)[2];
                }
                int cx = net.minecraft.core.SectionPos.blockToSectionCoord(x), cz = net.minecraft.core.SectionPos.blockToSectionCoord(z);
                long inArea = 0;
                // Any GM summon counts here (also changes that left the journal's index).
                for (GmMob m : mobs) if (m.level() == level && Math.abs(m.cx() - cx) < 2 && Math.abs(m.cz() - cz) < 2) inArea++;
                if (inArea + e.liveSummons() > perArea) throw liveRefusal(perArea, inArea, e.liveSummons(), "in this area (4×4 chunks)");
            }
        }
        // This call will summon: the next one scans again (a summoning call is itself bounded by the summons limit).
        gmMobsTick = Integer.MIN_VALUE;
    }

    private static RpcException liveRefusal(int cap, long live, long adding, String where) {
        long room = Math.max(0, cap - live);
        RpcException e = new RpcException(429, "limit", cap + " live mobs the game master summoned " + where + " is this server's limit ("
                + live + " alive; this call adds " + adding + ")");
        e.detail("limit", new com.google.gson.JsonPrimitive(cap));
        e.detail("used", new com.google.gson.JsonPrimitive(live));
        e.detail("needs", new com.google.gson.JsonPrimitive(adding));
        e.detail("try", new com.google.gson.JsonPrimitive((room > 0 ? "summon at most " + room + " more here, " : "")
                + "or summon them with {NoAI:1b} (they stand still and do not count), or remove some first"));
        return e;
    }

    /** Whether the world's profile gives {@code kind} to the player's role (any thread: the last profile read). */
    private boolean profileHolds(java.util.UUID id, String kind) {
        ua.zentix.almighty.policy.Role role = Nodes.role(id);
        if (role == ua.zentix.almighty.policy.Role.OWNER) return true;
        var held = profiles.active().kinds(role.id());
        return held.contains(kind) || held.contains("*");
    }

    /** The lowest role whose {@code max_level} in {@code profile} reaches {@code level}; the owner when none does. */
    private static ua.zentix.almighty.policy.Role lowestLevel(ua.zentix.almighty.policy.Profiles.Profile profile, int level) {
        for (ua.zentix.almighty.policy.Role r : ua.zentix.almighty.policy.Role.values()) {
            if (r == ua.zentix.almighty.policy.Role.OWNER) break;
            var k = profile.roles().get(r.id());
            if (k != null && k.maxLevel() >= level) return r;
        }
        return ua.zentix.almighty.policy.Role.OWNER;
    }

    /** The lowest role that holds {@code kind} in {@code profile}; the owner when none does. */
    private static ua.zentix.almighty.policy.Role lowestHolding(ua.zentix.almighty.policy.Profiles.Profile profile, String kind) {
        for (ua.zentix.almighty.policy.Role r : ua.zentix.almighty.policy.Role.values()) {
            if (r != ua.zentix.almighty.policy.Role.OWNER && profile.kinds(r.id()).contains(kind)) return r;
        }
        return ua.zentix.almighty.policy.Role.OWNER;
    }

    /** Put a question to whoever decides it; one waiting for a player's answer chimes so it is not lost in busy chat (P25). */
    private void prompt(Confirmations.Pending p) {
        decisions.prompt(p);
        if (p.kind == Confirmations.Kind.REQUESTER) server.execute(() -> {
            var who = server.getPlayerList().getPlayer(p.confirmer);
            if (who != null) ua.zentix.almighty.feed.Status.chime(who, true);
        });
    }

    /**
     * The owner's {@code [safety] confirm_first} (ADR-4, E1.5): a request whose effects include a listed kind (or, as
     * written before kinds, a listed command name) waits for its requester's yes to the exact call; owners and unasked
     * calls are not asked, and the confirmed call itself runs. Server thread, in the task that then runs it.
     */
    private void confirmFirst(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r, String method, JsonObject params,
                              java.util.List<ua.zentix.almighty.policy.effect.Effect> list, boolean mayAsk) throws RpcException {
        java.util.Set<String> first = gate.confirmFirst();
        if (first.isEmpty() || r.ticket() == null || Nodes.role(r.ticket().player()) == ua.zentix.almighty.policy.Role.OWNER) return;
        String listed = ua.zentix.almighty.policy.effect.Effects.listed(first, list);
        if (listed == null) return;
        // The confirmed call itself: the requester's own yes, or an owner's or admin's [Allow] on an ask (that run carries
        // the decider's ticket; the decider read the facts and the exact call, as the requester would have).
        Confirmations.Pending running = Confirmations.running();
        if (running != null && method.equals(running.method)
                && (running.kind == Confirmations.Kind.ADMIN || r.ticket().player().equals(running.requester))) return;
        if (!mayAsk) throw RpcException.conflict("Not run: \"" + listed + "\" waits for the player's yes (confirm_first) and a function asks only for its first line; send it as a call of its own");
        Confirmations.Pending p = decisions.confirmations().ask(Confirmations.Kind.REQUESTER, caller, method, params, r.ticket().player(),
                ua.zentix.almighty.policy.Node.COMMAND, r.ticket().player(), r.ticket().name());
        // What undo covers, from the effects read: the requester's [Undo] reverts block writes, so the question says so
        // only for those (no destroy mode, whose drops stay; no execute store, which writes what the journal does not keep).
        // A function is decided line by line, so its first line's effects say nothing of the rest: no claim for it.
        if (method.equals("command") && !list.isEmpty() && list.stream().allMatch(e -> "blocks".equals(e.kind()) && e.also().isEmpty() && !e.path().contains("destroy")
                && !e.command().toLowerCase(java.util.Locale.ROOT).matches(".*\\bstore\\b.*"))) p.undo = Confirmations.Undo.REVERTIBLE;
        prompt(p);
        throw Confirmations.waiting(p, r.ticket().name());
    }

    /**
     * Principle 5 (E3.9, ADR-2): what undo cannot restore on others or the world is the owner's to decide. One question
     * to the first owner online, whose yes runs this very call; with no owner online, a refusal that names them and says
     * they are not online now, the ask kept in their inbox and the player told ({@link Gate#ownerDecidesOffline}).
     */
    private void askOwner(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r, String method, JsonObject params,
                          ua.zentix.almighty.policy.effect.Decide.Decision d) throws RpcException {
        java.util.UUID owner = null;
        String ownerName = null;
        for (java.util.UUID id : policies.current().owners()) {
            var p = server.getPlayerList().getPlayer(id);
            if (p != null) {
                owner = id;
                ownerName = Mc.name(p.getGameProfile());
                break;
            }
        }
        if (owner == null) {
            RpcException e = new RpcException(403, "policy", "Not run yet: " + d.reason());
            e.detail("layer", d.layer());
            gate.ownerDecidesOffline(caller, method, params, r, d.reason(), e);
            throw e;
        }
        Confirmations.Pending p = decisions.confirmations().ask(Confirmations.Kind.REQUESTER, caller, method, params, owner,
                ua.zentix.almighty.policy.Node.COMMAND, r.ticket() == null ? null : r.ticket().player(),
                r.ticket() == null ? "agent " + r.agent() : r.ticket().name());
        prompt(p);
        throw Confirmations.waiting(p, ownerName);
    }

    /**
     * The deny list's commands (a command call's lines, a function's, a bot's typed commands) read on vanilla's parse
     * on the server thread, before anyone is asked: 403 {@code denied}. One to four Brigadier parses per line (raw,
     * trimmed, each with and without its slash), bounded by the call's line caps ({@code DenyList.check}). If the server
     * does not answer in time the call is refused (fail closed): nothing ran.
     */
    private void denyCommands(String method, JsonObject params) throws RpcException {
        CompletableFuture<Object> checked = onMain(() -> {
            DenyList.commands(server.getCommands().getDispatcher(), server.createCommandSourceStack(), method, params);
            return null;
        });
        try {
            checked.get(10, java.util.concurrent.TimeUnit.SECONDS);
        } catch (java.util.concurrent.ExecutionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
        } catch (java.util.concurrent.TimeoutException e) {
            checked.cancel(false);
            throw new RpcException(503, "busy", "The server did not read the commands in time; nothing ran. Try again.");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new RpcException(503, "busy", "Interrupted before the commands were read; nothing ran.");
        }
    }

    /**
     * Content limits for commands (feedback F2), server thread, before anything runs: below owner, every command (or
     * function line, macros filled in) is parsed with the source it will run with and refused if it names a
     * never-built block, block data, a never-given or component item, a never-summoned entity or such NBT
     * ({@link ua.zentix.almighty.policy.ContentLimits#command}); returns what the call takes from the hourly quotas,
     * charged with {@link Gate#charge} just before it runs. Owners and in-process calls: nothing.
     */
    public ua.zentix.almighty.policy.ContentLimits.Amounts commandContent(ua.zentix.almighty.bridge.Caller caller, Gate.Rights r,
            String method, JsonObject params, ua.zentix.almighty.act.CommandRunner.As as) throws RpcException {
        if (caller.agent() == null || r == null || r.effective() == ua.zentix.almighty.policy.Role.OWNER) {
            return ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
        }
        net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server,
                new ua.zentix.almighty.bridge.Args(params, caller), as);
        var dispatcher = server.getCommands().getDispatcher();
        return ua.zentix.almighty.policy.ContentLimits.lifting(gate.contentLifted(r), () -> {
            ua.zentix.almighty.policy.ContentLimits.Amounts total = ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
            for (String c : Confirmations.commands(method, params)) {
                String t = c.strip();
                if (t.isEmpty() || t.startsWith("#")) continue;
                total = total.plus(ua.zentix.almighty.policy.ContentLimits.command(dispatcher, server, source, t, effects.table()));
            }
            return total;
        });
    }

    /**
     * Zones for commands (plan 4.7), server thread, before anything runs: below owner, each command (or function
     * line) is checked where it runs and, while any zone denies build or command, at every coordinate it names
     * ({@link ua.zentix.almighty.policy.CommandZones}).
     */
    /** Kinds that change what is at a place (summon, kill or rewrite entities, explode, take, harm): claims guard them (G95). */
    static final java.util.Set<String> CLAIM_KINDS = java.util.Set.of("spawn", "world.explosive", "others.take", "others.harm", "others.prank");

    public void commandZone(ua.zentix.almighty.bridge.Args a, ua.zentix.almighty.act.CommandRunner.As as, boolean function) throws RpcException {
        if (a.caller().agent() == null || gate.rights(a.caller(), a.raw()).effective() == ua.zentix.almighty.policy.Role.OWNER) return;
        net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, a, as);
        // Claims too (rights audit M6): a command's block edits below owner go only where the requester may build
        // (unasked: unclaimed only), as a build's do.
        // A row lifting others.claims for these rights (G30) leaves claims out of it.
        var subject = Gate.subject(gate.rights(a.caller(), a.raw()));
        boolean claimed = claims.active() && !claimsLifted(subject);
        java.util.UUID requester = a.caller().requester();
        ua.zentix.almighty.policy.CommandZones.Check check = (node, dim, lo, hi) -> {
            gate.zone(a.caller(), a.raw(), node, dim, lo, hi);
            if (claimed && node == ua.zentix.almighty.policy.Node.BUILD) {
                // The dimension the write lands in (execute in), not the caller's.
                String refusal = claimRefusal(subject, requester, ua.zentix.almighty.world.Dims.level(server, dim), lo[0], lo[2], hi[0], hi[2]);
                if (refusal != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not run: " + refusal);
            }
        };
        if (!policies.current().guardsPlaces() && !claimed) {
            // Nothing guards places: only the source position matters (a zone may still deny other nodes there).
            net.minecraft.world.phys.Vec3 v = source.getPosition();
            int[] p = {(int) Math.floor(v.x), (int) Math.floor(v.y), (int) Math.floor(v.z)};
            check.zone(ua.zentix.almighty.policy.Node.COMMAND, ua.zentix.almighty.world.Dims.id(source.getLevel()), p, p);
            return;
        }
        var dispatcher = server.getCommands().getDispatcher();
        // Each command of a request starts from where the requester is when it runs, but all are checked from where
        // they are now: after a command that moves them, relative places are refused (send them in a later call).
        boolean moved = false;
        for (String line : a.strings(function ? "lines" : "commands")) {
            String low = line.strip().replaceFirst("^/", "").toLowerCase(java.util.Locale.ROOT);
            if (!function && moved && (low.contains("~") || low.contains("^"))) {
                throw new RpcException(403, "policy", "Not run: a command with relative places after one that moves you, while zones or"
                        + " claims protect places; send it in a separate call");
            }
            if (!function && low.matches("(minecraft:)?(tp|teleport|spreadplayers|ride|spectate)\\b.*")) moved = true;
            String t = line.strip();
            if (function && (t.isEmpty() || t.startsWith("#"))) continue;
            if (function) {
                String why = ua.zentix.almighty.policy.CommandZones.unchecked(t);
                if (why != null) throw new RpcException(403, "policy", "Not run: " + why + ", and zones or claims protect places on this server");
            }
            ua.zentix.almighty.policy.CommandZones.check(dispatcher, source, t, check);
            // G95: what it acts on beyond blocks (entities it targets, where it summons) is checked against claims too,
            // for the kinds that change what is there (CLAIM_KINDS), as a GM bot's act on the same entity is; going
            // somewhere is not (claim mods let people in).
            if (claimed) {
                for (var e : effects.read(source, java.util.List.of(t), requester)) {
                    java.util.List<ua.zentix.almighty.policy.effect.Effect.At> at = new java.util.ArrayList<>();
                    if (java.util.Collections.disjoint(e.kinds(), CLAIM_KINDS)) {
                        // G122: a command that only reads still meets the claim where it names a container (data get
                        // block; an execute condition's place is not among its places): what someone keeps in a claimed
                        // chest is theirs to show.
                        net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.world.Dims.level(server, e.dim());
                        for (int[] p : e.places()) {
                            var chunk = level.getChunkSource().getChunkNow(p[0] >> 4, p[2] >> 4);
                            if (chunk != null && chunk.getBlockEntity(new net.minecraft.core.BlockPos(p[0], p[1], p[2])) instanceof net.minecraft.world.Container) {
                                at.add(new ua.zentix.almighty.policy.effect.Effect.At(e.dim(), p[0], p[1], p[2]));
                            }
                        }
                        if (at.isEmpty()) continue;
                    } else {
                        // Its own places (where it summons, sets off) in the dimension it runs in, its targets where they stand.
                        at.addAll(e.targetPlaces());
                        for (int[] p : e.places()) at.add(new ua.zentix.almighty.policy.effect.Effect.At(e.dim(), p[0], p[1], p[2]));
                    }
                    for (var p : at) {
                        String refusal = claimRefusal(subject, requester, ua.zentix.almighty.world.Dims.level(server, p.dim()), p.x(), p.z(), p.x(), p.z());
                        if (refusal != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not run: " + refusal);
                    }
                }
            }
        }
    }

    public Policies policies() {
        return policies;
    }

    public Gate gate() {
        return gate;
    }

    /** {@code /almighty undo since} reaches every change the journal keeps (G79: never only the newest part of them). */
    static final int UNDO_SINCE_MAX = ua.zentix.almighty.audit.Journal.MAX_CHANGES;

    /**
     * {@code /almighty undo since <time> [agent]} (hard rule 2 at incident scale, E0.10): every change by {@code agent}
     * (null: by any agent, not the owner's own {@code internal} ones) made at or after {@code since} (epoch ms), not yet
     * undone and not itself an undo, reverted newest first, each after the one before has finished (the same chained
     * revert as a request's [Undo]). A change that cannot be reverted is reported and the rest go on. Completes on the
     * server thread with one summary: {@code changes}, {@code reverted}, {@code conflicts}, {@code missing_mod},
     * {@code failed}, and {@code open}: changes still being written (a running job or call), left for a later undo.
     * {@code force}: the owner's force for blocks whose mod is gone (see {@link #revert}). Server thread.
     */
    public CompletableFuture<JsonObject> undoSince(long since, String agent, boolean force) {
        // G4: every open minute-change of rules, bots and GM datapacks closes now, any agent's (harmless: the next fire
        // opens a new one), so their writes so far are reverted, not skipped; what is still open after that (a running
        // job or call) is named.
        closeRuleChanges(true);
        // G82 review: an undo whose target was made in the window cancels out with it (the target is undone, so it is
        // skipped): reverting the undo alone would redo the target. An undo of older work, or of work outside the
        // agents concerned, is the GM's work like any other and is reverted.
        java.util.function.Predicate<JsonObject> whose = e -> agent != null ? e.get("agent").getAsString().equals(agent)
                // every agent: not the owner's own in-process changes, but the GM's datapacks' functions (E6.3)
                : !e.get("agent").getAsString().equals(ua.zentix.almighty.bridge.Caller.INTERNAL.name())
                        || e.get("method").getAsString().startsWith("pack ");
        // Only a target this undo since would itself revert cancels its undo (tenth audit): an agent's undo of another
        // agent's or the owner's recent work is that agent's work and is walked back.
        java.util.Set<Long> cancelling = new java.util.HashSet<>();
        for (JsonElement e : journal.list(UNDO_SINCE_MAX, x -> x.get("time").getAsLong() >= since && x.has("undone_by") && whose.test(x))) {
            cancelling.add(e.getAsJsonObject().get("undone_by").getAsLong());
        }
        java.util.function.Predicate<JsonObject> concerned = e -> e.get("time").getAsLong() >= since && !e.has("undone_by")
                && !cancelling.contains(e.get("id").getAsLong()) && whose.test(e);
        JsonArray found = journal.list(UNDO_SINCE_MAX, e -> concerned.test(e) && !e.has("open"));
        JsonArray stillOpen = new JsonArray();
        for (JsonElement e : journal.list(UNDO_SINCE_MAX, e -> concerned.test(e) && e.has("open"))) stillOpen.add(e.getAsJsonObject().get("id"));
        List<Long> ids = new ArrayList<>();
        for (JsonElement e : found) ids.add(e.getAsJsonObject().get("id").getAsLong());
        JsonObject summary = new JsonObject();
        if (!stillOpen.isEmpty()) summary.add("open", stillOpen);
        JsonArray reverted = new JsonArray(), failed = new JsonArray();
        JsonObject missing = new JsonObject();
        long[] conflicts = {0};
        JsonArray listed = new JsonArray();
        ids.forEach(listed::add);
        summary.add("changes", listed);
        JsonObject params = new JsonObject();
        if (force) params.addProperty("force", true);
        CompletableFuture<Void> chain = CompletableFuture.completedFuture(null);
        for (long id : ids) {
            chain = chain.thenCompose(v -> CompletableFuture.supplyAsync(() -> {
                try {
                    return revert(id, null, params, 0);
                } catch (RpcException e) {
                    throw new java.util.concurrent.CompletionException(e);
                }
            }).thenCompose(f -> f).handle((started, e) -> {
                CompletableFuture<Void> ended = new CompletableFuture<>();
                server.execute(() -> {
                    Throwable cause = e instanceof java.util.concurrent.CompletionException c && c.getCause() != null ? c.getCause() : e;
                    if (cause != null) {
                        JsonObject f = new JsonObject();
                        f.addProperty("change", id);
                        f.addProperty("error", String.valueOf(cause.getMessage()));
                        failed.add(f);
                        ended.complete(null);
                        return;
                    }
                    JsonObject r = started.getAsJsonObject();
                    if (r.has("missing_mod")) {
                        for (var m : r.getAsJsonObject("missing_mod").entrySet()) {
                            missing.addProperty(m.getKey(), (missing.has(m.getKey()) ? missing.get(m.getKey()).getAsInt() : 0) + m.getValue().getAsInt());
                        }
                    }
                    List<Job> pieces = new ArrayList<>();
                    for (JsonElement j : r.getAsJsonArray("jobs")) {
                        Job job = jobs.get(j.getAsLong());
                        if (job != null) pieces.add(job);
                    }
                    CompletableFuture.allOf(pieces.stream().map(Job::done).toArray(CompletableFuture[]::new)).thenRun(() -> server.execute(() -> {
                        boolean ok = true;
                        for (Job job : pieces) {
                            JsonObject d = job.describe();
                            if (d.has("conflicts")) conflicts[0] += d.get("conflicts").getAsLong();
                            if (job.state() != Job.State.DONE) ok = false;
                        }
                        if (ok) reverted.add(id);
                        else {
                            JsonObject f = new JsonObject();
                            f.addProperty("change", id);
                            f.addProperty("error", "a piece of its revert did not finish");
                            failed.add(f);
                        }
                        ended.complete(null);
                    }));
                });
                return ended;
            }).thenCompose(f -> f));
        }
        return chain.thenApply(v -> {
            summary.add("reverted", reverted);
            summary.addProperty("conflicts", conflicts[0]);
            if (!missing.isEmpty()) summary.add("missing_mod", missing);
            if (!failed.isEmpty()) summary.add("failed", failed);
            return summary;
        });
    }

    /**
     * Keys of a killed entity's data that a restore leaves out: it comes back standing and still (whole: its saved health is
     * its maximum), under a new UUID, without its riders (E3.4).
     */
    private static final java.util.List<String> DEATH_KEYS = java.util.List.of("Pos", "Motion", "DeathTime", "HurtTime",
            "HurtByTimestamp", "FallDistance", "fall_distance", "Fire", "Air", "UUID", "Passengers");

    /**
     * G12: the drops of a change's bot breaks, taken back as its revert pieces reach each mined position, just before the
     * block is written (server thread). All or nothing per position, every break there at once (a position mined,
     * built and mined again), decided once: an item or orb still lying untouched is discarded; one picked up comes out
     * of that bot (items by item and count from its inventory, orbs from its experience). False: the position stays
     * mined. Positions no break of the change recorded pass (ordinary writes).
     */
    private final class TakeBack {
        private final long id;
        private final Map<String, it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<List<Journal.MinedBreak>>> breaks = new java.util.HashMap<>();
        private final Map<String, it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap> decided = new java.util.HashMap<>();

        /** What each mined position held before the change first wrote it. */
        private final Map<String, it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<net.minecraft.world.level.block.state.BlockState>> first = new java.util.HashMap<>();

        TakeBack(long id, Journal.Records rec) {
            this.id = id;
            for (int i = 0; i < rec.size(); i++) {
                if (rec.before()[i] == null) continue;
                first.computeIfAbsent(rec.dims().get(rec.dim()[i]), k -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>())
                        .putIfAbsent(rec.pos()[i], rec.before()[i]);
            }
            for (Journal.MinedBreak br : rec.breaks()) {
                breaks.computeIfAbsent(br.dim(), k -> new it.unimi.dsi.fastutil.longs.Long2ObjectOpenHashMap<>())
                        .computeIfAbsent(br.pos(), k -> new ArrayList<>()).add(br);
            }
        }

        boolean allow(String dim, long at) {
            var here = breaks.get(dim);
            List<Journal.MinedBreak> list = here == null ? null : here.get(at);
            if (list == null) return true;
            var seen = decided.computeIfAbsent(dim, k -> new it.unimi.dsi.fastutil.longs.Long2BooleanOpenHashMap());
            if (seen.containsKey(at)) return seen.get(at);
            // Already as it was before the change (a block the bot placed and mined again): nothing to put back, and
            // taking the drop would cost the bot what it placed. Left as it is.
            net.minecraft.server.level.ServerLevel lv = ua.zentix.almighty.audit.PlayerSnapshot.level(server, dim);
            var was = first.get(dim);
            if (lv != null && was != null && was.get(at) != null && lv.getBlockState(net.minecraft.core.BlockPos.of(at)) == was.get(at)) {
                seen.put(at, false);
                return false;
            }
            boolean ok = takeAll(dim, list);
            seen.put(at, ok);
            return ok;
        }

        private boolean takeAll(String dim, List<Journal.MinedBreak> list) {
            net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, dim);
            if (level == null) return false;
            JsonObject meta = journal.describe(id);
            String method = meta == null || !meta.has("method") ? "" : meta.get("method").getAsString();
            ua.zentix.almighty.bot.Bot bot = method.startsWith("bot ") ? bots.find(method.substring(4)) : null;
            net.minecraft.server.level.ServerPlayer player = bot == null ? null : bot.player();
            List<net.minecraft.world.entity.Entity> lying = new ArrayList<>();
            Map<Integer, Integer> items = new java.util.HashMap<>(), byType = new java.util.HashMap<>();
            int xp = 0;
            for (Journal.MinedBreak br : list) {
                for (Journal.Drop d : br.items()) {
                    if (Journal.HELD.equals(d.uuid())) {
                        byType.merge(d.hash(), d.count(), Integer::sum);
                        continue;
                    }
                    net.minecraft.world.entity.Entity e = level.getEntity(d.uuid());
                    if (e instanceof net.minecraft.world.entity.item.ItemEntity item && !e.isRemoved()
                            && net.minecraft.world.item.ItemStack.hashItemAndComponents(item.getItem()) == d.hash() && item.getItem().getCount() == d.count()) {
                        lying.add(e);
                    } else {
                        items.merge(d.hash(), d.count(), Integer::sum);
                    }
                }
                for (Journal.Drop o : br.orbs()) {
                    net.minecraft.world.entity.Entity e = level.getEntity(o.uuid());
                    if (e instanceof net.minecraft.world.entity.ExperienceOrb orb && !e.isRemoved() && orb.getValue() == o.count()) lying.add(e);
                    else xp += o.count();
                }
            }
            if ((!items.isEmpty() || !byType.isEmpty() || xp > 0) && player == null) return false;
            if (!items.isEmpty() && !holds(player.getInventory(), items)) return false;
            if (!byType.isEmpty()) {
                Map<Integer, Integer> have = Journal.counts(player.getInventory());
                for (var n : byType.entrySet()) if (have.getOrDefault(n.getKey(), 0) < n.getValue()) return false;
            }
            if (xp > 0 && player.totalExperience < xp) return false;
            lying.forEach(net.minecraft.world.entity.Entity::discard);
            if (!items.isEmpty()) GmServer.take(player.getInventory(), items);
            if (!byType.isEmpty()) {
                var inv = player.getInventory();
                Map<Integer, Integer> left = new java.util.HashMap<>(byType);
                for (int i = 0; i < inv.getContainerSize(); i++) {
                    net.minecraft.world.item.ItemStack st = inv.getItem(i);
                    if (st.isEmpty()) continue;
                    int k = Journal.typeKey(st), want = left.getOrDefault(k, 0);
                    if (want <= 0) continue;
                    int n = Math.min(want, st.getCount());
                    st.shrink(n);
                    left.put(k, want - n);
                }
                inv.setChanged();
            }
            if (xp > 0) player.giveExperiencePoints(-xp);
            return true;
        }
    }

    /** Whether {@code inv} holds at least {@code need} (item-and-components hash → count). */
    private static boolean holds(net.minecraft.world.entity.player.Inventory inv, Map<Integer, Integer> need) {
        Map<Integer, Integer> have = new java.util.HashMap<>();
        for (int i = 0; i < inv.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack st = inv.getItem(i);
            if (!st.isEmpty()) have.merge(net.minecraft.world.item.ItemStack.hashItemAndComponents(st), st.getCount(), Integer::sum);
        }
        for (var n : need.entrySet()) if (have.getOrDefault(n.getKey(), 0) < n.getValue()) return false;
        return true;
    }

    /** Takes {@code need} out of {@code inv} (it holds it: {@link #holds}). */
    private static void take(net.minecraft.world.entity.player.Inventory inv, Map<Integer, Integer> need) {
        Map<Integer, Integer> left = new java.util.HashMap<>(need);
        for (int i = 0; i < inv.getContainerSize(); i++) {
            net.minecraft.world.item.ItemStack st = inv.getItem(i);
            if (st.isEmpty()) continue;
            int h = net.minecraft.world.item.ItemStack.hashItemAndComponents(st);
            int want = left.getOrDefault(h, 0);
            if (want <= 0) continue;
            int n = Math.min(want, st.getCount());
            st.shrink(n);
            left.put(h, want - n);
        }
        inv.setChanged();
    }

    /**
     * Bring back living entities a change killed (E3.4, REVIEW I11), newest death first: only while every item its death
     * dropped is still there (then those items, and its orbs still there, are taken back), else it stays dead
     * ({@code kept}: someone has the loot, and the entity back would duplicate it). Restored through vanilla's
     * {@code summon} with its saved data under a new UUID, without its riders (they are still alive; loading an entity has a
     * different API on every node, the command does not). Server thread.
     */
    private JsonObject revertKills(List<Journal.Killed> killed) {
        int restored = 0, kept = 0, unloaded = 0, alive = 0, failed = 0;
        for (int i = killed.size() - 1; i >= 0; i--) {
            Journal.Killed k = killed.get(i);
            net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, k.dim());
            int cx = net.minecraft.util.Mth.floor(k.x()) >> 4, cz = net.minecraft.util.Mth.floor(k.z()) >> 4;
            if (level == null || level.getChunkSource().getChunkNow(cx, cz) == null) {
                unloaded++;
                continue;
            }
            net.minecraft.world.entity.Entity now = level.getEntity(k.uuid());
            if (now != null && !now.isRemoved() && !(now instanceof net.minecraft.world.entity.LivingEntity l && l.isDeadOrDying())) {
                alive++;
                continue;
            }
            List<net.minecraft.world.entity.Entity> loot = new ArrayList<>();
            boolean all = true;
            for (int d = 0; d < k.drops().size(); d++) {
                net.minecraft.world.entity.Entity drop = level.getEntity(k.drops().get(d));
                // Still there and holding exactly what the death dropped: picked up in part, or merged with others since,
                // it differs, and bringing the entity back would double what was taken (or take what was added).
                if (drop == null || drop.isRemoved() || Journal.dropHeld(drop) != k.dropped().get(d)) all = false;
                else loot.add(drop);
            }
            if (!all) {
                kept++;
                continue;
            }
            for (java.util.UUID u : k.orbs()) {
                net.minecraft.world.entity.Entity o = level.getEntity(u);
                if (o != null && !o.isRemoved()) loot.add(o);
            }
            net.minecraft.nbt.CompoundTag tag = k.entity().copy();
            String type = Mc.string(tag, "id");
            if (type.isEmpty()) {
                failed++;
                continue;
            }
            for (String key : DEATH_KEYS) tag.remove(key);
            tag.remove("id");
            String summon = String.format(java.util.Locale.ROOT, "summon %s %.4f %.4f %.4f %s", type, k.x(), k.y(), k.z(), tag);
            JsonArray r = ua.zentix.almighty.act.CommandRunner.runInternal(server, level, new net.minecraft.world.phys.Vec3(k.x(), k.y(), k.z()),
                    List.of(summon));
            // The loot goes only once the entity stands again: a summon that fails leaves both as they are.
            if (r.size() > 0 && r.get(0) instanceof JsonObject o && o.get("ok").getAsBoolean()) {
                loot.forEach(net.minecraft.world.entity.Entity::discard);
                if (now != null && !now.isRemoved()) now.discard();
                restored++;
            } else {
                failed++;
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("restored", restored);
        if (kept > 0) out.addProperty("kept", kept);
        if (alive > 0) out.addProperty("alive", alive);
        if (unloaded > 0) out.addProperty("unloaded", unloaded);
        if (failed > 0) out.addProperty("failed", failed);
        return out;
    }

    /**
     * Put back the global settings a change set (E3.2), newest first: each through vanilla's own commands, only while the
     * setting still holds what the change left; the rest are conflicts. Server thread.
     */
    private JsonObject revertGlobals(List<Journal.Global> globals) {
        JsonArray restored = new JsonArray(), conflicts = new JsonArray();
        for (int i = globals.size() - 1; i >= 0; i--) {
            Journal.Global g = globals.get(i);
            var recorded = new ua.zentix.almighty.world.Globals.Recorded(g.kind(), g.after(), g.restore());
            if (ua.zentix.almighty.world.Globals.holds(server, g.kind(), g.after()) && ua.zentix.almighty.world.Globals.restore(server, recorded)) {
                restored.add(g.kind());
            } else {
                conflicts.add(g.kind());
            }
        }
        JsonObject out = new JsonObject();
        out.add("restored", restored);
        if (!conflicts.isEmpty()) out.add("conflicts", conflicts);
        return out;
    }

    /**
     * Put one edited block entity back (E3.3) by replacing it with its data before, only while it still holds exactly
     * what the change left there (its after-record): items taken out or put in since are neither duplicated nor lost,
     * as a block write's revert never empties a container filled since. 1 restored, 0 a conflict, -1 its chunk is not
     * loaded. Server thread.
     */
    private int restoreEdit(long id, Journal.Edited e) {
        net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, e.dim());
        net.minecraft.core.BlockPos pos = net.minecraft.core.BlockPos.of(e.pos());
        if (level == null || level.getChunkSource().getChunkNow(pos.getX() >> 4, pos.getZ() >> 4) == null) return -1;
        net.minecraft.world.level.block.entity.BlockEntity be = level.getBlockEntity(pos);
        if (be == null || e.after() == null || !be.saveWithFullMetadata(level.registryAccess()).equals(e.after())) return 0;
        JsonObject meta = journal.describe(id);
        String method = meta == null || !meta.has("method") ? "" : meta.get("method").getAsString();
        if (!method.startsWith("bot ") || !(be instanceof net.minecraft.world.Container)) return Mc.replaceBlockEntity(level, pos, e.before()) ? 1 : 0;
        // G73: a bot's change moved items between this container and the bot. The container goes back only when the
        // bot gives back what it took out (all or nothing, as a mined block's drops, G12), and what it put in goes back
        // to the bot; otherwise the container stays as it is (kept): putting the items back while the bot keeps them
        // would make them twice.
        ua.zentix.almighty.bot.Bot bot = bots.find(method.substring(4));
        net.minecraft.server.level.ServerPlayer player = bot == null ? null : bot.player();
        if (player == null) return 0;
        java.util.List<net.minecraft.world.item.ItemStack> now = stacks((net.minecraft.world.Container) be);
        if (!Mc.replaceBlockEntity(level, pos, e.before())) return 0;
        net.minecraft.world.level.block.entity.BlockEntity was = level.getBlockEntity(pos);
        java.util.List<net.minecraft.world.item.ItemStack> then = was instanceof net.minecraft.world.Container c ? stacks(c) : java.util.List.of();
        Map<Integer, Integer> taken = new java.util.HashMap<>(), put = new java.util.HashMap<>();
        for (var st : then) taken.merge(net.minecraft.world.item.ItemStack.hashItemAndComponents(st), st.getCount(), Integer::sum);
        for (var st : now) taken.merge(net.minecraft.world.item.ItemStack.hashItemAndComponents(st), -st.getCount(), Integer::sum);
        for (var n : taken.entrySet()) if (n.getValue() < 0) put.put(n.getKey(), -n.getValue());
        taken.values().removeIf(v -> v <= 0);
        if (!taken.isEmpty() && !holds(player.getInventory(), taken)) {
            Mc.replaceBlockEntity(level, pos, e.after());
            return 0;
        }
        if (!taken.isEmpty()) take(player.getInventory(), taken);
        for (var st : now) {
            int h = net.minecraft.world.item.ItemStack.hashItemAndComponents(st), want = put.getOrDefault(h, 0);
            if (want <= 0) continue;
            int n = Math.min(want, st.getCount());
            net.minecraft.world.item.ItemStack back = st.copyWithCount(n);
            if (!player.getInventory().add(back) && !back.isEmpty()) Mc.drop(player, back);
            put.put(h, want - n);
        }
        return 1;
    }

    /** Copies of a container's non-empty stacks. */
    private static java.util.List<net.minecraft.world.item.ItemStack> stacks(net.minecraft.world.Container c) {
        java.util.List<net.minecraft.world.item.ItemStack> out = new ArrayList<>();
        for (int i = 0; i < c.getContainerSize(); i++) if (!c.getItem(i).isEmpty()) out.add(c.getItem(i).copy());
        return out;
    }

    /** Changes whose revert is running: a second revert of one is refused until the first ends. */
    private final java.util.Set<Long> reverting = java.util.concurrent.ConcurrentHashMap.newKeySet();

    /**
     * Revert journal change {@code id} (conflict-aware): one job per dimension it touched. {@code caller} null is the
     * owner (console); otherwise another agent's or requester's change needs {@code undo.any}, and reverting a revert
     * (a redo) needs the owner. Called on the bridge thread (reads the change file), jobs submitted on the server thread.
     */
    public CompletableFuture<JsonElement> revert(long id, ua.zentix.almighty.bridge.Caller caller, JsonObject params, int waitSeconds)
            throws RpcException {
        return revert(id, caller, params, waitSeconds, null);
    }

    /**
     * Revert change {@code id}, or with {@code part} only that player's part of it (a victim's restore, F7: their
     * player delta, block writes in their chunks, entities summoned near them), never marking the change undone and
     * telling nobody else. A part is given by the caller after {@link ua.zentix.almighty.audit.Affected} found it, so
     * no rights are checked for it here. An agent's undo with a victim's ticket of a change made for someone else
     * falls back to that player's part when they lack {@code undo.any} (design §4.6, {@code undo.self_affected}).
     */
    public CompletableFuture<JsonElement> revert(long id, ua.zentix.almighty.bridge.Caller caller, JsonObject params, int waitSeconds,
            Journal.Part given) throws RpcException {
        Journal.Part victim = given;
        JsonObject meta = journal.describe(id);
        if (meta == null) throw RpcException.notFound("No change " + id + " (old changes are dropped beyond 4 million positions)");
        // Undone by an owner's /almighty undo, outside any call, the change id is 0 (lead's N8): no "by change 0".
        if (meta.has("undone_by")) {
            long by = meta.get("undone_by").getAsLong();
            throw RpcException.conflict("Change " + id + " was already undone" + (by > 0 ? " by change " + by : ""));
        }
        if (meta.has("open")) {
            throw RpcException.conflict(meta.get("method").getAsString().startsWith("rule ")
                    ? "Change " + id + " still collects its rule's writes (up to a minute after it opened); retry then"
                    : "Change " + id + " is still running (a job of it has not finished): cancel it first");
        }
        if (victim == null && caller != null && caller.agent() != null) {
            String agent = meta.get("agent").getAsString();
            String requester = meta.has("requester") ? meta.get("requester").getAsString() : null;
            String mine = caller.requester() == null ? null : caller.requester().toString();
            if (!agent.equals(caller.name()) || !java.util.Objects.equals(requester, mine)) {
                try {
                    gate.require(caller, params, ua.zentix.almighty.policy.Node.UNDO_ANY, "change " + id + " was made for someone else");
                } catch (RpcException refused) {
                    // The ticket's player was touched by it: their own part, as /gm restore would put back.
                    victim = caller.requester() == null ? null : victimPart(caller.requester(), id);
                    if (victim == null) throw refused;
                }
            }
            if (victim == null && meta.get("method").getAsString().equals("undo")) {
                // A redo replays what the undo took away, block-entity data and any block included: its content kinds
                // decide (E2.6), which no row grants by default, so below the owner it is refused as before.
                Gate.Rights rr = gate.rights(caller, params);
                if (rr.effective() != ua.zentix.almighty.policy.Role.OWNER) {
                    var lifted = gate.contentLifted(rr);
                    for (String kind : java.util.List.of(ua.zentix.almighty.policy.ContentLimits.BLOCKS_DATA, ua.zentix.almighty.policy.ContentLimits.NEVER_BUILT)) {
                        if (!lifted.test(kind)) {
                            throw ua.zentix.almighty.policy.ContentLimits.refusal(kind, "Reverting an undo (a redo) replays block data: needs the owner");
                        }
                    }
                }
            }
        }
        // Documents only the owner writes (policy, profile, norms, roles, grants, scripts) come back only for the owner
        // (E4.3 review): an undo of a console or owner change is no way around their origin rules.
        if (victim == null && caller != null && caller.agent() != null) {
            String ownerDoc;
            try {
                ownerDoc = documents.ownerOnly(id);
            } catch (java.io.IOException e) {
                throw RpcException.notFound("Change " + id + "'s documents cannot be read: " + e.getMessage());
            }
            if (ownerDoc != null && gate.rights(caller, params).effective() != ua.zentix.almighty.policy.Role.OWNER) {
                throw new RpcException(403, "policy", "Change " + id + " wrote " + ownerDoc + ": putting it back needs the owner");
            }
            // A rule of the owner's would come back with the owner's rights (E5.2 review): the owner's to restore.
            String ownerRule;
            try {
                ownerRule = ruleUndo.ownerOnly(id, c -> c.agent() == null || gate.role(c.agent(), c.player()) == ua.zentix.almighty.policy.Role.OWNER);
            } catch (java.io.IOException | RuntimeException e) {
                throw RpcException.notFound("Change " + id + "'s rules cannot be read: " + e.getMessage());
            }
            if (ownerRule != null && gate.rights(caller, params).effective() != ua.zentix.almighty.policy.Role.OWNER) {
                throw new RpcException(403, "policy", "Change " + id + " removed the owner's rule " + ownerRule + ": putting it back needs the owner");
            }
        }
        if (victim != null && journal.restored(id, victim.player())) {
            throw RpcException.conflict("Change " + id + ": that player's part was already put back");
        }
        final Journal.Part only = victim;
        // Claimed before the file is read (final audit: parallel undos of one large change each read it whole).
        if (!reverting.add(id)) throw RpcException.conflict("Change " + id + " is being undone already");
        // What its TNT and fire do from now on is no longer its own (F8); what they did is closed into its file first.
        if (only == null) {
            try {
                if (server.isSameThread()) {
                    strikeShots.close(id);
                    journal.reverting(id, true);
                }
                else {
                    // F8b: a strike's snapshot is compared first, in slices at tick end (a nuke's took 200 ms whole); the
                    // undo waits for it here, on the bridge thread.
                    onMain(() -> strikeShots.finish(id)).get(10, TimeUnit.SECONDS).get(45, TimeUnit.SECONDS);
                    // A late run after the timeout below must not mark the change reverting for good (F8 review).
                    java.util.concurrent.atomic.AtomicBoolean gaveUp = new java.util.concurrent.atomic.AtomicBoolean();
                    try {
                        onMain(() -> {
                            synchronized (gaveUp) {
                                if (!gaveUp.get()) {
                                    // F8b: what the strike broke since the snapshot is recorded before the file is read.
                                    strikeShots.close(id);
                                    journal.reverting(id, true);
                                }
                            }
                            return null;
                        }).get(10, TimeUnit.SECONDS);
                    } catch (Exception e) {
                        synchronized (gaveUp) {
                            gaveUp.set(true);
                        }
                        throw e;
                    }
                }
            } catch (Exception e) {
                reverting.remove(id);
                journal.reverting(id, false);
                throw RpcException.unavailable("Change " + id + " cannot be undone right now: the server thread did not answer");
            }
        }
        final Journal.Records rec;
        final List<Object[]> pieces;
        // Positions skipped for a block whose mod is gone: the change is then not wholly undone and stays revertible
        // (the owner may force it later, or revert again once the mod is back).
        int missingSkipped;
        int minedLeft;
        List<Journal.Edited> editsToRestore;
        try {
            Journal.Records r;
            try {
                var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
                r = journal.read(id, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag));
            } catch (java.io.IOException e) {
                throw RpcException.notFound("Change " + id + " cannot be read: " + e.getMessage());
            }
            // A change that wrote only documents (E4.3) or rules (E5.2) has those to put back and no block record.
            if (r.empty() && (only != null || !documents.has(id) && !ruleUndo.has(id) && !memoryUndo.has(id))) throw RpcException.conflict("Change " + id + " changed nothing that can be undone");
            rec = r;
            // Block entities it edited whose block it did not write too (E3.3): a write there holds the data before the
            // edit itself. Found here, off the server thread, by long keys (a change can hold millions of writes).
            editsToRestore = new ArrayList<>(rec.blockEntities());
            if (!editsToRestore.isEmpty() && rec.size() > 0) {
                Map<String, it.unimi.dsi.fastutil.longs.LongOpenHashSet> editAt = new java.util.HashMap<>();
                for (Journal.Edited e : editsToRestore) editAt.computeIfAbsent(e.dim(), k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(e.pos());
                it.unimi.dsi.fastutil.longs.LongOpenHashSet[] byDim = new it.unimi.dsi.fastutil.longs.LongOpenHashSet[rec.dims().size()];
                for (int d = 0; d < byDim.length; d++) byDim[d] = editAt.get(rec.dims().get(d));
                Map<String, it.unimi.dsi.fastutil.longs.LongOpenHashSet> writtenEdit = new java.util.HashMap<>();
                for (int i = 0; i < rec.size(); i++) {
                    var set = byDim[rec.dim()[i]];
                    if (set != null && set.contains(rec.pos()[i])) writtenEdit.computeIfAbsent(rec.dims().get(rec.dim()[i]), k -> new it.unimi.dsi.fastutil.longs.LongOpenHashSet()).add(rec.pos()[i]);
                }
                editsToRestore.removeIf(e -> writtenEdit.containsKey(e.dim()) && writtenEdit.get(e.dim()).contains(e.pos()));
            }

            // Pieces of consecutive writes, each within one dimension and 128×128 blocks: a change spread over the map is
            // reverted piece by piece, each leasing only its own chunks; the pieces run one after another from the
            // last writes back, so the whole change is undone in exact reverse write order (a block beside a piece edge,
            // such as redstone wire, may rewrite itself when its neighbour changes).
            List<List<Integer>> groups = new ArrayList<>();
            List<Integer> piece = null;
            int minX = 0, maxX = 0, minZ = 0, maxZ = 0, pieceDim = -1;
            if (only != null && !only.own().isEmpty()) built(rec, only);
            List<Integer> kept = new ArrayList<>();
            // Hole 8 (E0.10): a block whose mod is gone is skipped and named (missing_mod), the rest reverts. The owner's
            // force (console or an owner command, never an agent) also reverts positions whose new block is gone (what
            // stands there now is unknown to the world), never one whose old block is gone (it cannot be written).
            boolean force = caller == null && params != null && params.has("force") && params.get("force").getAsBoolean();
            int skipped = 0;
            // A bot's mined block (G12) is put back by its piece only when every drop of its break is taken back at that
            // moment (BuildJob.beforeWrite, takeBack); one whose break left no complete record of its drops stays mined
            // (E3.6): putting it back would make it twice.
            it.unimi.dsi.fastutil.longs.LongOpenHashSet[] minedAt = new it.unimi.dsi.fastutil.longs.LongOpenHashSet[rec.dims().size()];
            for (int d = 0; d < minedAt.length; d++) {
                var all = rec.mined().get(rec.dims().get(d));
                if (all != null && only == null) {
                    all = new it.unimi.dsi.fastutil.longs.LongOpenHashSet(all);
                    for (Journal.MinedBreak br : rec.breaks()) if (br.dim().equals(rec.dims().get(d))) all.remove(br.pos());
                }
                minedAt[d] = all;
            }
            int minedKept = 0;
            for (int i = 0; i < rec.size(); i++) {
                var mined = minedAt[rec.dim()[i]];
                if (mined != null && mined.contains(rec.pos()[i])) {
                    minedKept++;
                    continue;
                }
                if (rec.before()[i] == null || (rec.after()[i] == null && !force)) {
                    skipped++;
                    continue;
                }
                if (only == null || only.block(rec.dims().get(rec.dim()[i]), rec.pos()[i])) kept.add(i);
            }
            missingSkipped = skipped;
            minedLeft = minedKept;
            if (only == null && kept.isEmpty() && skipped > 0 && rec.players().isEmpty() && rec.entities().isEmpty() && rec.globals().isEmpty()
                    && rec.killed().isEmpty() && rec.moved().isEmpty()) {
                throw RpcException.conflict("Change " + id + " wrote only blocks whose mod is gone: " + rec.missing());
            }
            for (int i : kept) {
                long pp = rec.pos()[i];
                int x = net.minecraft.core.BlockPos.getX(pp), z = net.minecraft.core.BlockPos.getZ(pp);
                boolean fits = piece != null && rec.dim()[i] == pieceDim && Math.max(maxX, x) - Math.min(minX, x) < 128
                        && Math.max(maxZ, z) - Math.min(minZ, z) < 128;
                if (!fits) {
                    piece = new ArrayList<>();
                    groups.add(piece);
                    pieceDim = rec.dim()[i];
                    minX = maxX = x;
                    minZ = maxZ = z;
                }
                piece.add(i);
                minX = Math.min(minX, x);
                maxX = Math.max(maxX, x);
                minZ = Math.min(minZ, z);
                maxZ = Math.max(maxZ, z);
            }
            if (groups.size() > REVERT_PIECES) {
                // Writes alternating between far places (thousands of runs): bound the pieces by area instead, one per
                // dimension and 128×128-block region, newest last write first. Exact order then holds within a region.
                Map<String, List<Integer>> byRegion = new LinkedHashMap<>();
                for (int i : kept) {
                    long pp = rec.pos()[i];
                    String k = rec.dim()[i] + "/" + (net.minecraft.core.BlockPos.getX(pp) >> 7) + "/" + (net.minecraft.core.BlockPos.getZ(pp) >> 7);
                    byRegion.computeIfAbsent(k, x -> new ArrayList<>()).add(i);
                }
                groups = new ArrayList<>(byRegion.values());
                groups.sort(java.util.Comparator.comparingInt(g -> g.get(g.size() - 1)));
            }
            java.util.Collections.reverse(groups);
            // The pieces' arrays too, here (a bridge thread, or a background one for /almighty undo), not on the server
            // thread: a 2-million-position change is grouped without holding a tick (stability audit M2).
            pieces = new ArrayList<>();
            for (List<Integer> idx : groups) {
                int n = idx.size();
                long[] pos = new long[n];
                net.minecraft.world.level.block.state.BlockState[] before = new net.minecraft.world.level.block.state.BlockState[n], after =
                        new net.minecraft.world.level.block.state.BlockState[n];
                net.minecraft.nbt.CompoundTag[] tags = new net.minecraft.nbt.CompoundTag[n];
                for (int k = 0; k < n; k++) {
                    int i = idx.get(k);
                    pos[k] = rec.pos()[i];
                    before[k] = rec.before()[i];
                    after[k] = rec.after()[i];
                    tags[k] = rec.tag()[i];
                }
                pieces.add(new Object[] {rec.dims().get(rec.dim()[idx.get(0)]), pos, before, after, tags, n});
            }
        } catch (RpcException | RuntimeException | Error e) {
            reverting.remove(id);
            journal.reverting(id, false);
            throw e;
        }
        // Checked again now that this revert holds the id: another may have finished while the file was read.
        JsonObject again = journal.describe(id);
        if (again == null || again.has("undone_by")) {
            reverting.remove(id);
            journal.reverting(id, false);
            throw RpcException.conflict("Change " + id + " was already undone");
        }
        final int skippedFinal = missingSkipped;
        final int minedFinal = minedLeft;
        final List<Journal.Edited> edits = editsToRestore;
        final TakeBack takeBack = only == null && !rec.breaks().isEmpty() ? new TakeBack(id, rec) : null;
        CompletableFuture<JsonObject> result = onMain(() -> {
            List<Job> started = new ArrayList<>();
            try {
                for (Object[] part : pieces) {
                    String dim = (String) part[0];
                    var key = net.minecraft.resources.ResourceKey.create(net.minecraft.core.registries.Registries.DIMENSION,
                            net.minecraft.resources.ResourceLocation.parse(dim));
                    net.minecraft.server.level.ServerLevel level = server.getLevel(key);
                    if (level == null) throw RpcException.notFound("Change " + id + " touched dimension " + dim + ", which is not loaded");
                    ua.zentix.almighty.building.BuildJob job = ua.zentix.almighty.building.BuildJob.revert(level, areas, id, (long[]) part[1],
                            (net.minecraft.world.level.block.state.BlockState[]) part[2], (net.minecraft.world.level.block.state.BlockState[]) part[3],
                            (net.minecraft.nbt.CompoundTag[]) part[4], (int) part[5], rec.contents().get(dim), 2400);
                    if (takeBack != null) job.beforeWrite(at -> takeBack.allow(dim, at));
                    if (!started.isEmpty()) job.after(started.get(started.size() - 1));
                    started.add(jobs().submit(job));
                }
            } catch (RpcException | RuntimeException e) {
                // All or nothing: a piece that cannot start (no chunk budget) cancels the pieces already queued.
                for (Job j : started) jobs().cancel(j.id());
                throw e;
            }
            // Entities and players at once, once the block pieces are queued (newest record first).
            JsonObject others = only == null ? revertOthers(rec, id) : restoreFor(rec, id, only);
            // Living entities it killed (E3.4): back while every item their death dropped is still there.
            JsonObject kills = only == null && !rec.killed().isEmpty() ? revertKills(rec.killed()) : null;
            if (kills != null) others.add("killed", kills);
            // Entities its commands moved or rewrote (G53): back while each is still what the change left.
            if (only == null && !rec.moved().isEmpty()) others.add("moved", ua.zentix.almighty.audit.EntitySnapshots.restore(server, rec.moved(), id, journal));
            // Global settings it set (E3.2), newest first, each only while it still holds what the change left.
            if (only == null && !rec.globals().isEmpty()) others.add("globals", revertGlobals(rec.globals()));
            // Documents it wrote, newest first, each only while it still holds what the change left (E4.3).
            if (only == null) {
                try {
                    JsonObject files = documents.revert(id);
                    if (files != null) others.add("files", files);
                } catch (java.io.IOException | RuntimeException e) {
                    JsonObject files = new JsonObject();
                    files.addProperty("error", e.getMessage());
                    others.add("files", files);
                }
                // Rules it added or removed: the inverse of each, newest first (E5.2).
                try {
                    JsonObject ruled = ruleUndo.revert(id, rules);
                    if (ruled != null) others.add("rules", ruled);
                } catch (java.io.IOException | RuntimeException e) {
                    JsonObject ruled = new JsonObject();
                    ruled.addProperty("error", e.getMessage());
                    others.add("rules", ruled);
                }
                // Memory it wrote (agreements, observations, projects): the inverse of each, newest first (G7).
                try {
                    if (memoryUndo.has(id)) others.add("memory", memory.revert(memoryUndo.read(id)));
                } catch (java.io.IOException | RuntimeException e) {
                    JsonObject mem = new JsonObject();
                    mem.addProperty("error", e.getMessage());
                    others.add("memory", mem);
                }
            }
            // Block entities it edited without writing their block (E3.3): each back while it holds what the change left;
            // one in an unloaded chunk leaves the change revertible (undo it again once that chunk is loaded).
            int editsPut = 0, editsConflict = 0, editsUnloaded = 0;
            if (only == null) {
                for (Journal.Edited e : edits) {
                    switch (restoreEdit(id, e)) {
                        case 1 -> editsPut++;
                        case 0 -> editsConflict++;
                        default -> editsUnloaded++;
                    }
                }
                if (!edits.isEmpty()) {
                    JsonObject be = new JsonObject();
                    be.addProperty("restored", editsPut);
                    if (editsConflict > 0) be.addProperty("conflicts", editsConflict);
                    if (editsUnloaded > 0) be.addProperty("unloaded", editsUnloaded);
                    others.add("block_entities", be);
                }
            }
            boolean whole = only == null && !others.has("incomplete") && skippedFinal == 0 && editsUnloaded == 0
                    && (kills == null || !kills.has("unloaded"));
            Journal.Change now = Journal.current();
            long by = now == null ? 0 : now.id;
            // Marked undone only when every piece has finished; a failed piece leaves the change revertible again.
            CompletableFuture.allOf(started.stream().map(Job::done).toArray(CompletableFuture[]::new)).thenRun(() -> server.execute(() -> {
                if (whole && started.stream().allMatch(j -> j.state() == Job.State.DONE)) journal.undone(id, by);
                reverting.remove(id);
                journal.reverting(id, false);
            }));
            JsonArray jobs = new JsonArray();
            for (Job j : started) jobs.add(j.id());
            JsonObject out = new JsonObject();
            out.addProperty("change", id);
            out.add("jobs", jobs);
            out.addProperty("positions", pieces.stream().mapToInt(p -> (int) p[5]).sum());
            // Blocks a bot mined during the change stay broken (E3.6).
            if (minedFinal > 0) out.addProperty("mined_kept", minedFinal);
            if (only != null) out.addProperty("part_of", only.player().toString());
            if (skippedFinal > 0) {
                // Positions skipped because their block's mod is gone, by block name (hole 8, E0.10); the change stays
                // revertible.
                JsonObject missing = new JsonObject();
                rec.missing().forEach(missing::addProperty);
                out.add("missing_mod", missing);
                out.addProperty("skipped", skippedFinal);
            }
            for (String k : others.keySet()) out.add(k, others.get(k));
            out.addProperty("note", "what changed since is left: positions as conflicts in each job, player slots and effects as conflicts per player; "
                    + "summoned entities in unloaded chunks (entities.missing) or holding what a player gave them (entities.kept) stay"
                    + (whole ? "" : "; players offline (incomplete) are put back by undoing it again once they are online"));
            return out;
        });
        // A revert that never started its pieces (refused) is no longer running.
        result.whenComplete((o, e) -> {
            if (e != null) {
                reverting.remove(id);
                journal.reverting(id, false);
            }
        });
        // E3.8 (ADR-2): every revert result says what it restored, kept and missed; blocks once their pieces finished
        // (the pieces run one after another, so waiting for the last waits for all), else pending.
        String partial = partialReason(id);
        return result.thenCompose(o -> {
            JsonArray jobs = o.getAsJsonArray("jobs");
            if (jobs.isEmpty() || waitSeconds == 0) {
                if (jobs.isEmpty()) {
                    o.add("report", ua.zentix.almighty.audit.RevertReport.of(o, List.of(), partial));
                    return CompletableFuture.completedFuture((JsonElement) o);
                }
                return onMain(() -> jobDescriptions(jobs)).thenApply(ds -> {
                    o.add("report", ua.zentix.almighty.audit.RevertReport.of(o, ds, partial));
                    return (JsonElement) o;
                });
            }
            return onMain(() -> jobs().get(jobs.get(jobs.size() - 1).getAsLong())).thenCompose(j -> await(j, waitSeconds))
                    .thenCompose(last -> onMain(() -> jobDescriptions(jobs))).thenApply(ds -> {
                        if (!ds.isEmpty()) o.add("job", ds.get(0));
                        o.add("report", ua.zentix.almighty.audit.RevertReport.of(o, ds, partial));
                        return (JsonElement) o;
                    });
        });
    }

    /** The descriptions of a revert's block jobs still in the history (server thread). */
    private List<JsonObject> jobDescriptions(JsonArray ids) {
        List<JsonObject> out = new ArrayList<>();
        for (JsonElement i : ids) {
            Job j = jobs().get(i.getAsLong());
            if (j != null) out.add(j.describe());
        }
        return out;
    }

    /** Why change {@code id} is only partly recorded (truncated, unrecorded, failed), from its index entry; null if whole. */
    private String partialReason(long id) {
        JsonObject d = journal.describe(id);
        if (d == null) return null;
        for (String why : List.of("failed", "truncated", "unrecorded")) if (d.has(why) && d.get(why).getAsBoolean()) return why;
        if (d.has("unrestorable") && d.get("unrestorable").getAsBoolean()) return "effects";
        return null;
    }

    /**
     * Undo what change {@code id} did to entities and players (server thread): its summoned entities that are loaded,
     * still carry its tag and hold what they held when summoned are discarded (an armour stand a player dressed since
     * stays: {@code entities.kept}); the player deltas are restored as one plan ({@link
     * ua.zentix.almighty.audit.PlayerSnapshot#restore}), each player once. Returns the {@code entities} and
     * {@code players} result fields, and {@code incomplete} when a player was offline (the change then stays revertible
     * for them).
     */
    JsonObject revertOthers(Journal.Records rec, long id) {
        JsonObject out = new JsonObject();
        if (!rec.entities().isEmpty() && !journal.restored(id, null)) {
            int removed = 0, missing = 0, kept = 0;
            String tag = Journal.summonTag(id);
            for (int i = rec.entities().size() - 1; i >= 0; i--) {
                Journal.Summoned s = rec.entities().get(i);
                net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, s.dim());
                net.minecraft.world.entity.Entity e = level == null ? null : level.getEntity(s.id());
                if (e == null || e.isRemoved() || !Mc.tags(e).contains(tag)) {
                    missing++;
                } else if (Journal.held(e) != s.held()) {
                    kept++;
                } else {
                    e.discard();
                    removed++;
                }
            }
            JsonObject en = new JsonObject();
            en.addProperty("removed", removed);
            // Killed since, or in a chunk that is not loaded now; or holding what a player gave it. Each keeps its tag.
            if (missing > 0) en.addProperty("missing", missing);
            if (kept > 0) en.addProperty("kept", kept);
            if (missing + kept > 0) en.addProperty("tag", tag);
            out.add("entities", en);
            journal.markRestored(id, null);
        }
        List<ua.zentix.almighty.audit.PlayerSnapshot.Delta> deltas = new ArrayList<>();
        for (net.minecraft.nbt.CompoundTag t : rec.players()) {
            try {
                var d = ua.zentix.almighty.audit.PlayerSnapshot.read(server, t);
                if (!journal.restored(id, d.player())) deltas.add(d);
            } catch (RuntimeException e) {
                LOG.warn("Almighty journal: change {} has a player record that cannot be read: {}", id, e.toString());
            }
        }
        if (!deltas.isEmpty()) {
            JsonArray players = new JsonArray();
            JsonArray offline = new JsonArray();
            for (var r : ua.zentix.almighty.audit.PlayerSnapshot.restore(server, deltas, null, true, journal.takenSlots(id)).players()) {
                players.add(r.json());
                if (r.online()) journal.markRestored(id, r.player());
                else offline.add(r.name());
            }
            out.add("players", players);
            if (!offline.isEmpty()) out.add("incomplete", offline);
        }
        return out;
    }

    /**
     * Whether change {@code id} overwrote any position exactly as the victim's own earlier changes left it (their
     * {@code part.own}); fills {@code part.built}. Off the server thread: reads change files.
     */
    public boolean overwroteOwn(long id, Journal.Part part) {
        try {
            var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
            built(journal.read(id, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag)), part);
        } catch (java.io.IOException | RuntimeException e) {
            return false;
        }
        return !part.built().isEmpty();
    }

    /** Own changes' positions read at most for one victim's restore (off the server thread). */
    static final long BUILT_READ_MAX = 2_000_000;

    /**
     * The positions of change {@code rec} that are a victim's own builds ({@code part.built}): where its first write
     * found exactly what the victim's own earlier changes ({@code part.own}, oldest first) left there. Off the server
     * thread (reads change files); at most {@link #BUILT_READ_MAX} positions of own changes are read.
     */
    private void built(Journal.Records rec, Journal.Part part) {
        Map<String, Map<Long, net.minecraft.world.level.block.state.BlockState>> first = new java.util.HashMap<>();
        for (int i = 0; i < rec.size(); i++) {
            if (rec.before()[i] == null) continue;
            first.computeIfAbsent(rec.dims().get(rec.dim()[i]), d -> new java.util.HashMap<>()).putIfAbsent(rec.pos()[i], rec.before()[i]);
        }
        Map<String, Map<Long, net.minecraft.world.level.block.state.BlockState>> left = new java.util.HashMap<>();
        var blocks = server.registryAccess().lookupOrThrow(net.minecraft.core.registries.Registries.BLOCK);
        long read = 0;
        for (long own : part.own()) {
            Journal.Records o;
            try {
                o = journal.read(own, tag -> net.minecraft.nbt.NbtUtils.readBlockState(blocks, tag));
            } catch (java.io.IOException e) {
                continue;
            }
            if ((read += o.size()) > BUILT_READ_MAX) break;
            for (int j = 0; j < o.size(); j++) {
                String d = o.dims().get(o.dim()[j]);
                Map<Long, net.minecraft.world.level.block.state.BlockState> f = first.get(d);
                if (f != null && f.containsKey(o.pos()[j]) && o.after()[j] != null) left.computeIfAbsent(d, x -> new java.util.HashMap<>()).put(o.pos()[j], o.after()[j]);
            }
        }
        for (var byDim : left.entrySet()) {
            Map<Long, net.minecraft.world.level.block.state.BlockState> f = first.get(byDim.getKey());
            for (var e : byDim.getValue().entrySet()) {
                if (f.get(e.getKey()) == e.getValue()) part.built().computeIfAbsent(byDim.getKey(), x -> new java.util.HashSet<>()).add(e.getKey());
            }
        }
    }

    /**
     * A victim's part of change {@code id} (server thread): the summoned entities near them or in their chunks, their
     * own player delta, and (when the change took items from them) the items it gave others, taken back as one plan.
     * Their part is marked put back at once, so a second restore is refused while the block pieces still run.
     */
    JsonObject restoreFor(Journal.Records rec, long id, Journal.Part part) {
        JsonObject out = new JsonObject();
        if (!rec.entities().isEmpty()) {
            int removed = 0;
            String tag = Journal.summonTag(id);
            for (int i = rec.entities().size() - 1; i >= 0; i--) {
                Journal.Summoned s = rec.entities().get(i);
                net.minecraft.server.level.ServerLevel level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, s.dim());
                net.minecraft.world.entity.Entity e = level == null ? null : level.getEntity(s.id());
                if (part.player().equals(s.at()) && e != null && !e.isRemoved() && Mc.tags(e).contains(tag) && Journal.held(e) == s.held()) {
                    e.discard();
                    removed++;
                }
            }
            JsonObject en = new JsonObject();
            en.addProperty("removed", removed);
            out.add("entities", en);
        }
        List<ua.zentix.almighty.audit.PlayerSnapshot.Delta> deltas = new ArrayList<>();
        for (net.minecraft.nbt.CompoundTag t : rec.players()) {
            try {
                var d = ua.zentix.almighty.audit.PlayerSnapshot.read(server, t);
                // Another player's part already put back whole stays as it is.
                if (d.player().equals(part.player()) || !journal.restored(id, d.player())) deltas.add(d);
            } catch (RuntimeException e) {
                LOG.warn("Almighty journal: change {} has a player record that cannot be read: {}", id, e.toString());
            }
        }
        if (!deltas.isEmpty()) {
            var outcome = ua.zentix.almighty.audit.PlayerSnapshot.restore(server, deltas, part.player(), true, journal.takenSlots(id));
            boolean whole = true;
            for (var r : outcome.players()) {
                if (!r.player().equals(part.player())) continue;
                out.add("player", r.json());
                // Offline, or items held back because what the change gave cannot be taken back: their part waits.
                whole = r.online() && r.held() == 0;
            }
            journal.markTaken(id, outcome.taken());
            if (!whole) {
                out.addProperty("incomplete", true);
                return out;
            }
        }
        journal.markRestored(id, part.player());
        return out;
    }

    /**
     * The part of change {@code id} that touched {@code player} (online), from the server thread; null if it did not
     * touch them or they are offline.
     */
    private Journal.Part victimPart(java.util.UUID player, long id) {
        try {
            return onMain(() -> {
                net.minecraft.server.level.ServerPlayer p = server.getPlayerList().getPlayer(player);
                if (p == null) return null;
                ua.zentix.almighty.audit.Affected.Entry e = ua.zentix.almighty.audit.Affected.one(this, p, id);
                return e == null ? null : e.part();
            }).get(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            return null;
        }
    }

    /** Whether an undo of this change is running now (its pieces are queued or working). */
    public boolean reverting(long id) {
        return reverting.contains(id);
    }

    public Journal journal() {
        return journal;
    }

    public ua.zentix.almighty.world.Consistency consistency() {
        return consistency;
    }

    public Audit audit() {
        return audit;
    }

    public Pause pause() {
        return pause;
    }

    /** Pause one agent (or, null, every agent): its calls with effects are refused, its jobs freeze, its bots stop. */
    public int pause(String agent) {
        pause.pause(agent);
        int stopped = 0;
        for (ua.zentix.almighty.bot.Bot bot : bots.all()) {
            if (agent == null || bot.controller().equals(agent)) {
                bot.stop("paused by the owner");
                stopped++;
            }
        }
        return stopped;
    }

    /**
     * {@code /almighty stop [agent]} (hard rule 2, E0.9): pause that agent (or, null, every agent; kept across restarts),
     * cancel its jobs (every agent's: all but the owner's own, {@code internal}), which closes their changes so
     * {@code /almighty undo} can revert them, stop its bots and turn its rules off. {@code resume} lifts the pause only.
     * Server thread.
     */
    public JsonObject stop(String agent) {
        JsonObject out = new JsonObject();
        // G84: a server stop still counting down is the GM's work too: the owner's stop calls it off.
        if (ua.zentix.almighty.work.Restart.cancel()) out.addProperty("restart_cancelled", true);
        out.addProperty("bots_stopped", pause(agent));
        out.addProperty("jobs_cancelled", cancelJobs(agent, false));
        out.add("rules_off", rules.turnOffAgents(agent, "stopped by the owner (/almighty stop)"));
        // E6.3: the GM's datapacks are the owner's, so only a stop of every agent turns their functions off.
        if (agent == null) out.addProperty("datapacks_disabled", dataPacks.disableAll());
        // Its bots' and rules' open changes close now, so /almighty undo reverts their work at once (E3.6).
        for (var it = ruleChanges.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            // A GM datapack's change (the owner's) closes with a stop of every agent, as its functions turn off (E6.3).
            boolean pack = entry.getKey().startsWith("pack/");
            if (agent != null ? !entry.getValue().agent.equals(agent) : !pack && entry.getValue().agent.equals(ua.zentix.almighty.bridge.Caller.INTERNAL.name())) continue;
            entry.getValue().release();
            ruleChangeOpened.remove(entry.getKey());
            it.remove();
        }
        return out;
    }

    /**
     * Cancel waiting and running jobs: {@code agent}'s, or with null every agent's ({@code everything}: the owner's own
     * too). A cancelled job ends at once and releases its change. Returns how many. Server thread.
     */
    public int cancelJobs(String agent, boolean everything) {
        int n = 0;
        for (ua.zentix.almighty.work.Job job : jobs.active()) {
            boolean match = agent != null ? agent.equals(job.agent())
                    : everything || !job.agent().equals(ua.zentix.almighty.bridge.Caller.INTERNAL.name());
            if (match && jobs.cancel(job.id())) n++;
        }
        return n;
    }

    public ua.zentix.almighty.feed.Status status() {
        return status;
    }

    public ua.zentix.almighty.feed.Receipts receipts() {
        return receipts;
    }

    public ua.zentix.almighty.feed.Mutes mutes() {
        return mutes;
    }

    public Inbox inbox() {
        return inbox;
    }

    /** Request tickets minted for addressed messages. */
    public Tickets tickets() {
        return tickets;
    }

    /** The method table behind every transport (the single choke point for checks). */
    public Dispatch dispatch() {
        return dispatch;
    }

    /** MCP and sign-in on the bridge port; null when the bridge is not running. */
    public Mcp mcp() {
        return mcp;
    }

    /** The running bridge; null on integrated servers, in GameTest or when disabled. */
    public Bridge bridge() {
        return bridge;
    }

    /** The {@code state} variable for scripts and rules. */
    public Map<String, Object> state() {
        return state;
    }

    /**
     * Call on the server thread; errors complete the future exceptionally. From another thread the call is queued and
     * runs between ticks while this tick's GM budget (shared with jobs) lasts, else at tick end (at least one call per
     * tick); on the server thread itself (GameTest, rules, commands) it runs at once.
     */
    public <T> CompletableFuture<T> onMain(MainCall<T> call) {
        CompletableFuture<T> out = new CompletableFuture<>();
        // The caller travels with the call: jobs and bots started on the server thread know which agent acts.
        ua.zentix.almighty.bridge.Caller caller = Dispatch.current();
        // The change journal travels too: writes this call makes on the server thread belong to its change.
        Journal.Change change = Journal.current();
        Runnable run = () -> {
            if (stopped) {
                out.completeExceptionally(RpcException.unavailable("The server is stopping"));
                return;
            }
            try {
                // Completed inside the caller's scope: continuations that run here (thenCompose on the server thread)
                // still act as this caller, so a job they submit is tagged with the right agent.
                // Players are watched around calls that can touch them: what it did to each goes into its change (F6).
                // Completed after the watch has recorded (G46): completing runs the call's end, which on this thread
                // releases the change at once, and a released change takes no player delta.
                Dispatch.as(caller, () -> Journal.with(change, () -> {
                    T value = ua.zentix.almighty.audit.PlayerSnapshot.around(server, change, call::run);
                    return out.complete(value);
                }));
            } catch (VirtualMachineError e) {
                if (!(e instanceof StackOverflowError)) throw e;
                out.completeExceptionally(e);
            } catch (Throwable e) {
                // Never into the tick loop: server.execute used to log such throws; a queued call must not crash the tick.
                out.completeExceptionally(e);
            }
        };
        if (server.isSameThread()) run.run();
        else if (stopped) out.completeExceptionally(RpcException.unavailable("The server is stopping"));
        else {
            worldCalls.add(run);
            // Stopped meanwhile: the drain in stop() may have missed this call; it fails fast when run here.
            if (stopped) {
                for (Runnable r; (r = worldCalls.poll()) != null; ) r.run();
            } else if (drainQueued.compareAndSet(false, true)) {
                server.execute(this::drainBetweenTicks);
            }
        }
        return out;
    }

    /**
     * Submit a job from the server thread and wait up to {@code waitSeconds} for completion; if unfinished, return
     * its current description (the job continues and remains visible in {@code jobs}).
     */
    public CompletableFuture<JsonElement> submit(MainCall<? extends Job> factory, int waitSeconds) {
        return onMain(() -> {
            jobs.admit();
            return jobs.submit(factory.run());
        }).thenCompose(job -> await(job, waitSeconds));
    }

    /** Wait up to {@code waitSeconds} for job completion. */
    public CompletableFuture<JsonElement> await(Job job, int waitSeconds) {
        CompletableFuture<JsonElement> out = new CompletableFuture<>();
        // Copy: the job future's description is shared by all waiters, while a snapshot appends an image to the response.
        job.done().thenAccept(d -> out.complete(d.deepCopy()));
        if (!job.done().isDone() && waitSeconds <= 0) {
            // wait 0: the job's state now, on the server thread at once (no timer hop through a shared pool, whose
            // thread may be busy for many ticks; a GameTest tick is not 50 ms).
            if (server.isSameThread()) {
                out.complete(job.describe());
            } else {
                onMain(job::describe).whenComplete((d, e) -> {
                    if (e != null) out.completeExceptionally(e instanceof CompletionException c ? c.getCause() : e);
                    else out.complete(d);
                });
            }
        } else if (!job.done().isDone()) {
            CompletableFuture.delayedExecutor(waitSeconds, TimeUnit.SECONDS).execute(() -> {
                if (out.isDone()) return;
                onMain(job::describe).whenComplete((d, e) -> {
                    if (e != null) out.completeExceptionally(e instanceof CompletionException c ? c.getCause() : e);
                    else out.complete(d);
                });
            });
        }
        return out;
    }

    @FunctionalInterface
    public interface MainCall<T> {
        T run() throws RpcException;
    }
}
