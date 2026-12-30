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
import ua.zentix.almighty.work.Ticks;
import ua.zentix.almighty.world.Areas;

import java.nio.file.Path;
import com.google.gson.JsonArray;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.TimeUnit;

/**
 * The game master for one server run: feed, job queue, chunks and bridge. Lives from {@code ServerStartedEvent} to
 * {@code ServerStoppedEvent}; each singleplayer world gets its own instance.
 */
public final class GmServer {
    private static final Logger LOG = LogUtils.getLogger();
    private static volatile GmServer current;

    private final MinecraftServer server;
    /** The world's streams: durable, one seq across restarts; in memory on a GameTest server. */
    private final ua.zentix.almighty.stream.Streams streams;
    private final ua.zentix.almighty.policy.People people;
    private final ua.zentix.almighty.feed.KeptLines kept;
    private final Jobs jobs;
    private final ua.zentix.almighty.scope.Held held = new ua.zentix.almighty.scope.Held();
    /** The threads {@code script} calls run on, off the server thread. */
    private final ua.zentix.almighty.script.ScriptWorkers scriptWorkers;
    private final Areas areas;
    /** The GM's forced chunks ({@code forceload add} the safe way). */
    private final ua.zentix.almighty.world.ForcedChunks forced = new ua.zentix.almighty.world.ForcedChunks();
    /** Shared by all rules until server shutdown (their {@code state} variable); server thread only. */
    private final Map<String, Object> state = new LinkedHashMap<>();
    private final ua.zentix.almighty.feed.CallReceipts callReceipts;
    private final Rules rules;
    /** What rules do in the world, checked as their creators. */
    private final ua.zentix.almighty.rules.RuleActions ruleActions = new ua.zentix.almighty.rules.RuleActions(this);
    /** The role and grant methods. */
    private final ua.zentix.almighty.policy.RoleChanges roleChanges = new ua.zentix.almighty.policy.RoleChanges(this);
    private final ua.zentix.almighty.rules.RuleChanges ruleChanges = new ua.zentix.almighty.rules.RuleChanges(this);
    private final Bots bots;
    private final ua.zentix.almighty.policy.effect.Effects effects;
    /** The journal's record of each GM command, at the command (undo reverts what the GM's own operations recorded). */
    private ua.zentix.almighty.audit.CommandRecord commandRecord;

    public ua.zentix.almighty.audit.CommandRecord commandRecord() {
        return commandRecord;
    }
    private final ua.zentix.almighty.mind.PersonLines lines = new ua.zentix.almighty.mind.PersonLines(this);
    private final ua.zentix.almighty.documents.Asker asker = new ua.zentix.almighty.documents.Asker(this);
    private final ua.zentix.almighty.policy.WorldSetup setup = new ua.zentix.almighty.policy.WorldSetup(this);
    private final ua.zentix.almighty.policy.ClaimRights claimRights = new ua.zentix.almighty.policy.ClaimRights(this);
    private final ua.zentix.almighty.feed.ConsentNotice consent = new ua.zentix.almighty.feed.ConsentNotice(this);
    private final ua.zentix.almighty.policy.SummonedDamage summonedDamage = new ua.zentix.almighty.policy.SummonedDamage(this);
    private final Dispatch dispatch;
    private final Tickets tickets = new Tickets(System::currentTimeMillis);
    /** The minds the GM host runs: their registry, inboxes, tokens and the host protocol. */
    private final ua.zentix.almighty.mind.Minds minds;
    /** The game masters' file tree (the server's memory, skills and notes, the world's games and facts) beside the owner's tables. */
    private ua.zentix.almighty.documents.FileTree fileTree;
    /** People's consent to minds and games ({@code rights/grants/} of the file tree), read live by the gate. */
    private volatile ua.zentix.almighty.policy.Grants grants;
    private final Inbox inbox;
    private final ua.zentix.almighty.feed.Status status;
    private final ua.zentix.almighty.feed.Receipts receipts = new ua.zentix.almighty.feed.Receipts(System::currentTimeMillis);
    /** Sends each request's receipt when its work is done, and keeps the request's changes together for one undo. */
    private final ua.zentix.almighty.feed.ReceiptSender receiptSender = new ua.zentix.almighty.feed.ReceiptSender(this);
    private final ua.zentix.almighty.feed.Mutes mutes;
    private final Pause pause;
    private final ua.zentix.almighty.policy.rights.Usage usage = new ua.zentix.almighty.policy.rights.Usage(System::currentTimeMillis);
    private final ua.zentix.almighty.bridge.CallRate callRate = new ua.zentix.almighty.bridge.CallRate(System::currentTimeMillis);
    private final ua.zentix.almighty.policy.Roles roles;
    private final ua.zentix.almighty.world.Claims claims = ua.zentix.almighty.compat.Compat.claims();
    /** What an installed logging mod recorded (#744); without one it has no source. */
    private final ua.zentix.almighty.world.WorldHistory history;
    private final Journal journal;
    /** Deciding commands, builds and rules by effect. */
    private final ua.zentix.almighty.policy.effect.EffectDecisions effectDecisions;
    /** Reverting what the journal recorded: undo, a victim's restore, undo since. */
    private final ua.zentix.almighty.audit.HistoryUndo historyUndo;
    private final ua.zentix.almighty.audit.Undo undo;
    private final ua.zentix.almighty.documents.DocumentChanges documents;
    private final ua.zentix.almighty.rules.RuleUndo ruleUndo;
    /** Box holds and the global lane (VISION V22): requests never silently overwrite each other. */
    private final ua.zentix.almighty.world.Consistency consistency;
    private final Policies policies;
    private final Gate gate;
    private final Decisions decisions;
    private ua.zentix.almighty.policy.ConfigFiles files;
    /** Resource packs on players: {@code <world>/almighty/packs.json}, pushed on change and on join. */
    private ua.zentix.almighty.packs.Packs packs;
    /** Programs on players' clients ({@code <world>/almighty/client/}). */
    private ua.zentix.almighty.clients.Clients clients;
    /** The house norms, the server's or this world's own. */
    private final ua.zentix.almighty.knowledge.Norms norms;
    /** The profiles and the world's choice. */
    private final ua.zentix.almighty.policy.Profiles.Loaded profiles;
    private final ua.zentix.almighty.policy.rights.LiveTable rights;
    /** The owner's method defaults ({@code config/almighty/rights/}). */
    private final Path rightsDir;
    /** The owner's rule files, {@code config/almighty/rules/} (the default route among them: {@code rules/RuleFiles}). */
    private final Path rulesDir;

