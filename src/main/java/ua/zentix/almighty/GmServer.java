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

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.file.Path;
import com.google.gson.JsonArray;
import java.util.HashSet;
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

    /** {@code config/almighty} of the running server (policy, agents). */
    private static Path configDir;

    private final MinecraftServer server;
    /** The world's streams (C3): durable, one seq across restarts; in memory on a GameTest server. */
    private final ua.zentix.almighty.stream.Streams streams;
    private final Jobs jobs;
    private final ua.zentix.almighty.scope.Held held = new ua.zentix.almighty.scope.Held();
    /** The threads {@code script} calls run on, off the server thread (P2, 06.12 review). */
    private final ua.zentix.almighty.script.ScriptWorkers scriptWorkers;
    private final Areas areas;
    /** The GM's forced chunks ({@code forceload add} the safe way). */
    private final ua.zentix.almighty.world.ForcedChunks forced = new ua.zentix.almighty.world.ForcedChunks();
    /** Shared by all rules until server shutdown (their {@code state} variable); server thread only. */
    private final Map<String, Object> state = new LinkedHashMap<>();
    private final Rules rules;
    /** What rules do in the world, checked as their creators. */
    private final ua.zentix.almighty.rules.RuleActions ruleActions = new ua.zentix.almighty.rules.RuleActions(this);
    /** The role and grant methods. */
    private final ua.zentix.almighty.policy.RoleChanges roleChanges = new ua.zentix.almighty.policy.RoleChanges(this);
    private final Bots bots;
    private final ua.zentix.almighty.policy.effect.Effects effects;
    /** The journal's record of each GM command, at the command (undo reverts what the GM's own operations recorded). */
    private ua.zentix.almighty.audit.CommandRecord commandRecord;

    public ua.zentix.almighty.audit.CommandRecord commandRecord() {
        return commandRecord;
    }
    private final Dispatch dispatch;
    private final Tickets tickets = new Tickets(System::currentTimeMillis);
    /** The minds the GM host runs (gm-sessions WP3): their registry, inboxes, tokens and the host protocol. */
    private final ua.zentix.almighty.mind.Minds minds;
    /** WP5: the game masters' file tree (the server's memory, skills and notes, the world's games and facts) beside the owner's tables. */
    private ua.zentix.almighty.documents.FileTree fileTree;
    /** WP8: people's consent to minds and games ({@code rights/grants/} of the file tree), read live by the gate. */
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
    /** Resource packs on players (E6.6): {@code <world>/almighty/packs.json}, pushed on change and on join. */
    private ua.zentix.almighty.packs.Packs packs;
    /** Programs on players' clients ({@code <world>/almighty/client/}). */
    private ua.zentix.almighty.clients.Clients clients;
    /** The house norms, the server's or this world's own (feedback F11). */
    private final ua.zentix.almighty.knowledge.Norms norms;
    /** The profiles and the world's choice (feedback F11). */
    private final ua.zentix.almighty.policy.Profiles.Loaded profiles;
    private final ua.zentix.almighty.policy.rights.LiveTable rights;
    /** The owner's method defaults ({@code config/almighty/rights/}, E2.3). */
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
    static final java.util.Set<String> FENCE_ALLOWS = java.util.Set.of("cancel", "area.release", "rule.remove", "bot.remove", "undo",
            "scope.open", "scope.use", "scope.pause", "scope.resume", "scope.stop", "scope.undo");
    /** The ownership tree (gm-sessions C2): what each call makes joins its caller's current scope. */
    private final ua.zentix.almighty.scope.Scopes scopes;
    private final Audit audit;
    private Bridge bridge;
    private Mcp mcp;
    /** The GM's share of each tick: its budget, queued world calls, the tick rate. */
    private final Ticks ticks;
    /** E6.2: the GM's reload and datapack enable|disable, off the server thread; each run ends in a reload feed event. */
    private final ua.zentix.almighty.act.Reloads reloads;
    private final ua.zentix.almighty.act.Searches searches = new ua.zentix.almighty.act.Searches();
    /** E6.3: the GM's datapacks, documents of the world's store written out to {@code <world>/datapacks}. */
    private final ua.zentix.almighty.packs.DataPacks dataPacks;
    private volatile boolean stopped;
    private GmServer(MinecraftServer server) {
        // The owner's pause survives a restart (E0.9); GameTest keeps it in memory, so a failed run never pauses the next.
        this.pause = new Pause(server instanceof net.minecraft.gametest.framework.GameTestServer || GmServer.configDir == null ? null
                : GmServer.configDir.resolve("pause.json"));
        this.server = server;
        ua.zentix.almighty.script.LiveRegions.world(server.getWorldPath(LevelResource.ROOT));
        this.history = ua.zentix.almighty.compat.Compat.history(server);
        this.streams = server instanceof net.minecraft.gametest.framework.GameTestServer ? new ua.zentix.almighty.stream.Streams()
                : new ua.zentix.almighty.stream.Streams(server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("streams"),
                ua.zentix.almighty.stream.Streams.Retention::live, System::currentTimeMillis);
        this.ticks = new Ticks(this, server);
        this.effectDecisions = new ua.zentix.almighty.policy.effect.EffectDecisions(this, server);
        this.jobs = new Jobs(streams, Ticks::jobNanos);
        this.scriptWorkers = new ua.zentix.almighty.script.ScriptWorkers(GmConfig.SCRIPTS_THREADS::get,
                d -> streams.append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, typed("script_abandoned", d)));
        jobs.bounds(GmConfig.JOBS_PER_WORKER.get(), GmConfig.JOBS_PER_AGENT.get());
        this.areas = new Areas(GmConfig.MAX_CHUNKS.get());
        this.rules = new Rules(server, ua.zentix.almighty.platform.Platform.get().events(), streams, state,
                server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("rules.json"),
                (GmServer.configDir == null ? server.getServerDirectory().resolve("config").resolve("almighty") : GmServer.configDir).resolve("rules.json"));
        this.bots = new Bots(this);
        // GameTest keeps the tree in memory, as the audit: a failed run never leaves a scope paused for the next.
        this.scopes = new ua.zentix.almighty.scope.Scopes(server instanceof net.minecraft.gametest.framework.GameTestServer ? null
                : server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("scopes.json"), System::currentTimeMillis);
        jobs.scopes(scopes::here, scopes::ticks);
        // A person's work scope is named for them (for-<name>); the profile cache is safe off the server thread.
        scopes.names(id -> ua.zentix.almighty.platform.Mc.cachedName(server, id));
        rules.scopes(scopes::paused, scopes::ticks);
        // The minds (gm-sessions WP3): GameTest keeps them in memory, as the tree.
        this.minds = new ua.zentix.almighty.mind.Minds(server instanceof net.minecraft.gametest.framework.GameTestServer ? null
                : server.getWorldPath(LevelResource.ROOT).resolve("almighty").resolve("minds.json"), streams, scopes, System::currentTimeMillis);
        minds.settings(GmConfig.MINDS_HOST_AGENT::get, GmConfig.MINDS_PERSON_BUDGET_USD::get);
        minds.quiet(GmConfig.MINDS_QUIET_S::get);
        minds.load();
        // A stop a mind's host has not read keeps its fence through the person's next line (it lifts on host.stopped).
        scopes.keepFence(minds::stopPending);
        ua.zentix.almighty.scope.ScopeHolders.register(this, scopes);
        // Every stop is an event (gm-sessions C3/C5: the stream's stop event, from which the host interrupts the minds):
        // type stop on system, one per stopped scope, whoever stopped it (a person's /gm stop is also their gm_stop line
        // on player/<p>; a mind's or the owner's scope.stop only this).
        scopes.onStopped((path, person, by, removed) -> {
            JsonObject d = new JsonObject();
            d.addProperty("scope", path);
            if (person != null) d.addProperty("person", person.toString());
            if (by != null) d.addProperty("by", by);
            d.add("removed", removed);
            streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER, typed("stop", d));
            // C5: each mind whose tree it was in reads a stop item, and its fence holds until the host confirms.
            minds.stopped(path, person, by, stopText(path, by, removed));
        });
        this.reloads = new ua.zentix.almighty.act.Reloads(server, r -> streams.append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, ua.zentix.almighty.stream.Words.unknown(typed("reload", r), "errors")));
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
        ua.zentix.almighty.documents.DocumentStore.listen((store, path, change) -> {
            documents.changed(store, path, change);
            // A grant's file put back by a journal undo (not the file tree's own write): read the grants again (WP8).
            if (grants != null && path.contains(ua.zentix.almighty.policy.Grants.DIR)) grants.stale();
        });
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
        // The owner's pause of the agent, or a pause of the job's scope (scope pause), freezes its builds and undos.
        jobs.paused(j -> pause.paused(j.agent()) || scopes.paused(j.scope()));
        // Live rights (06.12 P1): a build whose requester (or, unasked, whose agent) lost the right is held, a rule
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
        this.inbox = new Inbox(server, streams, tickets, () -> bridge == null ? null : bridge.agents());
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
                    // under the ceiling, never in its own window, so a looping worker can be cancelled (game 08.12). So
                    // does the host's protocol: one GM host speaks for every mind, a few calls a line, and its poll
                    // refused for the rest of a minute left 50 talking players unheard for 25 s (#743). A mind that
                    // names no scope acts in its own, so one busy mind never uses up the others' minute.
                    if (caller.agent() != null && !Api.standingPoll(streams, method, params)) {
                        var limits = policies.current().limits();
                        boolean host = method.startsWith("host.") && caller.mind() == null && caller.name().equals(minds.hostAgent());
                        long own = host || PAUSE_ALLOWS.contains(method) ? 0 : limits.callsPerMinute();
                        String scope = caller.scope() == null && caller.mind() != null ? "mind:" + caller.mind() : caller.scope();
                        callRate.charge(caller.name(), caller.worker(), scope, own, limits.agentCallsPerMinute());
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
                        // The one short reply to the person who stopped it (no buttons): live check 6 saw it refused.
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
        Path almightyConfig = GmServer.configDir == null ? server.getServerDirectory().resolve("config").resolve("almighty") : GmServer.configDir;
        Path worldAlmighty = server.getWorldPath(LevelResource.ROOT).resolve("almighty");
        this.norms = new ua.zentix.almighty.knowledge.Norms(almightyConfig, worldAlmighty);
        this.packs = new ua.zentix.almighty.packs.Packs(server, worldAlmighty, GmConfig.PACKS_PUBLIC_URL::get, p -> bots.of(p) != null);
        this.profiles = new ua.zentix.almighty.policy.Profiles.Loaded(almightyConfig.resolve("profiles"), almightyConfig.resolve("world.toml"),
                worldAlmighty.resolve("world.toml"));
        this.rightsDir = almightyConfig.resolve("rights");
        this.rulesDir = almightyConfig.resolve("rules");
        this.dataPacks = new ua.zentix.almighty.packs.DataPacks(server, worldAlmighty, server.getWorldPath(LevelResource.DATAPACK_DIR),
                reloads);
        // E6.4: what a pack defines is read on the server thread (the dispatcher, tags and selectors live there).
        dataPacks.classifier(files -> onMain(() -> ua.zentix.almighty.packs.PackKinds.classify(server, effects, files, System::nanoTime)).join());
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
        dispatch.requester((caller, params) -> gate.designate(caller, params));
        // C4: a call made for a delivered line carries its delivery id (the hook WP3's for resolution fills: Dispatch.delivery).
        dispatch.listen((caller, method, params, text, result, error, nanos, change) ->
                audit.ended(caller, method, params, text, result, error, nanos, Api.readOnly(method, params), change,
                        dispatch.deliveryOf(caller, params)));
        // The change journal: every call with effects records its block writes, and its jobs continue the change.
        // G13: a guarded change's command whose box meets another owner's hold does not run (scripts, rules below owner).
        ua.zentix.almighty.act.CommandRunner.holdCheck((c, source, command) -> consistency == null ? null
                : consistency.heldAgainst(ua.zentix.almighty.world.Consistency.owner(c), source, command));
        // G51: a script's or rule's command that changes a global setting leaves its change partly undoable, said so.
        ua.zentix.almighty.act.CommandRunner.globalCheck((source, command) -> consistency != null && consistency.unrecordedGlobal(source, command));
        // Undo reverts what the GM's own operations recorded: each command records itself, read from the effect tables.
        ua.zentix.almighty.act.CommandRunner.recorder(commandRecord = new ua.zentix.almighty.audit.CommandRecord(effects::table));
        // Principle 4 (G18): every policy refusal names who can allow it, in plain words.
        dispatch.explain((caller, e) -> ua.zentix.almighty.policy.OwnerAsks.explain(e,
                ua.zentix.almighty.policy.Nodes.deciders(ua.zentix.almighty.policy.Role.OWNER, caller.requester())));
        dispatch.around(new Dispatch.Around() {
            @Override
            public Object begin(ua.zentix.almighty.bridge.Caller caller, String method, JsonObject params) {
                // A script's own calls (gm.call on its worker) join the script's change: one undo reverts all it did.
                Journal.Change outer = Journal.current();
                if (outer != null && outer.joinsCalls) {
                    Journal.Change joined = outer.tryRetain();
                    if (joined != null) return joined;
                }
                // A script may run a while: "on it" goes out before it starts (brief X5).
                if (method.equals("script") && caller.requester() != null && click(caller, params) == null) {
                    java.util.UUID player = caller.requester();
                    server.execute(() -> status.onIt(player));
                }
                // The change acts in the caller's scope: the index names it (scope undo), and a stop of it after this
                // moment fences what the call still does on the server thread (onMain).
                // The stop count first: a stop between the two reads then fences this call rather than slipping past.
                long seq = scopes.seq();
                Journal.Change c = journal.begin(caller.name(), method, caller.requester(), scopes.acting(caller), caller.mind(),
                        dispatch.deliveryOf(caller, params));
                c.scopeSeq = seq;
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
            public CompletableFuture<?> end(Object token) {
                Journal.Change c = (Journal.Change) token;
                // Released on the server thread: the change's file is written there.
                if (!server.isSameThread()) return server.submit(c::release);
                c.release();
                return CompletableFuture.completedFuture(null);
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
                var reached = ua.zentix.almighty.act.Deliveries.Reached.of(result);
                boolean bar = reached.bar();
                java.util.UUID asker0 = caller.requester();
                com.mojang.authlib.GameProfile askerProfile = asker0 == null ? null : knownPlayer(null, asker0);
                String askerName = askerProfile == null ? null : Mc.name(askerProfile);
                // A line for many answers the request only where it reached its player (brief X5: a public line for one
                // request is no answer to another's); the players named are answered by name.
                boolean askerReached = askerName != null && reached.many().stream().anyMatch(askerName::equalsIgnoreCase);
                java.util.List<String> to = askerReached ? java.util.List.of() : reached.direct();
                String ticket = caller.requester() != null ? ticket(caller, params) : null;
                if (ticket != null) inbox.friction().replied(ticket);
                // The line ends for the players the reply reaches: those it named; of a line for many, the request's own
                // player (brief X5: a public line for one request is no answer to another's), or everyone it reached
                // when it answers no request (an agent that does not pass for).
                java.util.UUID asker = caller.requester();
                server.execute(() -> {
                    if (ticket != null) receipts.replied(ticket);
                    if (askerReached) status.end(asker, !bar);
                    else if (asker == null) for (String name : reached.many()) {
                        var pl = Mc.playerByName(server, name);
                        if (pl != null) status.end(pl.getUUID(), !bar);
                    }
                    for (String name : reached.direct()) {
                        var pl = Mc.playerByName(server, name);
                        if (pl != null) status.end(pl.getUUID(), !bar);
                    }
                });
            }
            boolean looked = Api.readOnly(method, params);
            boolean bookkeeping = ua.zentix.almighty.feed.Receipts.bookkeeping(method);
            // A click is the player's own request, apart from any line of theirs that waits for an answer; one on a button the
            // server or an owner's rule sent runs in-process, for nobody by its caller.
            String clicked = click(caller, params);
            ua.zentix.almighty.policy.Tickets.Ticket click = clicked == null ? null : tickets.peek(clicked);
            java.util.UUID player = caller.requester() != null ? caller.requester() : click == null ? null : click.player();
            if (player == null) return;
            // What the call did, by its change (a script's calls: the script's), for its receipt; of a list, any line that ran.
            if (error == null && !looked && !bookkeeping && !method.equals("script") && ua.zentix.almighty.policy.Decisions.ranAny(result)) {
                effectDecisions.decided().done(change, method.equals("command") || method.equals("function"));
            }
            // A script's own call: part of what the script did, which the script's receipt tells.
            boolean joined = change > 0 && !method.equals("script") && journal.describe(change) instanceof JsonObject m
                    && m.get("method").getAsString().equals("script");
            // A request is answered when one of its calls returns with no receipt left waiting (its agent closed it
            // with a reply, or nothing of it makes a receipt): a global setting of it that another request overrode,
            // or overrides later, is told to its player then (VISION V22), after the reply. Queued after the receipt
            // bookkeeping below, so a call that starts a receipt is not taken for an answered request.
            String answers = looked || joined ? null : ticket(caller, params);
            try {
                if (error instanceof RpcException r && r.status() == 403 && r.code().equals("policy")) {
                    // F3: only refusals of what the GM tried to do for the player count as friction; the GM's own
                    // lookups (reads) never do. A request the owner was asked about (F10, asked: true) is not the
                    // player misbehaving either.
                    boolean asked = r.details().get("asked") instanceof com.google.gson.JsonPrimitive a && a.isBoolean() && a.getAsBoolean();
                    // Nor a command above the player's vanilla level: refused before it runs, as the game would refuse it.
                    boolean level = r.details().get("layer") instanceof com.google.gson.JsonPrimitive l
                            && l.getAsString().equals(ua.zentix.almighty.policy.effect.Decide.LEVEL);
                    if (!looked && !asked && !level) {
                        inbox.friction().refused(player);
                    }
                    return;
                }
                // A question put to the player about their own request (F12 friction).
                if (error instanceof RpcException r && r.status() == 202 && r.details().get("kind") instanceof com.google.gson.JsonPrimitive k
                        && k.getAsString().equals("requester")) {
                    inbox.friction().question(player);
                }
                if (error != null || joined) return;
                if (clicked != null) {
                    // What they allowed by it was told in the server's own words (granted), never the button's label.
                    if (method.equals("file") && "write".equals(ua.zentix.almighty.platform.JsonFields.string(params, "action"))
                            && ua.zentix.almighty.policy.Grants.isGrant(ua.zentix.almighty.platform.JsonFields.string(params, "path", ""))) return;
                } else {
                    if (looked || bookkeeping) return;
                    // Work for the player: a line still showing says "on it" (brief X5); only their reply or done ends it.
                    server.execute(() -> status.onIt(player));
                }
                // Commands report per command; a receipt only for what actually happened.
                if (ua.zentix.almighty.policy.Decisions.failed(result)) return;
                String ticket = ticket(caller, params);
                if (ticket == null) return;
                JsonObject kept = params.deepCopy();
                // A job that a look or a cancel names is not one the call started: nothing to wait for.
                JsonElement res = !looked && !bookkeeping && result instanceof JsonElement e ? e.deepCopy() : null;
                long recorded = change;
                server.execute(() -> {
                    if (clicked != null) receipts.clicked(ticket, player, method, kept, res, recorded);
                    else receipts.call(ticket, player, method, kept, res, recorded);
                });
            } finally {
                if (answers != null) server.execute(() -> {
                    if (!receipts.waiting(answers)) consistency.answered(answers);
                });
            }
        });
        // E2.7, ADR-2: an ask with nobody online who could allow it: the player hears it at once.
        gate.asks().notOnline((ticket, names) -> {
            server.execute(() -> {
                var player = ua.zentix.almighty.policy.Logins.player(server, ticket.player());
                if (player == null) return;
                status.end(ticket.player(), true);
                player.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get("almighty.ask.not_online",
                        ua.zentix.almighty.feed.GmMessages.language(player), names));
            });
        });
        wireMinds();
        // The owner's role for the game master (roles/<host agent>.md, else the Companion) reaches each companion's brief.
        minds.role(() -> ua.zentix.almighty.knowledge.GmRoles.text(files.dir(), minds.hostAgent()));
        this.fileTree = new ua.zentix.almighty.documents.FileTree(almightyConfig, worldAlmighty, server.getWorldData().getLevelName()).tables(files)
                .manual(() -> onMain(() -> ua.zentix.almighty.knowledge.Knowledge.fromData(server))
                        .thenApply(data -> ua.zentix.almighty.knowledge.Knowledge.manual(data, ua.zentix.almighty.knowledge.GmRoles.text(files.dir(), "gm"))))
                .catalog(ua.zentix.almighty.knowledge.Knowledge.catalog(this))
                .minds(minds::openedAt)
                .known(new ua.zentix.almighty.documents.FileAccess.Known() {
                    @Override
                    public String mind(String name) {
                        return minds.identity(name.toLowerCase(java.util.Locale.ROOT), this::person);
                    }

                    @Override
                    public java.util.UUID person(String name) {
                        com.mojang.authlib.GameProfile p = joined(name, null);
                        if (LOGIN_MOD.getAsBoolean()) return p == null ? null : Mc.id(p);
                        // A bot of the game master's that joined under the name is nobody's name.
                        if (p == null || Mc.id(p).equals(ua.zentix.almighty.bot.Bots.uuid(Mc.name(p)))) p = Mc.cachedProfile(server, name);
                        return p == null ? null : Mc.id(p);
                    }
                });
        if (fileTree.unmoved() != null) LOG.warn("Almighty: {}. This world's folder: {}", fileTree.unmoved(), worldAlmighty);
        this.grants = new ua.zentix.almighty.policy.Grants(fileTree.dir(), System::currentTimeMillis);
        grants.reload();
        // WP4: leaving a game or mind also ends the claims its rules have on the person's lines (idempotent: it may fire twice).
        grants.onLeave(rules::left);
        // C3: every change to a file is an event on file/<path> (its readers then: events shows it only to them).
        fileTree.listen((path, action, version, by, meta) -> {
            ruleActions.fileChanged(path);
            if (ua.zentix.almighty.policy.Grants.isGrant(path)) granted(path);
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
        // A mind's drop: file:<path> hides that file or folder from it (WP5's hook), beyond the file's own readers.
        fileTree.hide((who, path) -> who.mind() != null && minds.hidden(who.mind(), path));
    }

    /**
     * The minds' hooks (gm-sessions WP3): a mind's rights (its opener's minus its drops), {@code for} as a person's name
     * resolved to a line delivered to the mind (C4), the delivery a call serves (audit and journal), what calls for a
     * delivery did (its redelivery shows it), and what the registry tells the status line and the away timer.
     */
    private void wireMinds() {
        gate.minds(name -> {
            var c = minds.caps(name);
            return c == null ? null : new Gate.MindCap(c.capAgent(), c.owner(), c.drop(), name);
        });
        gate.work(minds::work);
        // #618: the powers the host enforces (box, web, unboxed engine), computed by the gate like every right of the mind.
        minds.powers(new ua.zentix.almighty.mind.Minds.Powers() {
            @Override
            public java.util.List<String> of(Gate.MindCap cap) {
                return gate.powers(minds.hostAgent(), cap);
            }

            @Override
            public boolean personHolds(java.util.UUID person, String power) {
                return gate.personHolds(minds.hostAgent(), person, power);
            }

            @Override
            public String canAllow(Gate.MindCap cap, String power) {
                return gate.canAllow(minds.hostAgent(), cap, power);
            }

            @Override
            public String canAllowPerson(java.util.UUID person, String power) {
                return gate.canAllowPerson(minds.hostAgent(), person, power);
            }
        });
        dispatch.binder((caller, method, params) -> {
            // An explicit "for": null is no narrowing: dropped before the gate (an agent then acts unasked; a mind's turn
            // acts as whom it carries, P1).
            if (params.has("for") && params.get("for").isJsonNull()) {
                JsonObject own = params.deepCopy();
                own.remove("for");
                params = own;
            }
            return method.equals("script") && params.has("path") ? Api.scriptFile(this, caller, params) : params;
        });
        dispatch.as((caller, params) -> gate.as(caller, params));
        // A call's own scope (a mind's subagent, game 07.12): resolved in the caller's tree, before anything reads where it acts.
        // A stopped one refuses what the fence refuses (cleanup, undo and the scope methods still pass).
        dispatch.scoper((caller, method, params, given) -> scopes.callScope(caller, given,
                !Api.readOnly(method, params) && !FENCE_ALLOWS.contains(method)));
        dispatch.delivery((caller, params) -> caller.mind() == null ? null : minds.deliveryOf(caller.mind(), caller.requester()));
        dispatch.listen((caller, method, params, text, result, error, nanos, change) -> {
            if (error != null || caller.mind() == null || Api.readOnly(method, params)) return;
            String d = minds.deliveryOf(caller.mind(), caller.requester());
            if (d == null) return;
            String summary = ua.zentix.almighty.platform.JsonFields.string(params, ua.zentix.almighty.policy.Summary.PARAM);
            minds.effect(caller.mind(), d, method + (summary != null ? ": " + summary : "") + (change > 0 ? " (change " + change + ")" : ""));
        });
        status.waiting(p -> minds.host().waiting(p));
        minds.told(new ua.zentix.almighty.mind.Minds.Told() {
            @Override
            public void taken(java.util.UUID person) {
                server.execute(() -> inbox.taken(minds.hostAgent(), person));
            }

            @Override
            public void acked(java.util.UUID person) {
                server.execute(() -> status.end(person, false));
            }

            @Override
            public void unanswered(java.util.UUID person) {
                server.execute(() -> {
                    var p = ua.zentix.almighty.policy.Logins.player(server, person);
                    status.end(person, true);
                    if (p != null) inbox.noticeAlways(p, "almighty.gm.unanswered");
                });
            }

            @Override
            public void unheard(java.util.UUID person) {
                server.execute(() -> {
                    var p = ua.zentix.almighty.policy.Logins.player(server, person);
                    status.end(person, true);
                    if (p != null) inbox.noticeAlways(p, "almighty.gm.unheard");
                });
            }
        });
    }

    /** What a stop turned off, in words (the stop line a mind reads, C5): the scope and each kind's removed ids. */
    static String stopText(String path, String by, JsonObject removed) {
        StringBuilder out = new StringBuilder("Scope ").append(path).append(" was stopped");
        if (by != null) out.append(" by ").append(by);
        out.append(": nothing more happens in it (new calls with effects there are refused until this stop is read; a short"
                + " reply to whoever stopped it still goes).");
        if (removed.isEmpty()) return out.append(" Nothing was running in it.").toString();
        out.append(" Turned off:");
        for (var e : removed.entrySet()) {
            java.util.List<String> ids = new java.util.ArrayList<>();
            e.getValue().getAsJsonArray().forEach(x -> ids.add(x.getAsString()));
            out.append(' ').append(e.getKey()).append(' ').append(String.join(", ", ids)).append(';');
        }
        out.setLength(out.length() - 1);
        return out.append(". What it changed stays until scope undo.").toString();
    }

    /**
     * Who a {@code file} call is for its files' readers and writers (WP5): the mind or agent that made it (from the
     * request, never from parameters), the person its ticket names and whether that person is an owner. The console
     * and in-process calls are the server.
     */
    public ua.zentix.almighty.documents.FileAccess.Who who(ua.zentix.almighty.bridge.Args a) throws ua.zentix.almighty.bridge.RpcException {
        ua.zentix.almighty.bridge.Caller c = a.caller();
        // An admin's or the console's yes lends the call their rights; the words stay whoever's who asked.
        String asker = null;
        var approved = ua.zentix.almighty.policy.Confirmations.running();
        if (approved != null && approved.kind == ua.zentix.almighty.policy.Confirmations.Kind.ADMIN) {
            asker = approved.requester == null ? "nobody (agent " + approved.caller.name() + ", unasked)"
                    : approved.requesterName + " (" + ua.zentix.almighty.policy.Nodes.role(approved.requester).id() + ")";
        }
        if (c.agent() == null && c.mind() == null) {
            return asker == null ? ua.zentix.almighty.documents.FileAccess.Who.SERVER
                    : new ua.zentix.almighty.documents.FileAccess.Who(true, null, null, null, true, null, false, null, asker);
        }
        String person = null;
        java.util.UUID personId = null;
        boolean owner = false, own = false;
        if (c.requester() != null) {
            ua.zentix.almighty.policy.Gate.Rights r = gate.rights(c, a.raw());
            if (r.ticket() != null) {
                person = r.ticket().name();
                personId = r.ticket().player();
                owner = r.owner();
                // The person's own click (its ticket the server minted for it), not a line a mind serves.
                own = tickets.isOwn(r.ticket().id(), a.raw());
            }
        }
        return new ua.zentix.almighty.documents.FileAccess.Who(false, c.mind(), c.agent() == null ? null : c.agent().name(), person, owner,
                personId, own, minds.identity(c.mind()), asker != null ? asker : gate.as(c, a.raw()));
    }

    /** The same for a rule's creator: its mind or agent, and the person it was made for. */
    public ua.zentix.almighty.documents.FileAccess.Who who(ua.zentix.almighty.rules.Declarative.Creator c, boolean owner) {
        if (c.agent() == null) return ua.zentix.almighty.documents.FileAccess.Who.SERVER;
        return new ua.zentix.almighty.documents.FileAccess.Who(false, c.mind(), c.agent(), c.name(), owner, c.player(), false,
                minds.identity(c.mind()), c.describe() + " (" + gate.role(c.agent(), c.player(), c.mind()).id() + ")");
    }

    /**
     * A person's line to the GM's host agent (server thread, just appended at {@code lineSeq}): the one rule that claims
     * it takes it ({@code Rules#take}: a claiming rule, else the owner's default route to the person's companion mind,
     * whose turn then acts as them, P1). Nobody: the person is told, in their
     * language, that nobody is listening and why (never silent). Not for a GM bot's lines. {@code then}: told who took it, at
     * once unless the rule that claims it first waits for a player's name.
     */
    public void heard(net.minecraft.server.level.ServerPlayer player, JsonObject d, long lineSeq, String ticket, String via,
                      java.util.function.Consumer<ua.zentix.almighty.rules.Rules.Taken> then) {
        String text = d.get("text") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : "";
        String name = Mc.name(player.getGameProfile());
        JsonObject event = streams.get(lineSeq);
        ua.zentix.almighty.rules.Rules.Line line = new ua.zentix.almighty.rules.Rules.Line(player.getUUID(), name, lineSeq, ticket, text, via, d);
        java.util.function.Consumer<ua.zentix.almighty.rules.Rules.Taken> told = taken -> {
            if (taken.rule() == null) {
                status.end(player.getUUID(), true);
                inbox.noticeAlways(player, "almighty.gm.nobody." + taken.nobody());
                LOG.info("Almighty: nobody took {}'s line ({}{})", name, taken.nobody(), taken.error() != null ? ": " + taken.error() : "");
            } else if (taken.delivery() == null) {
                status.end(player.getUUID(), true);
            }
            then.accept(taken);
        };
        if (event == null) told.accept(new ua.zentix.almighty.rules.Rules.Taken(null, null, null, "error", "the line is gone"));
        else rules.take("player/" + name, event, line, told);
    }

    /** The key of the line counting kept lines left out at a join ({@code args}: how many). */
    public static final String KEPT_CUT = "almighty.request.kept_cut";

    /**
     * G69, G75: a server notice for a player who is offline now (a drop's {@code key}, a receipt's {@code key} and
     * {@code args}): kept on their {@code to/<p>} stream (C3), shown at their next join ({@link #showKept}).
     */
    public void keep(java.util.UUID player, JsonObject notice) {
        com.mojang.authlib.GameProfile known = knownPlayer(null, player);
        String name = known != null ? Mc.name(known) : null;
        JsonObject e = typed("notice", notice);
        if (name != null) e.addProperty("player", name);
        e.addProperty("uuid", player.toString());
        e.addProperty("kept", true);
        // What fills a notice in (a receipt's summary) is not the server's own.
        if (e.has("args")) ua.zentix.almighty.stream.Words.by(e, java.util.List.of(Gate.Actor.FLOOR));
        streams.append("to/" + (name != null ? name : player.toString()), ua.zentix.almighty.stream.Streams.Source.SERVER, e);
    }

    /**
     * A player this server has seen, by name or by id (the other null): the newest kept {@code game/join}, else the
     * game's name resolver when the player it names has data in this world. The resolver alone is not proof: on a
     * real server it looks an unknown name up (or makes an offline profile for it), and GameTest's 26.x resolver
     * answers every name. Null for someone never seen.
     */
    public com.mojang.authlib.GameProfile knownPlayer(String name, java.util.UUID id) {
        com.mojang.authlib.GameProfile joined = joined(name, id);
        // Beside a login mod the name cache holds whoever came last under a name, logged in or not: no proof of anybody.
        if (joined != null || name != null && LOGIN_MOD.getAsBoolean()) return joined;
        com.mojang.authlib.GameProfile cached = null;
        if (name != null) cached = Mc.cachedProfile(server, name);
        else {
            String n = Mc.cachedName(server, id);
            if (n != null) cached = new com.mojang.authlib.GameProfile(id, n);
        }
        return cached != null && hasPlayerData(Mc.id(cached)) ? cached : null;
    }

    private static final java.util.function.BooleanSupplier LOGIN_MOD =
            () -> ua.zentix.almighty.policy.Logins.check() != ua.zentix.almighty.policy.Logins.Check.NONE;

    /**
     * Whom {@code text}, a name or a UUID, means where somebody is given a right by it: online, or known from before; null
     * when that is nobody, or beside a login mod more than one. Server thread.
     */
    public com.mojang.authlib.GameProfile person(String text) {
        java.util.UUID id = ua.zentix.almighty.platform.Uuids.parse(text);
        if (id != null) {
            com.mojang.authlib.GameProfile known = knownPlayer(null, id);
            return known != null ? known : new com.mojang.authlib.GameProfile(id, text);
        }
        if (LOGIN_MOD.getAsBoolean()) return joined(text, null);
        var online = Mc.playerByName(server, text);
        return online != null ? online.getGameProfile() : Mc.cachedProfile(server, text);
    }

    /** Whether a name reads as that of somebody who plays here, in any case: nobody else speaks under it. */
    public boolean taken(String name) {
        for (var p : server.getPlayerList().getPlayers()) if (Mc.name(p.getGameProfile()).equalsIgnoreCase(name)) return true;
        for (JsonObject j : streams.stream("game/join", 0)) if (name.equalsIgnoreCase(ua.zentix.almighty.platform.JsonFields.string(j, "player"))) return true;
        return knownPlayer(name, null) != null;
    }

    /** What to answer when {@link #person} finds nobody. */
    public String nobody(String text) {
        return "No player " + text + " (they must have joined this server"
                + (LOGIN_MOD.getAsBoolean() ? " and logged in; the name counts letter for letter, and one that two players have needs a UUID)" : ")");
    }

    /**
     * The one player of exactly this name who has logged in here, as far as the server and the kept {@code game/join} events know: beside a
     * login mod {@code Ann} and {@code ann} are two people, and even {@code Ann} may be two (a licence and a password).
     */
    private com.mojang.authlib.GameProfile only(String name) {
        java.util.Set<java.util.UUID> ids = new java.util.HashSet<>(Nodes.seenAs(name));
        for (JsonObject j : streams.stream("game/join", 0)) {
            java.util.UUID u = ua.zentix.almighty.platform.Uuids.parse(ua.zentix.almighty.platform.JsonFields.string(j, "uuid"));
            if (u != null && name.equals(ua.zentix.almighty.platform.JsonFields.string(j, "player"))) ids.add(u);
        }
        ids.remove(ua.zentix.almighty.bot.Bots.uuid(name));
        return ids.size() == 1 ? new com.mojang.authlib.GameProfile(ids.iterator().next(), name) : null;
    }

    /** The newest kept {@code game/join} of a player by name or by id (the other null), or null. Any thread. */
    private com.mojang.authlib.GameProfile joined(String name, java.util.UUID id) {
        if (name != null && LOGIN_MOD.getAsBoolean()) return only(name);
        List<JsonObject> joins = streams.stream("game/join", 0);
        for (int i = joins.size() - 1; i >= 0; i--) {
            JsonObject j = joins.get(i);
            String n = ua.zentix.almighty.platform.JsonFields.string(j, "player");
            String u = ua.zentix.almighty.platform.JsonFields.string(j, "uuid");
            if (n == null || u == null) continue;
            if (name != null ? n.equalsIgnoreCase(name) : u.equals(id.toString())) return new com.mojang.authlib.GameProfile(java.util.UUID.fromString(u), n);
        }
        return null;
    }

    /** Whether this world keeps data for the player (vanilla writes it at every leave and save). */
    private boolean hasPlayerData(java.util.UUID id) {
        return java.nio.file.Files.exists(server.getWorldPath(net.minecraft.world.level.storage.LevelResource.PLAYER_DATA_DIR)
                .resolve(id + ".dat"));
    }

    /**
     * A player joined (G69, G75, G87): what reached them while offline, kept on their {@code to/<p>} stream since the
     * last join that showed kept lines, is shown now: the newest {@code streams.kept_lines}, the first of them counting
     * what was left out (G132: nothing goes silently). The agents' lines in their own shape, never under the server's
     * marker (review of #495); the server's notices as the server's. What was shown is recorded on the same stream.
     * Server thread.
     */
    public void showKept(net.minecraft.server.level.ServerPlayer p) {
        String name = Mc.name(p.getGameProfile());
        // A notice for a player whose name the server never saw is on to/<uuid> (keep): read with the name's, by seq.
        List<JsonObject> events = new java.util.ArrayList<>(streams.stream("to/" + name, 0));
        events.addAll(streams.stream("to/" + p.getUUID(), 0));
        events.sort(java.util.Comparator.comparingLong(e -> e.get("seq").getAsLong()));
        List<JsonObject> kept = new java.util.ArrayList<>();
        for (JsonObject e : events) {
            // Two people may have one name (a login mod lets a password player use a licensed account's): each reads their own.
            String whose = ua.zentix.almighty.platform.JsonFields.string(e, "uuid");
            if (whose != null && !whose.equals(p.getUUID().toString())) continue;
            if ("shown_at_join".equals(ua.zentix.almighty.platform.JsonFields.string(e, "type"))) kept.clear();
            else if (e.get("kept") instanceof com.google.gson.JsonPrimitive k && k.isBoolean() && k.getAsBoolean()) kept.add(e);
        }
        if (kept.isEmpty()) return;
        String lang = ua.zentix.almighty.feed.GmMessages.language(p);
        int max = GmConfig.KEPT_LINES.get();
        if (kept.size() > max) {
            int cut = kept.size() - (max - 1);
            kept = kept.subList(cut, kept.size());
            p.sendSystemMessage(ua.zentix.almighty.policy.Prompts.line(KEPT_CUT, lang, String.valueOf(cut)));
        }
        com.google.gson.JsonArray seqs = new com.google.gson.JsonArray();
        for (JsonObject line : kept) {
            seqs.add(line.get("seq"));
            if (!line.has("key")) {
                String as = ua.zentix.almighty.platform.JsonFields.string(line, "as");
                p.sendSystemMessage(ua.zentix.almighty.act.Chat.whisper(net.minecraft.network.chat.Component.literal(
                        ua.zentix.almighty.platform.PlainText.fit(ua.zentix.almighty.platform.JsonFields.string(line, "text", ""))), lang,
                        ua.zentix.almighty.platform.JsonFields.string(line, "speaker", GmConfig.name()), as));
                continue;
            }
            String key = line.get("key").getAsString();
            Object[] args = new Object[line.has("args") ? line.getAsJsonArray("args").size() : 0];
            for (int i = 0; i < args.length; i++) args[i] = line.getAsJsonArray("args").get(i).getAsString();
            p.sendSystemMessage(ua.zentix.almighty.policy.Prompts.line(key, lang, args));
        }
        JsonObject shown = new JsonObject();
        shown.addProperty("type", "shown_at_join");
        shown.addProperty("player", name);
        shown.addProperty("uuid", p.getUUID().toString());
        shown.add("seqs", seqs);
        streams.append("to/" + name, ua.zentix.almighty.stream.Streams.Source.SERVER, shown);
    }

    /**
     * Whose authority a call carries (P1), for a note it writes to a mind: a mind's call, whose request it serves and the mind's owner; an
     * agent's, the person its ticket names, else the agent at its floor; an in-process call, nobody (the receiving mind's
     * owner).
     */
    public java.util.List<Gate.Actor> actors(ua.zentix.almighty.bridge.Caller c) {
        // A writer's limits travel with its words (P1): its opener agent and drops for a mind, its own agent otherwise.
        if (c.mind() != null) {
            ua.zentix.almighty.mind.Minds.Caps caps = minds.caps(c.mind());
            java.util.List<Gate.Actor> out = new java.util.ArrayList<>();
            java.util.List<Gate.Actor> by = new java.util.ArrayList<>(c.acts() != null ? c.acts() : minds.acting(c.mind()));
            if (caps != null && (by.isEmpty() || caps.owner().person() != null && !by.contains(caps.owner()))) by.addFirst(caps.owner());
            for (Gate.Actor a : by) out.add(caps == null ? a : a.through(caps.capAgent(), caps.drop()));
            return out;
        }
        if (c.agent() == null) return java.util.List.of();
        Gate.Actor a = c.requester() == null ? Gate.Actor.FLOOR : new Gate.Actor(c.requester(), nameOf(c.requester()));
        return java.util.List.of(a.through(c.name(), null));
    }

    /** The ticket of the button click a call runs for ({@code ChatActions}), or null. */
    private String click(ua.zentix.almighty.bridge.Caller caller, JsonObject params) {
        String given = params.get("for") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : null;
        return tickets.isOwnBy(given, caller.mind()) ? given : null;
    }

    /**
     * The ticket of the request a call serves: a click's own; else an agent's {@code for}, or for a mind its principal's
     * newest handed line (P1: a key for receipts and the "on it" line, never the call's rights).
     */
    private String ticket(ua.zentix.almighty.bridge.Caller caller, JsonObject params) {
        String click = click(caller, params);
        if (click != null) return click;
        if (caller.mind() != null) return minds.lineTicket(caller.mind(), caller.requester());
        return params.get("for") instanceof com.google.gson.JsonPrimitive t ? t.getAsString() : null;
    }

    /** A person's name for what people read (an actor, a notice): online or seen since start, else the newest join, else the profile cache, else the id. */
    public String nameOf(java.util.UUID id) {
        // The snapshots first: callers run on the bridge threads too, which never read the server's lists.
        String seen = ua.zentix.almighty.policy.Nodes.nameOf(id);
        if (seen != null) return seen;
        com.mojang.authlib.GameProfile known = knownPlayer(null, id);
        if (known != null) return Mc.name(known);
        String cached = Mc.cachedName(server, id);
        return cached != null ? cached : id.toString();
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
        ua.zentix.almighty.policy.Logins.start(server);
        gm.rules.load();
        // The owner's rules as files (the default route of people's lines among them), the mod's, datapacks', then config's.
        gm.rules.files(server.getResourceManager(), gm.rulesDir, System.currentTimeMillis());
        // C3: the server stream says the world is up again, and since when it was down (the newest event before now).
        JsonObject up = new JsonObject();
        long down = gm.streams.lastTime();
        if (down > 0) up.addProperty("down_since", down);
        gm.streams.append("server", ua.zentix.almighty.stream.Streams.Source.SERVER, typed("start", up));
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
                // C1: a mind's token is the host agent acting as that mind.
                gm.bridge.minds(new Bridge.MindTokens() {
                    @Override
                    public String mind(String authorization) {
                        return gm.minds.authenticate(authorization);
                    }

                    @Override
                    public String hostAgent() {
                        return gm.minds.hostAgent();
                    }
                });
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

    /**
     * Tick end: bots (where the server ticks player connections), world calls and jobs within one shared budget
     * ({@link Ticks#runGmWork}), then chunk expiry and release, and the rest of the GM's per-tick work.
     */
    void tickEnd() {
        ticks.serverWorkEnded();
        bots.tick();
        // The gate reads the last profile read (bridge threads): keep it within 5 s of world.toml and /reload.
        if (server.getTickCount() % 100 == 0) profile();
        ticks.runGmWork(jobs);
        scriptWorkers.tick();
        areas.tick(server.getTickCount());
        // Before the rules: a join they greet on is one whose login is done.
        ua.zentix.almighty.policy.Logins.tick(server, ua.zentix.almighty.feed.FeedListeners::arrived);
        // Rules on streams (the events appended since the last tick), times and tick counts (gm-sessions WP4).
        rules.tick();
        clients.tick();
        closeRuleChanges(false);
        // The owner's journal bounds, read again as the config file changes (E3.7).
        if (server.getTickCount() % 20 == 0) journal.limits(journalBytes(), journalAge());
        journal.flush();
        inbox.tick(server.getTickCount());
        if (server.getTickCount() % 20 == 0) {
            // A mind past its end time closes; its scope's work stops with it.
            for (String m : minds.expired()) {
                if (minds.close(m, "its time ran out (ttl_hours)") && scopes.exists("mind:" + m)) {
                    try {
                        scopes.stop("mind:" + m, null, "ttl", false);
                    } catch (RpcException e) {
                        LOG.warn("Almighty: stopping the scope of mind {}: {}", m, e.getMessage());
                    }
                }
            }
        }
        status.tick(server.getTickCount(), jobs.active());
        // Settled global changes answer before receipts are due (VISION V22).
        consistency.tick();
        receiptSender.tick();
        decisions.tick(server.getTickCount());
        if (server.getTickCount() % 20 == 0) {
            clients.recheck();
            lifted.tick(this, ua.zentix.almighty.policy.Logins.players(server));
            Nodes.refresh(server);
            ua.zentix.almighty.policy.rights.MethodDefaults.refresh(server.getResourceManager(), rightsDir, System.currentTimeMillis());
            rules.files(server.getResourceManager(), rulesDir, System.currentTimeMillis());
        }
        if (server.getTickCount() % 72_000 == 0) usage.prune();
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
        if (bridge != null) bridge.stop();
        bridge = null;
        ticks.runQueued();
        bots.stop();
        rules.stop();
        jobs.cancelAll();
        searches.stop();
        ua.zentix.almighty.ui.UiChannel.programs(null);
        clients.stop();
        scriptWorkers.stopAll();
        status.stop();
        closeRuleChanges(true);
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

    /** The bridge's lanes at the owner's sizes ({@code [bridge]} in almighty-common.toml, E8.5). */
    static ua.zentix.almighty.bridge.Lanes lanes() {
        java.util.Map<ua.zentix.almighty.bridge.Lanes.Lane, ua.zentix.almighty.bridge.Lanes.Size> sizes =
                new java.util.EnumMap<>(ua.zentix.almighty.bridge.Lanes.Lane.class);
        sizes.put(ua.zentix.almighty.bridge.Lanes.Lane.CALL, new ua.zentix.almighty.bridge.Lanes.Size(GmConfig.BRIDGE_CALL_THREADS.get(), GmConfig.BRIDGE_CALL_QUEUE.get()));
        sizes.put(ua.zentix.almighty.bridge.Lanes.Lane.WAIT, new ua.zentix.almighty.bridge.Lanes.Size(GmConfig.BRIDGE_WAIT_THREADS.get(), GmConfig.BRIDGE_WAIT_QUEUE.get()));
        sizes.put(ua.zentix.almighty.bridge.Lanes.Lane.POLL, new ua.zentix.almighty.bridge.Lanes.Size(GmConfig.BRIDGE_POLL_THREADS.get(), GmConfig.BRIDGE_POLL_QUEUE.get()));
        return Api.LANES.sized(sizes);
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

    /**
     * A grant's file was written, undone or purged (WP8): the gate reads the grants again at once, the grantor reads
     * the server's own words of what they allowed (never the button's label), and a grant gone tells the leave
     * listeners (claims on their lines for it end, WP4).
     */
    private void granted(String path) {
        // What the gate knew before this change (the store's write already marked the grants stale; reading them
        // through at() would read the change itself, and a grant removed would never tell its leave listeners).
        var before = grants.cached(path);
        grants.reload();
        var after = grants.at(path);
        server.execute(() -> {
            if (after != null && after.live(System.currentTimeMillis())) {
                // A new join (no live lines grant before): the claims it covers hear the person again, though they left
                // before. A renewal or rewrite of a live grant never overrides their own take-back (/gm who release).
                long now = System.currentTimeMillis();
                boolean had = before != null && before.live(now) && before.kinds().contains(ua.zentix.almighty.policy.Grants.LINES);
                if (!had && after.kinds().contains(ua.zentix.almighty.policy.Grants.LINES)) {
                    rules.joined(after.grantorId(), after.grantor(), c -> after.reaches(ua.zentix.almighty.policy.Grants.LINES,
                            ua.zentix.almighty.policy.Grants.acting(c.mind(), c.scope(), minds::scope)) && after.sameMind(minds::openedAt));
                }
                var p = ua.zentix.almighty.policy.Logins.player(server, after.grantorId());
                if (p == null) return;
                String lang = ua.zentix.almighty.feed.GmMessages.language(p);
                net.minecraft.network.chat.MutableComponent what = net.minecraft.network.chat.Component.empty();
                boolean first = true;
                for (String k : after.kinds()) {
                    if (k.equals(ua.zentix.almighty.policy.Grants.LINES)) continue;
                    if (!first) what.append(", ");
                    first = false;
                    what.append(ua.zentix.almighty.feed.GmMessages.get("almighty.consent.kind." + k, lang));
                }
                net.minecraft.network.chat.MutableComponent where = (after.zone() != null && !first
                        ? ua.zentix.almighty.feed.GmMessages.get("almighty.consent.zone", lang, after.zone())
                        : net.minecraft.network.chat.Component.empty()).copy();
                // A zone bounds the effect kinds only: the lines, heard wherever the person is, come after it.
                if (after.kinds().contains(ua.zentix.almighty.policy.Grants.LINES)) {
                    where.append(first ? "" : ", ").append(ua.zentix.almighty.feed.GmMessages.get("almighty.consent.kind.lines", lang));
                }
                java.time.ZonedDateTime end = java.time.Instant.ofEpochMilli(after.until()).atZone(policies.current().timezone());
                String until = end.toLocalDate().equals(java.time.LocalDate.now(end.getZone()))
                        ? end.toLocalTime().withSecond(0).withNano(0).toString() : end.toLocalDateTime().withSecond(0).withNano(0).toString().replace('T', ' ');
                String grantee = ua.zentix.almighty.policy.Grants.shortName(after.grantee());
                p.sendSystemMessage(ua.zentix.almighty.feed.GmMessages.get("almighty.consent.given", lang, grantee, what, where, until, grantee)
                        .copy().withStyle(net.minecraft.ChatFormatting.GRAY));
            } else if (before != null) {
                grants.left(before.grantorId(), before.grantor(), before.grantee());
            }
        });
    }

    public ua.zentix.almighty.script.ScriptWorkers scriptWorkers() {
        return scriptWorkers;
    }

    public Jobs jobs() {
        return jobs;
    }

    /** The ownership tree (gm-sessions C2). */
    public ua.zentix.almighty.scope.Scopes scopes() {
        return scopes;
    }

    /**
     * What touches {@code person} now, carried on each of their lines handed to mind {@code to} (gm-sessions WP4,
     * {@link ua.zentix.almighty.mind.Touching}): the claiming rules on their lines (not the owner's default route), the
     * live scopes serving them and those their live grants reach. Server thread.
     */
    public com.google.gson.JsonArray touching(java.util.UUID person, String name, String to) {
        List<ua.zentix.almighty.mind.Touching.Claim> claims = new java.util.ArrayList<>();
        for (String[] c : rules.claiming(person, name)) {
            if (c[4].isEmpty()) claims.add(new ua.zentix.almighty.mind.Touching.Claim(c[0], c[5].isEmpty() ? null : c[5], Integer.parseInt(c[3])));
        }
        List<ua.zentix.almighty.mind.Touching.ScopeAt> at = new java.util.ArrayList<>();
        java.util.function.Consumer<String> add = path -> {
            String p = scopes.opened(path);
            at.add(new ua.zentix.almighty.mind.Touching.ScopeAt(p, scopes.paused(p)));
        };
        scopes.serving(person).forEach(add);
        if (grants != null) {
            for (ua.zentix.almighty.policy.Grants.Grant g : grants.of(person)) {
                if (scopes.exists(g.grantee()) && !scopes.isStopped(g.grantee())) add.accept(g.grantee());
            }
        }
        return ua.zentix.almighty.mind.Touching.of(claims, at, to);
    }

    /**
     * Where the person of a line stands and what is under their crosshair as it goes to mind {@code to} ({@code dimension},
     * {@code x}, {@code y}, {@code z}, {@code looking_at} as {@code status {player}} shows it, an entity with the
     * {@code scope} that made it when there is one); null when that mind may not look at them (its drops included), as its
     * own call would be refused; another player there needs observe.players, as in {@code see}. Server thread, in the tick the line came.
     */
    public JsonObject place(ua.zentix.almighty.rules.Rules.Line line, String to) {
        if (!gate.holds(minds.hostAgent(), line.person(), ua.zentix.almighty.policy.Node.OBSERVE_SELF, to)) return null;
        JsonObject out = new JsonObject();
        for (String k : new String[]{"dimension", "x", "y", "z"}) if (line.where().has(k)) out.add(k, line.where().get(k));
        net.minecraft.server.level.ServerPlayer p = ua.zentix.almighty.policy.Logins.player(server, line.person());
        net.minecraft.world.phys.HitResult hit = p == null ? null : ua.zentix.almighty.world.Observe.crosshair(p,
                gate.holds(minds.hostAgent(), line.person(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS, to));
        if (hit == null) return out;
        JsonObject look = ua.zentix.almighty.world.Observe.lookingAt(p, hit);
        // Whose work it is is a look at the world (changes, scope list), a right of its own.
        if (hit instanceof net.minecraft.world.phys.EntityHitResult e
                && gate.holds(minds.hostAgent(), line.person(), ua.zentix.almighty.policy.Node.OBSERVE_WORLD, to)) {
            String scope = scopeOf(e.getEntity());
            if (scope != null) look.addProperty("scope", scope);
        }
        out.add("looking_at", look);
        return out;
    }

    /** The scope whose work made this entity (a bot's own, or that of the change that summoned it), or null: none, or gone. */
    private String scopeOf(net.minecraft.world.entity.Entity e) {
        ua.zentix.almighty.bot.Bot bot = e instanceof net.minecraft.server.level.ServerPlayer p ? bots.of(p) : null;
        JsonObject change = bot != null ? null : journal.describe(ua.zentix.almighty.audit.Journal.changeOf(e));
        String path = bot != null ? bot.scope : change == null ? null : ua.zentix.almighty.platform.JsonFields.string(change, "scope");
        return path != null && scopes.exists(path) ? scopes.opened(path) : null;
    }

    public Areas areas() {
        return areas;
    }

    public ua.zentix.almighty.world.ForcedChunks forced() {
        return forced;
    }

    /** Work held for lost rights (06.12 P1): rules and builds whose principal no longer holds what they need. */
    public ua.zentix.almighty.scope.Held held() {
        return held;
    }

    /**
     * {@code /gm adopt} (06.12 P1): the held work in {@code path} and below acts as {@code person} from now on, each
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

    public ua.zentix.almighty.audit.HistoryUndo historyUndo() {
        return historyUndo;
    }

    public ua.zentix.almighty.world.WorldHistory history() {
        return history;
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
                c.player() == null || ua.zentix.almighty.policy.Identity.verified(c.player()), c.agent(), policies.current().ceiling(c.agent()), 0,
                java.util.Set.of(), java.util.List.of(), c.mind());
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

    /** G130: the lifted rows each online player was told; new ones are told as they are lifted. */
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
     * A new world starts with the server's choice; on a server without one it starts on the template its facts suggest with setup
     * open (F16): the agent asks the owner for two sentences, and without an answer the template stays. A single-player
     * world gets the singleplayer profile, setup done, and its host is the owner. GameTest writes its own profile.
     */
    void setupFresh() {
        boolean integrated = !server.isDedicatedServer();
        if (!(server instanceof net.minecraft.gametest.framework.GameTestServer)) {
            String profile = ua.zentix.almighty.policy.Setup.suggest(integrated, server.getDefaultGameType() == net.minecraft.world.level.GameType.CREATIVE,
                    server.getMaxPlayers(), server.getPlayerList().isUsingWhitelist());
            profiles.suggested(profile);
            try {
                if (profiles.fresh()) {
                    ua.zentix.almighty.policy.Setup.write(profiles.worldToml(), new ua.zentix.almighty.policy.Setup.World(profile, !integrated, false));
                }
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
        out.addProperty("hint", "Setup not done: read file {action: \"read\", path: \"notes/almighty/setup.md\"}, then ask the owner once to tell you in two sentences "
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
            if (profiles.world().lanAsked()) return;
            try {
                // Into this world's own file as it is: marking the question chooses no profile for it.
                ua.zentix.almighty.policy.Setup.World own = ua.zentix.almighty.policy.Setup.world(profiles.worldToml());
                ua.zentix.almighty.policy.Setup.write(profiles.worldToml(), new ua.zentix.almighty.policy.Setup.World(own.profile(), own.setupPending(), true));
            } catch (java.io.IOException | ua.zentix.almighty.policy.Profiles.Invalid e) {
                LOG.warn("Almighty: could not write world.toml: {}", e.getMessage());
                return;
            }
        }
        net.minecraft.server.level.ServerPlayer hostPlayer = ua.zentix.almighty.policy.Logins.player(server, host);
        JsonObject e = new JsonObject();
        e.addProperty("kind", "lan_guest");
        e.addProperty("host", hostPlayer == null ? host.toString() : ua.zentix.almighty.platform.Mc.name(hostPlayer.getGameProfile()));
        e.addProperty("guest", ua.zentix.almighty.platform.Mc.name(guest.getGameProfile()));
        e.addProperty("ask", "Ask the host once, in one short line, whether friends may do everything here; on yes, propose the "
                + (server.getDefaultGameType() == net.minecraft.world.level.GameType.CREATIVE ? "creative-friends" : "survival-friends")
                + " profile for this world (file write world/world.toml) with their ticket (they apply it with a click); on no, survival-friends.");
        streams.append("system", ua.zentix.almighty.stream.Streams.Source.SERVER, typed("setup", e));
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

    /** G13: whether a call is the owner's own work (its rights are the owner's), so holds never stop it. */
    private boolean ownersWork(ua.zentix.almighty.bridge.Caller caller, JsonObject params) {
        try {
            return gate.rights(caller, params).owner();
        } catch (RpcException | RuntimeException e) {
            return false;
        }
    }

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
        String key = (c.agent() == null ? "" : c.agent()) + "/" + (c.player() == null ? "" : c.player()) + "/" + rule
                + "/" + (c.scope() == null ? "" : c.scope());
        Journal.Change open = ruleChanges.get(key);
        if (open != null) return open;
        // In the rule's scope: what its fires make (jobs, bots driven, buttons) joins it, and scope undo finds its writes.
        long seq = scopes.seq();
        Journal.Change change = journal.begin(c.agent() == null ? ua.zentix.almighty.bridge.Caller.INTERNAL.name() : c.agent(),
                "rule " + rule, c.player(), c.scope());
        change.scopeSeq = seq;
        change.fires = true;
        // G13: a rule's commands meet other requests' holds (its creator owns what it writes); the owner's rules pass.
        change.guarded = c.agent() != null && !ruleActions.owner(c);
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

    /** Close the open rule changes acting in a scope {@code in} accepts (its stop: scope undo reverts them at once). */
    public void closeRuleChanges(java.util.function.Predicate<String> in) {
        for (var it = ruleChanges.entrySet().iterator(); it.hasNext(); ) {
            var entry = it.next();
            if (!in.test(entry.getValue().scope)) continue;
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
     * then the same scope stop for each of its roots (every agent's: all but the owner's own, {@code agent:internal}):
     * its rules, jobs, bots and programs, prepared areas and buttons go in this tick, and the jobs' changes close so
     * {@code /almighty undo} can revert them. {@code resume} lifts the pause only. Server thread.
     */
    public JsonObject stop(String agent) {
        JsonObject out = new JsonObject();
        // G84: a server stop still counting down is the GM's work too: the owner's stop calls it off.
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
        return mcp;
    }

    /** The running bridge; null on integrated servers, in GameTest or when disabled. */
    public Bridge bridge() {
        return bridge;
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
            // A call already in flight when its scope was stopped does nothing more there (the fence, gm-sessions C2).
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
                    // A script's call (P2): its server-thread time per tick, which the GM budget bounds.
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
