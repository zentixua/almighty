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
    /** The journal's record of each GM command, at the command (undo reverts what the GM's own operations recorded). */
    private ua.zentix.almighty.audit.CommandRecord commandRecord;

    public ua.zentix.almighty.audit.CommandRecord commandRecord() {
        return commandRecord;
    }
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
    /** Deciding commands, builds and rules by effect. */
    private final ua.zentix.almighty.policy.effect.EffectDecisions effectDecisions;
    /** Reverting what the journal recorded: undo, a victim's restore, undo since. */
    private final ua.zentix.almighty.audit.Undo undo;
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
        this.effectDecisions = new ua.zentix.almighty.policy.effect.EffectDecisions(this, server);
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
        Nodes.kindDefault(effectDecisions::profileHolds);
        // Feedback F2: a request's command beyond the content limits is refused before anyone is asked to allow it.
        gate.contentCheck((caller, method, params, rights) -> {
            CompletableFuture<Object> checked = onMain(() -> {
                effectDecisions.commandContent(caller, rights, method, params, effectDecisions.commandAs(rights));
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
        gate.confirmations(decisions.confirmations(), effectDecisions::prompt);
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
                    if (DenyList.COMMAND_METHODS.contains(method)) effectDecisions.denyCommands(method, params);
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
                reloads);
        // E6.4: what a pack defines is read on the server thread (the dispatcher, tags and selectors live there).
        dataPacks.classifier(files -> onMain(() -> ua.zentix.almighty.packs.PackKinds.classify(server, effects, files)).join());
        this.files = new ua.zentix.almighty.policy.ConfigFiles(almightyConfig, policies, gate, ua.zentix.almighty.policy.ConfigFiles.digest(decisions))
                .world(norms, profiles).datapacks(dataPacks);
        // G91: what a GM datapack defines is decided by kind with the writer's rights, as their own calls are.
        files.kindCheck((r, kinds) -> onMain(() -> {
            effectDecisions.decideKinds(r, kinds, "Not written");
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
        // Undo reverts what the GM's own operations recorded: each command records itself, read from the effect tables.
        ua.zentix.almighty.act.CommandRunner.recorder(commandRecord = new ua.zentix.almighty.audit.CommandRecord(effects::table));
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
        this.undo = new ua.zentix.almighty.audit.Undo(this, server, journal, jobs, areas, gate, documents, ruleUndo, memoryUndo, rules, memory);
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
     * G118: the change behind damage whose source carries no change tag, or 0: the change that summoned the owner of what
     * hit (a summoned evoker's vex, a summoned skeleton's arrow). A mob the GM only moved, rewrote or angered is not its
     * blow: undo reverts only what the GM's own operations recorded, and so does attribution. An untagged blast is
     * nobody's. Only for victims that are someone's (others' players and pets): a mob's fight with a mob costs nothing
     * more. Server thread.
     */
    long attributed(net.minecraft.world.entity.LivingEntity victim, net.minecraft.world.damagesource.DamageSource source) {
        if (!(victim instanceof net.minecraft.server.level.ServerPlayer) && !(victim instanceof net.minecraft.world.entity.OwnableEntity)) return 0;
        for (net.minecraft.world.entity.Entity e : new net.minecraft.world.entity.Entity[] {source.getEntity(), source.getDirectEntity()}) {
            if (e == null || e instanceof net.minecraft.server.level.ServerPlayer) continue;
            net.minecraft.world.entity.Entity owner = e instanceof net.minecraft.world.entity.OwnableEntity o ? o.getOwner()
                    : e instanceof net.minecraft.world.entity.TraceableEntity t ? t.getOwner() : null;
            if (owner != null && !(owner instanceof net.minecraft.server.level.ServerPlayer)) {
                long id = Journal.changeOf(owner);
                if (id > 0) return id;
            }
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
    public ua.zentix.almighty.policy.rights.RightsTable.Subject creator(ua.zentix.almighty.rules.Declarative.Creator c,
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

    /** The world's profile, re-read when packs reload or the files change; server thread. */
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
                    ua.zentix.almighty.policy.effect.EffectDecisions.RuleDecision d = effectDecisions.decideRule(c, role, level, pos, command);
                    net.minecraft.commands.CommandSourceStack source = ua.zentix.almighty.act.CommandRunner.sourceFor(server, level, pos, d.as());
                    effectDecisions.ruleZones(c, role, source, command);
                    effectDecisions.liveCaps(c.player(), c.agent(), d.effects(), source);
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
     * The open change for this rule's writes (server thread), opening one if none is open. Public for GameTests
     * ({@code GmJournalGameTests.undoSinceRevertsAnOpenMinuteChange}).
     */
    public Journal.Change ruleChange(ua.zentix.almighty.rules.Declarative.Creator c, String rule) {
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

    public ua.zentix.almighty.policy.effect.Effects effects() {
        return effects;
    }

    public ua.zentix.almighty.policy.effect.EffectDecisions effectDecisions() {
        return effectDecisions;
    }

    public Policies policies() {
        return policies;
    }

    public Gate gate() {
        return gate;
    }

    public ua.zentix.almighty.audit.Undo undo() {
        return undo;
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
        // Its rules' open changes close now, so /almighty undo reverts their work at once.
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
                Dispatch.as(caller, () -> Journal.with(change, () -> out.complete(call.run())));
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