    /** The owner's rule files' folder ({@code config/almighty/rules}). */
    public Path rulesDir() {
        return rulesDir;
    }
    private static final java.util.Set<String> PAUSE_ALLOWS = java.util.Set.of("cancel", "area.release", "rule.remove", "bot.remove");
    /**
     * What a stopped scope's fence lets through: cleaning up (as a pause does), undo, and moving to another scope; every
     * other call with effects acting in a stopped scope is refused 409 {@code stopped}.
     */
    public static final java.util.Set<String> FENCE_ALLOWS = java.util.Set.of("cancel", "area.release", "rule.remove", "bot.remove", "undo",
            "scope.open", "scope.use", "scope.pause", "scope.resume", "scope.stop", "scope.undo");
    /** The ownership tree: what each call makes joins its caller's current scope. */
    private final ua.zentix.almighty.scope.Scopes scopes;
    private final Audit audit;
    /** Null on integrated servers, in GameTest or when disabled. */
    private BridgeStart.Running running;
    /** The GM's share of each tick: its budget, queued world calls, the tick rate. */
    private final Ticks ticks;
    /** The GM's reload and datapack enable|disable, off the server thread; each run ends in a reload feed event. */
    private final ua.zentix.almighty.act.Reloads reloads;
    private final ua.zentix.almighty.act.Searches searches = new ua.zentix.almighty.act.Searches();
    /** The GM's datapacks, documents of the world's store written out to {@code <world>/datapacks}. */
    private final ua.zentix.almighty.packs.DataPacks dataPacks;
    private volatile boolean stopped;

    /** {@code configDir}: {@code config/almighty} of the running server (policy, agents). */
    private GmServer(MinecraftServer server, Path configDir) {
        this.server = server;
        this.callReceipts = new ua.zentix.almighty.feed.CallReceipts(this);
        boolean gametest = gametest(server);
        Path worldAlmighty = server.getWorldPath(LevelResource.ROOT).resolve("almighty");
        // The owner's pause survives a restart; GameTest keeps it in memory, so a failed run never pauses the next.
        this.pause = new Pause(gametest ? null : configDir.resolve("pause.json"));
        ua.zentix.almighty.script.LiveRegions.world(server.getWorldPath(LevelResource.ROOT));
        this.history = ua.zentix.almighty.compat.Compat.history(server);
        this.streams = gametest ? new ua.zentix.almighty.stream.Streams()
                : new ua.zentix.almighty.stream.Streams(worldAlmighty.resolve("streams"),
                ua.zentix.almighty.stream.Streams.Retention::live, System::currentTimeMillis);
        this.people = new ua.zentix.almighty.policy.People(server, streams);
        this.kept = new ua.zentix.almighty.feed.KeptLines(streams, people);
        this.ticks = new Ticks(this, server);
        this.effectDecisions = new ua.zentix.almighty.policy.effect.EffectDecisions(this, server);
        this.jobs = new Jobs(streams, Ticks::jobNanos);
        this.scriptWorkers = new ua.zentix.almighty.script.ScriptWorkers(GmConfig.SCRIPTS_THREADS::get,
                d -> streams.append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, typed("script_abandoned", d)));
        jobs.bounds(GmConfig.JOBS_PER_WORKER.get(), GmConfig.JOBS_PER_AGENT.get());
        this.areas = new Areas(GmConfig.MAX_CHUNKS.get());
        this.rules = new Rules(server, ua.zentix.almighty.platform.Platform.get().events(), streams, state,
                worldAlmighty.resolve("rules.json"),
                configDir.resolve("rules.json"));
        this.bots = new Bots(this);
        // GameTest keeps the tree in memory, as the audit: a failed run never leaves a scope paused for the next.
        this.scopes = new ua.zentix.almighty.scope.Scopes(gametest ? null : worldAlmighty.resolve("scopes.json"), System::currentTimeMillis);
        jobs.scopes(scopes::here, scopes::ticks);
        // A person's work scope is named for them (for-<name>); the profile cache is safe off the server thread.
        scopes.names(id -> ua.zentix.almighty.platform.Mc.cachedName(server, id));
        rules.scopes(scopes::paused, scopes::ticks);
        // The minds: GameTest keeps them in memory, as the tree.
        this.minds = new ua.zentix.almighty.mind.Minds(gametest ? null : worldAlmighty.resolve("minds.json"), streams, scopes, System::currentTimeMillis);
        minds.settings(GmConfig.MINDS_HOST_AGENT::get, GmConfig.MINDS_PERSON_BUDGET_USD::get);
        minds.quiet(GmConfig.MINDS_QUIET_S::get);
        minds.load();
        // A stop a mind's host has not read keeps its fence through the person's next line (it lifts on host.stopped).
        scopes.keepFence(minds::stopPending);
        ua.zentix.almighty.scope.ScopeHolders.register(this, scopes);
        this.reloads = new ua.zentix.almighty.act.Reloads(server, r -> streams.append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.stream.Words.unknown(typed("reload", r), "errors")));
        this.effects = new ua.zentix.almighty.policy.effect.Effects(server, bots::isBotName,
                configDir.resolve("effects"));
        this.journal = new Journal(worldAlmighty.resolve("changes"),
                journalBytes(), journalAge());
        // What an edited block entity holds when its change ends: read on the server thread, in a loaded chunk only.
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
        // Document writes become file pointers of the change that made them: undo {change} restores files too.
        this.documents = new ua.zentix.almighty.documents.DocumentChanges(journal,
                worldAlmighty.resolve("changes"), server::execute, server::isSameThread);
        ua.zentix.almighty.documents.DocumentStore.listen((store, path, change) -> {
            documents.changed(store, path, change);
            // A grant's file put back by a journal undo (not the file tree's own write): read the grants again.
            if (grants != null && path.contains(ua.zentix.almighty.policy.Grants.DIR)) grants.stale();
        });
        // Rules added or removed by a change are undone by the action's inverse.
        this.ruleUndo = new ua.zentix.almighty.rules.RuleUndo(journal, worldAlmighty.resolve("changes"));
        rules.undoLog(ruleUndo);

        // Which chunks a change wrote in were claimed then (only those can be a victim's claim later).
        journal.claims((dim, key) -> {
            if (!claims.active()) return false;
            var level = ua.zentix.almighty.audit.PlayerSnapshot.level(server, dim);
            var cp = Mc.chunkPos(key);
            return level != null && claims.claimed(level, Mc.chunkX(cp), Mc.chunkZ(cp));
        });
        this.consistency = new ua.zentix.almighty.world.Consistency(this);
        // A request that leaves without a receipt (stopped, expired, nothing left) is answered all the same.
        receipts.onDropped(consistency::answered);
        // GameTest keeps the audit in memory: no files in the test run directory.
        this.audit = new Audit(gametest ? null
                : server.getServerDirectory().resolve("logs").resolve("almighty"),
                GmConfig.AUDIT_DAYS.get());
        // The owner's pause of the agent, or a pause of the job's scope (scope pause), freezes its builds and undos.
        jobs.paused(j -> pause.paused(j.agent()) || scopes.paused(j.scope()));
        // Live rights: a build whose requester (or, unasked, whose agent) lost the right is held, a rule
        // whose creator did too; the person and the admins are told once, and /gm adopt moves it.
        held.notice(i -> server.execute(() -> ua.zentix.almighty.feed.GmCommand.held(this, i)));
        rules.held(held);
        jobs.rights(j -> j.agent().equals(ua.zentix.almighty.bridge.Agents.RESERVED)
                || this.gate().holds(j.agent(), j.approvedBy() != null ? j.approvedBy() : j.requester(), j.needs(), ua.zentix.almighty.scope.ScopePaths.mind(j.scope()), j.place())
                ? null : (j.approvedBy() != null ? "the admin who approved it" : j.requester() == null ? "agent " + j.agent() : "its requester")
                + " may no longer " + j.needs().description() + " there", held);
        rules.paused(pause::all);
        // One agent paused: all its rules stop; pause of all keeps the owner's (rules.paused above).
        rules.agentPaused(pause::pausedAlone);
        this.absent = new ua.zentix.almighty.act.Absent(server);
        this.inbox = new Inbox(server, streams, tickets, () -> running == null ? null : running.bridge().agents());
        // A message the server did not pass on is an audit line too (the owner's record of what was not heard).
        inbox.onDrop((p, reason, input) -> audit.dropped(ua.zentix.almighty.platform.Mc.name(p.getGameProfile()), p.getUUID(), reason, input));
        this.status = new ua.zentix.almighty.feed.Status(server, System::currentTimeMillis);
        this.mutes = new ua.zentix.almighty.feed.Mutes(gametest ? null : worldAlmighty.resolve("mutes.json"));
        // A kept message follows the agent players are routed to now.
        tickets.handover((t, agent) -> inbox.handsOver(t.agent(), agent, t.player()));
        this.roles = new ua.zentix.almighty.policy.Roles(configDir.resolve("roles.json"),
                System::currentTimeMillis);
        Nodes.granted(roles::of);
        // Rights the owner gave to whole roles by answering an ask ([Tonight], [Always]).
        Nodes.kindGrants(roles::kindHeld);
        this.policies = new Policies(configDir.resolve("policy.toml"));
        audit.zone(() -> policies.current().timezone());
        // Bot names from a thread-safe set the bots keep (the gate runs on bridge threads).
        this.gate = new Gate(policies, tickets, Nodes::holds, bots::isBotName);
        gate.usage(usage);
        // Every world decides by effect, one path, from its profile.
        // A kind node's default (what a permission plugin falls back to) is the world's profile at the player's role.
        Nodes.kindDefault(effectDecisions::profileHolds);
        // A request's command beyond the content limits is refused before anyone is asked to allow it.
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
        this.decisions = new Decisions(server, new Confirmations(System::currentTimeMillis), tickets, streams);
        decisions.grants(roles, () -> policies.current().timezone() != null ? policies.current().timezone() : java.time.ZoneId.systemDefault());
        decisions.minds(minds);
        gate.confirmations(decisions.confirmations(), effectDecisions::prompt);
        // A question tells what the call does as the server reads it, whoever asks and before it is decided.
        decisions.confirmations().reader((caller, method, params, known) -> method.equals("build")
                ? List.of(ApiBuild.question(server, new ua.zentix.almighty.bridge.Args(params, caller)))
                : effectDecisions.effects(caller, method, params, known));
        this.dispatch = new Dispatch(Api.methods(this), List.of(
                Dispatch.Check.once((caller, method, params) -> {
                    // Per worker (else per scope), under the agent's ceiling. The scope says where, never who: here it
                    // is only a fairness key, and a caller naming many scopes still meets the agent's ceiling. A
                    // standing feed poll (it parks) is not counted; cleaning up (as a pause allows it) counts only
                    // under the ceiling, never in its own window, so a looping worker can be cancelled.
                    if (caller.agent() != null && !Api.standingPoll(streams, method, params)) {
                        var limits = policies.current().limits();
                        long own = PAUSE_ALLOWS.contains(method) ? 0 : limits.callsPerMinute();
                        callRate.charge(caller.name(), caller.worker(), caller.scope(), own, limits.agentCallsPerMinute());
                    }
                }),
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
                (caller, method, params) -> {
                    // A stopped scope's fence (scope stop, /gm stop): nothing more with effects acts there until it lifts.
                    if (!Api.readOnly(method, params) && !FENCE_ALLOWS.contains(method) && scopes.fenced(caller)) {
                        String at = scopes.fencedAt(scopes.acting(caller));
                        // The one short reply to the person who stopped it (no buttons) still goes.
                        if (!("say".equals(method) && ua.zentix.almighty.act.Deliveries.onlyTo(params, scopes.stopper(at)))) {
                            throw ua.zentix.almighty.scope.Scopes.refusal(at);
                        }
                    }
                },
                gate),
                Api::readOnly);
        decisions.dispatch(dispatch);
        decisions.owners(() -> policies.current().owners());
        rules.guard(ruleActions, System::currentTimeMillis);
        this.norms = new ua.zentix.almighty.knowledge.Norms(configDir, worldAlmighty);
        this.packs = new ua.zentix.almighty.packs.Packs(server, worldAlmighty, GmConfig.PACKS_PUBLIC_URL::get, p -> bots.of(p) != null);
        this.profiles = new ua.zentix.almighty.policy.Profiles.Loaded(configDir.resolve("profiles"), configDir.resolve("world.toml"),
                worldAlmighty.resolve("world.toml"));
        this.rightsDir = configDir.resolve("rights");
        this.rulesDir = configDir.resolve("rules");
        this.dataPacks = new ua.zentix.almighty.packs.DataPacks(server, worldAlmighty, server.getWorldPath(LevelResource.DATAPACK_DIR),
                reloads);
        // What a pack defines is read on the server thread (the dispatcher, tags and selectors live there).
        dataPacks.classifier(files -> onMain(() -> ua.zentix.almighty.packs.PackKinds.classify(server, effects, files, System::nanoTime)).join());
        this.files = new ua.zentix.almighty.policy.ConfigFiles(configDir, policies, gate, ua.zentix.almighty.policy.ConfigFiles.digest(decisions))
                .world(norms, profiles).datapacks(dataPacks);
        // What a GM datapack defines is decided by kind with the writer's rights, as their own calls are.
        files.kindCheck((r, kinds) -> onMain(() -> {
            effectDecisions.decideKinds(r, kinds, "Not written");
            return null;
        }).join());
        // Read the profiles once now (server thread), so a profile can be chosen before anything asks for one.
        profiles.refresh(server.getResourceManager(), System.currentTimeMillis());
        // What a request beyond the player's rights does on this world's profile is a row of the ask column.
        // One rights table decides nodes, zones, kinds, levels and amounts; a permission plugin is read per
        // player at evaluation. Rebuilt when the policy, a role, a grant or the profile changes.
        this.rights = new ua.zentix.almighty.policy.rights.LiveTable(policies::current, profiles::active, roles::kindGrants,
                Nodes.live(Nodes::holds));
        gate.table(rights);
        // The places installed mods declare unsafe (Sable's plots), for the deny list; none without such a mod.
        ua.zentix.almighty.world.UnsafeRegions.set(ua.zentix.almighty.compat.Compat.unsafeRegions());
        dispatch.requester((caller, params) -> gate.designate(caller, params));
        // A call made for a delivered line carries its delivery id (Dispatch.delivery).
        dispatch.listen((caller, method, params, text, result, error, nanos, change) ->
                audit.ended(caller, method, params, text, result, error, nanos, Api.readOnly(method, params), change,
                        dispatch.deliveryOf(caller, params)));
        // The change journal: every call with effects records its block writes, and its jobs continue the change.
        // A guarded change's command whose box meets another owner's hold does not run (scripts, rules below owner).
        ua.zentix.almighty.act.CommandRunner.holdCheck((c, source, command) -> consistency == null ? null
                : consistency.heldAgainst(ua.zentix.almighty.world.Consistency.owner(c), source, command));
        // A script's or rule's command that changes a global setting leaves its change partly undoable, said so.
        ua.zentix.almighty.act.CommandRunner.globalCheck((source, command) -> consistency != null && consistency.unrecordedGlobal(source, command));
        // Undo reverts what the GM's own operations recorded: each command records itself, read from the effect tables.
        ua.zentix.almighty.act.CommandRunner.recorder(commandRecord = new ua.zentix.almighty.audit.CommandRecord(effects::table));
        // Principle 4: every policy refusal names who can allow it, in plain words.
        dispatch.explain((caller, e) -> ua.zentix.almighty.policy.OwnerAsks.explain(e,
                ua.zentix.almighty.policy.Nodes.deciders(ua.zentix.almighty.policy.Role.OWNER, caller.requester())));
        dispatch.around(new ua.zentix.almighty.audit.CallChanges(this));
        dispatch.listen(callReceipts);
        // An ask with nobody online who could allow it: the player hears it at once.
        gate.asks().notOnline((ticket, names) -> {
            server.execute(() -> {
                var player = ua.zentix.almighty.policy.Logins.player(server, ticket.player());
                if (player == null) return;
                status.end(ticket.player(), true);
                player.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get("almighty.ask.not_online",
                        ua.zentix.almighty.feed.GmMessages.language(player), names));
            });
        });
        ua.zentix.almighty.mind.MindWiring.wire(this);
        this.fileTree = new ua.zentix.almighty.documents.FileTree(configDir, worldAlmighty, server.getWorldData().getLevelName()).tables(files)
                .manual(() -> onMain(() -> ua.zentix.almighty.knowledge.Knowledge.fromData(server))
                        .thenApply(data -> ua.zentix.almighty.knowledge.Knowledge.manual(data, ua.zentix.almighty.knowledge.GmRoles.text(files.dir(), "gm"))))
                .catalog(ua.zentix.almighty.knowledge.Knowledge.catalog(this))
                .minds(minds::openedAt)
                .known(new ua.zentix.almighty.documents.FileAccess.Known() {
                    @Override
                    public String mind(String name) {
                        return minds.identity(name.toLowerCase(java.util.Locale.ROOT), people::seen);
                    }

                    @Override
                    public java.util.UUID person(String name) {
                        return people.seen(name);
                    }
                });
        if (fileTree.unmoved() != null) LOG.warn("Almighty: {}. This world's folder: {}", fileTree.unmoved(), worldAlmighty);
        this.grants = new ua.zentix.almighty.policy.Grants(fileTree.dir(), System::currentTimeMillis);
        grants.reload();
        // Leaving a game or mind also ends the claims its rules have on the person's lines (idempotent: it may fire twice).
        grants.onLeave(rules::left);
        // Every change to a file is an event on file/<path> (its readers then: events shows it only to them).
        fileTree.listen((path, action, version, by, meta) -> {
            ruleActions.fileChanged(path);
            if (ua.zentix.almighty.policy.Grants.isGrant(path)) consent.changed(path);
            JsonObject d = new JsonObject();
            d.addProperty("path", path);
            if (version != null) d.addProperty("version", version);
            d.addProperty("by", by.principal());
            if (meta != null) d.add("meta", meta.json());
            ua.zentix.almighty.stream.Streams.Source source = by.server() ? ua.zentix.almighty.stream.Streams.Source.SERVER
                    : new ua.zentix.almighty.stream.Streams.Source(by.mind() != null ? "mind" : "agent", by.mind() != null ? by.mind() : by.agent());
            streams.append("file/" + path, source, typed(action, d));
        });
        this.historyUndo = new ua.zentix.almighty.audit.HistoryUndo(this);
        this.undo = new ua.zentix.almighty.audit.Undo(this, server, journal, jobs, areas, gate, documents, ruleUndo, rules);
        this.clients = new ua.zentix.almighty.clients.Clients(this, worldAlmighty);
        ua.zentix.almighty.ui.UiChannel.programs(clients);
        // A mind's drop: file:<path> hides that file or folder from it, beyond the file's own readers.
        fileTree.hide((who, path) -> who.mind() != null && minds.hidden(who.mind(), path));
    }

    public ua.zentix.almighty.bridge.CallRate callRate() {
        return callRate;
    }

    public ua.zentix.almighty.act.Searches searches() {
        return searches;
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

    /** A GameTest server: it keeps its state in memory, so a failed run leaves nothing for the next, and has no bridge. */
    public static boolean gametest(MinecraftServer server) {
        return server instanceof net.minecraft.gametest.framework.GameTestServer;
    }

    static GmServer start(MinecraftServer server, Path configDir) {
        // GameTest sets its own policies per test and starts private.
        boolean gametest = gametest(server);
        GmServer gm = new GmServer(server, configDir);
        current = gm;
        // A new install starts as a friends' server.
        gm.policies.load(gametest ? Policy.Preset.PRIVATE : Policy.Preset.FRIENDS);
        Nodes.start(server, gm.policies::current);
        // The method kinds' default rows (the mod's, datapacks', the owner's), read again after /reload or an edit.
        ua.zentix.almighty.policy.rights.MethodDefaults.refresh(server.getResourceManager(), gm.rightsDir, System.currentTimeMillis());
        // A world that chose no profile starts on the template its facts suggest, setup open.
        gm.setup.fresh();
        Nodes.refresh(server);
        ua.zentix.almighty.policy.Identity.onlineMode(server.usesAuthentication());
        ua.zentix.almighty.policy.Logins.start(server);
        gm.rules.load();
        // The owner's rules as files (the default route of people's lines among them), the mod's, datapacks', then config's.
        gm.rules.files(server.getResourceManager(), gm.rulesDir, System.currentTimeMillis());
        // The server stream says the world is up again, and since when it was down (the newest event before now).
        JsonObject up = new JsonObject();
        long down = gm.streams.lastTime();
        if (down > 0) up.addProperty("down_since", down);
        gm.streams.append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, typed("start", up));
        // Packs are served on the game port of a dedicated server (players of a LAN world reach no such port).
        if (!gametest && server.isDedicatedServer() && GmConfig.PACKS_HOST.get()) ua.zentix.almighty.packs.PackHost.install(server, gm.packs.dir());
        // GameTest never runs the bridge (Fabric API's test server calls itself dedicated).
        if (!gametest) gm.running = BridgeStart.start(gm, configDir);
        return gm;
    }

    /**
     * Tick end: bots (where the server ticks player connections), world calls and jobs within one shared budget
     * ({@link Ticks#runGmWork}), then chunk expiry and release, and the rest of the GM's per-tick work.
     */
    void tickEnd() {
        int tick = server.getTickCount();
        ticks.serverWorkEnded();
        bots.tick();
        // The gate reads the last profile read (bridge threads): keep it within 5 s of world.toml and /reload.
        if (tick % 100 == 0) profile();
        ticks.runGmWork(jobs);
        scriptWorkers.tick();
        areas.tick(tick);
        // Before the rules: a join they greet on is one whose login is done.
        ua.zentix.almighty.policy.Logins.tick(server, ua.zentix.almighty.feed.FeedListeners::arrived);
        // Rules on streams (the events appended since the last tick), times and tick counts.
        rules.tick();
        clients.tick();
        ruleChanges.tick();
        journal.flush();
        inbox.tick(tick);
        status.tick(tick, jobs.active());
        // Settled global changes answer before receipts are due (VISION V22).
        consistency.tick();
        receiptSender.tick();
        decisions.tick(tick);
        if (tick % 20 == 0) everySecond();
        if (tick % 72_000 == 0) usage.prune();
    }

    /** What follows files, settings, rights and end times: a second late is soon enough. */
    private void everySecond() {
        // The owner's journal bounds, read again as the config file changes.
        journal.limits(journalBytes(), journalAge());
        // A mind past its end time closes; its scope's work stops with it.
        for (String m : minds.expired()) {
            if (!minds.close(m, "its time ran out (ttl_hours)") || !scopes.exists("mind:" + m)) continue;
            try {
                scopes.stop("mind:" + m, null, "ttl", false);
            } catch (RpcException e) {
                LOG.warn("Almighty: stopping the scope of mind {}: {}", m, e.getMessage());
            }
        }
        clients.recheck();
        lifted.tick(this, ua.zentix.almighty.policy.Logins.players(server));
        Nodes.refresh(server);
        ua.zentix.almighty.policy.rights.MethodDefaults.refresh(server.getResourceManager(), rightsDir, System.currentTimeMillis());
        rules.files(server.getResourceManager(), rulesDir, System.currentTimeMillis());
    }

    /**
     * The server is about to sleep (between ticks: until its next one): true when the GM worked instead ({@link Ticks#idle}).
     */
    public boolean idle() {
        return !stopped && !ticks.ticking() && ticks.idle(jobs);
    }

    /** A call that changes something ran since {@link #awake} was last asked (server thread). */
    private boolean acted;

    /**
     * Whether the game master works here, so that an empty 26.x server does not count as empty ({@code
     * mixin/MinecraftServerMixin}): something changed since the last asking, a job goes on, a call waits for ticks, chunks
     * are held or still to be let go. Only a ticking server unloads the chunks the work loaded and saves its blocks. A call
     * that only reads is answered in a paused server's idle time and wakes nothing. Server thread, once per tick.
     */
    public boolean awake() {
        boolean now = acted || ticks.waiting() || jobs.goingOn() || bots.arriving() || consistency.settling() || areas.ticketed() > 0;
        acted = false;
        return now;
    }

    private static long journalBytes() {
        return (long) GmConfig.JOURNAL_MAX_MB.get() << 20;
    }

    private static long journalAge() {
        return GmConfig.JOURNAL_MAX_DAYS.get() * 86_400_000L;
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
        if (running != null) running.bridge().stop();
        running = null;
        ticks.runQueued();
        bots.stop();
        rules.stop();
        jobs.cancelAll();
        searches.stop();
        ua.zentix.almighty.ui.UiChannel.programs(null);
        clients.stop();
        scriptWorkers.stopAll();
        status.stop();
        ruleChanges.close();
        consistency.stop();
        journal.stop();
        audit.stop();
        streams.append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, typed("stop", new JsonObject()));
        streams.stop();
        minds.close();
        scopes.close();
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

    public ua.zentix.almighty.stream.Streams streams() {
        return streams;
    }

    /** {@code data} with its {@code type} (the kind of event within its stream) first. */
    public static JsonObject typed(String type, JsonObject data) {
        JsonObject e = new JsonObject();
        e.addProperty("type", type);
        for (var f : data.entrySet()) if (!f.getKey().equals("type")) e.add(f.getKey(), f.getValue());
        return e;
    }

    public ua.zentix.almighty.mind.Minds minds() {
        return minds;
    }

    public ua.zentix.almighty.documents.FileTree fileTree() {
        return fileTree;
    }

    public ua.zentix.almighty.policy.Grants grants() {
        return grants;
    }

    public ua.zentix.almighty.script.ScriptWorkers scriptWorkers() {
        return scriptWorkers;
    }

    /** Who a name or a UUID means. */
    public ua.zentix.almighty.policy.People people() {
        return people;
    }

    public ua.zentix.almighty.feed.KeptLines kept() {
        return kept;
    }

    public Jobs jobs() {
        return jobs;
    }

    /** The ownership tree. */
    public ua.zentix.almighty.scope.Scopes scopes() {
        return scopes;
    }

    public Areas areas() {
        return areas;
    }

    public ua.zentix.almighty.world.ForcedChunks forced() {
        return forced;
    }

    /** Work held for lost rights: rules and builds whose principal no longer holds what they need. */
    public ua.zentix.almighty.scope.Held held() {
        return held;
    }

    /**
     * {@code /gm adopt}: the held work in {@code path} and below acts as {@code person} from now on, each
     * piece only if their own rights cover it; each moved piece's own scope then serves them too. Server thread.
     */
    public JsonObject adopt(String path, java.util.UUID person, String name) {
        JsonObject r = rules.adopt(path, null, person, name);
        JsonObject j = jobs.adopt(path, person);
        r.getAsJsonArray("adopted").addAll(j.getAsJsonArray("adopted"));
        r.getAsJsonArray("refused").addAll(j.getAsJsonArray("refused"));
        // Only the scopes of the pieces that moved serve the adopter too; whom they served keeps their stop.
        r.getAsJsonArray("scopes").addAll(j.getAsJsonArray("scopes"));
        for (var s : r.getAsJsonArray("scopes")) scopes.adopt(s.getAsString(), person);
        JsonObject d = new JsonObject();
        d.addProperty("scope", path);
        d.addProperty("person", person.toString());
        d.addProperty("name", name);
        d.add("adopted", r.get("adopted"));
        d.add("refused", r.get("refused"));
        streams.append("system", ua.zentix.almighty.stream.Streams.Source.player(name), typed("work.adopted", d));
        return r;
    }

    public ua.zentix.almighty.rules.RuleChanges ruleChanges() {
        return ruleChanges;
    }

    public Rules rules() {
        return rules;
    }

    public ua.zentix.almighty.mind.PersonLines lines() {
        return lines;
    }

    public ua.zentix.almighty.documents.Asker asker() {
        return asker;
    }

    public ua.zentix.almighty.policy.WorldSetup setup() {
        return setup;
    }

    public ua.zentix.almighty.policy.ClaimRights claimRights() {
        return claimRights;
    }

    public ua.zentix.almighty.feed.ConsentNotice consent() {
        return consent;
    }

    public ua.zentix.almighty.policy.SummonedDamage summonedDamage() {
        return summonedDamage;
    }

    public Bots bots() {
        return bots;
    }

    public ua.zentix.almighty.audit.HistoryUndo historyUndo() {
        return historyUndo;
    }

    public ua.zentix.almighty.world.WorldHistory history() {
        return history;
    }

    public ua.zentix.almighty.world.Claims claims() {
        return claims;
    }

    public ua.zentix.almighty.policy.Roles roles() {
        return roles;
    }

    private final ua.zentix.almighty.act.Absent absent;

    /** Players who left while work they asked for goes on (#693). */
    public ua.zentix.almighty.act.Absent absent() {
        return absent;
    }

    private final ua.zentix.almighty.feed.LiftedNotices lifted = new ua.zentix.almighty.feed.LiftedNotices();

    /** The lifted rows each online player was told; new ones are told as they are lifted. */
    public ua.zentix.almighty.feed.LiftedNotices lifted() {
        return lifted;
    }

    public ua.zentix.almighty.packs.Packs packs() {
        return packs;
    }

    public ua.zentix.almighty.clients.Clients clients() {
        return clients;
    }

    public ua.zentix.almighty.policy.ConfigFiles files() {
        return files;
    }

    public ua.zentix.almighty.knowledge.Norms norms() {
        return norms;
    }

    /**
     * The restart wrapper on vanilla {@code stop}: a countdown line to every player in their language, then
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

    /** The owner's method defaults directory ({@code config/almighty/rights/}). */
    public Path rightsDir() {
        return rightsDir;
    }

    /** The rights table. */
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

    public Decisions decisions() {
        return decisions;
    }

    public ua.zentix.almighty.rules.RuleActions ruleActions() {
        return ruleActions;
    }

    public ua.zentix.almighty.policy.RoleChanges roleChanges() {
        return roleChanges;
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
     * {@code /almighty stop [agent]} (hard rule 2): pause that agent (or, null, every agent; kept across restarts),
     * then the same scope stop for each of its roots (every agent's: all but the owner's own, {@code agent:internal}):
     * its rules, jobs, bots and programs, prepared areas and buttons go in this tick, and the jobs' changes close so
     * {@code /almighty undo} can revert them. {@code resume} lifts the pause only. Server thread.
     */
    public JsonObject stop(String agent) {
        JsonObject out = new JsonObject();
        // A server stop still counting down is the GM's work too: the owner's stop calls it off.
        if (ua.zentix.almighty.work.Restart.cancel()) out.addProperty("restart_cancelled", true);
        pause.pause(agent);
        com.google.gson.JsonArray roots = new com.google.gson.JsonArray();
        JsonObject removed = new JsonObject();
        // On a new map an agent may have nothing here but its rules kept for the server: they are in its root all the same.
        for (String root : rules.serverScopes()) if (agent == null || root.equals("agent:" + agent)) scopes.known(root);
        for (String root : scopes.roots(agent)) {
            try {
                // No fence kept: the pause refuses its calls, and in-flight calls of the stopped scopes are fenced anyway.
                JsonObject r = scopes.stop(root, null, "the owner (/almighty stop)", false);
                roots.add(root);
                for (var e : r.getAsJsonObject("removed").entrySet()) {
                    com.google.gson.JsonArray all = removed.has(e.getKey()) ? removed.getAsJsonArray(e.getKey()) : new com.google.gson.JsonArray();
                    all.addAll(e.getValue().getAsJsonArray());
                    removed.add(e.getKey(), all);
                }
            } catch (RpcException gone) {
                // A root that went meanwhile has nothing to stop.
            }
        }
        out.add("scopes", roots);
        out.add("removed", removed);
        // Bots the agent controls (handed to it by bot.control, spawned by another) stop too, as a pause stops them.
        out.addProperty("bots_stopped", pause(agent));
        // The GM's datapacks are the owner's, so only a stop of every agent turns their functions off.
        if (agent == null) out.addProperty("datapacks_disabled", dataPacks.disableAll());
        // Its rules' open changes close now, so /almighty undo reverts their work at once.
        ruleChanges.closeOf(agent);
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

    public ua.zentix.almighty.feed.CallReceipts callReceipts() {
        return callReceipts;
    }

    public ua.zentix.almighty.feed.Receipts receipts() {
        return receipts;
    }

    public ua.zentix.almighty.feed.ReceiptSender receiptSender() {
        return receiptSender;
    }

    public Ticks ticks() {
        return ticks;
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
        return running == null ? null : running.mcp();
    }

    /** The running bridge; null on integrated servers, in GameTest or when disabled. */
    public Bridge bridge() {
        return running == null ? null : running.bridge();
    }

    /** The {@code state} variable for rules. */
    public Map<String, Object> state() {
        return state;
    }

    /**
     * Call on the server thread; errors complete the future exceptionally. From another thread the call is queued and
     * runs between ticks while this tick's GM budget (shared with jobs) lasts or the server is idle, else at tick end (at
     * least one call per tick); on the server thread itself (GameTest, rules, commands) it runs at once.
     */
    public <T> CompletableFuture<T> onMain(MainCall<T> call) {
        CompletableFuture<T> out = new CompletableFuture<>();
        // The caller travels with the call: jobs and bots started on the server thread know which agent acts.
        ua.zentix.almighty.bridge.Caller caller = Dispatch.current();
        // The change journal travels too: writes this call makes on the server thread belong to its change.
        Journal.Change change = Journal.current();
        // And the yes a call runs on: one run off the server thread is asked no second time there.
        Confirmations.Pending confirmed = Confirmations.running();
        Runnable run = () -> Confirmations.within(confirmed, () -> {
            if (stopped) {
                out.completeExceptionally(RpcException.unavailable("The server is stopping"));
                return;
            }
            // A call already in flight when its scope was stopped does nothing more there (the fence).
            if (change != null && change.scopeSeq < scopes.seq() && !FENCE_ALLOWS.contains(change.method)
                    && scopes.stoppedSince(change.scope, change.scopeSeq)) {
                out.completeExceptionally(ua.zentix.almighty.scope.Scopes.refusal(change.scope));
                return;
            }
            if (change != null) acted = true;
            try {
                // Completed inside the caller's scope: continuations that run here (thenCompose on the server thread)
                // still act as this caller, so a job they submit is tagged with the right agent.
                if (change != null && change.joinsCalls) {
                    // A script's call: its server-thread time per tick, which the GM budget bounds.
                    long t0 = System.nanoTime();
                    try {
                        Dispatch.as(caller, () -> Journal.with(change, () -> out.complete(call.run())));
                    } finally {
                        change.onServer(server.getTickCount(), System.nanoTime() - t0, !ticks.idling());
                    }
                } else {
                    Dispatch.as(caller, () -> Journal.with(change, () -> out.complete(call.run())));
                }
            } catch (VirtualMachineError e) {
                if (!(e instanceof StackOverflowError)) throw e;
                out.completeExceptionally(e);
            } catch (Throwable e) {
                // Never into the tick loop: server.execute used to log such throws; a queued call must not crash the tick.
                out.completeExceptionally(e);
            }
        });
        if (server.isSameThread()) run.run();
        else if (stopped) out.completeExceptionally(RpcException.unavailable("The server is stopping"));
        else {
            // Stopped meanwhile: the drain in stop() may have missed this call; it fails fast when run then.
            ticks.queue(run, () -> stopped);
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
            // Waiting from the job's first moment: one that ends at once is heard here, not told a second time.
            return await(jobs.submit(factory.run()), waitSeconds);
        }).thenCompose(answer -> answer);
    }

    /** Wait up to {@code waitSeconds} for job completion. */
    public CompletableFuture<JsonElement> await(Job job, int waitSeconds) {
        CompletableFuture<JsonElement> out = new CompletableFuture<>();
        // Copy: the job future's description is shared by all waiters, while a snapshot appends an image to the response.
        // Counted before the done check: a job ending between the two still sees this call waiting (no note beside the reply).
        job.awaited(out);
        job.done().thenAccept(d -> out.complete(d.deepCopy()));
        if (job.done().isDone()) return out;
        // The job's state now, on the server thread.
        Runnable now = () -> onMain(job::describe).whenComplete((d, e) -> {
            if (e != null) out.completeExceptionally(e instanceof CompletionException c ? c.getCause() : e);
            else out.complete(d);
        });
        // wait 0: at once (no timer hop through a shared pool, whose thread may be busy for many ticks; a GameTest tick is not 50 ms).
        if (waitSeconds <= 0 && server.isSameThread()) out.complete(job.describe());
        else if (waitSeconds <= 0) now.run();
        else CompletableFuture.delayedExecutor(waitSeconds, TimeUnit.SECONDS).execute(() -> {
            if (!out.isDone()) now.run();
        });
        return out;
    }

    @FunctionalInterface
    public interface MainCall<T> {
        T run() throws RpcException;
    }
}
