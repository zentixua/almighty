package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.brigadier.exceptions.CommandSyntaxException;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.arguments.blocks.BlockInput;
import net.minecraft.commands.arguments.blocks.BlockStateParser;
import net.minecraft.core.HolderLookup;
import net.minecraft.core.registries.Registries;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.phys.Vec3;
import org.slf4j.Logger;
import ua.zentix.almighty.act.Chat;
import ua.zentix.almighty.act.CommandRunner;
import ua.zentix.almighty.act.CommandVolume;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.bot.Eye;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.building.BuildPlan;
import ua.zentix.almighty.knowledge.Knowledge;
import ua.zentix.almighty.knowledge.Notes;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.rules.Rules;
import ua.zentix.almighty.script.Json;
import ua.zentix.almighty.script.ScriptApi;
import ua.zentix.almighty.script.Scripts;
import ua.zentix.almighty.view.BlockText;
import ua.zentix.almighty.view.EyeView;
import ua.zentix.almighty.view.LookView;
import ua.zentix.almighty.view.MapView;
import ua.zentix.almighty.view.View;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.Observe;
import ua.zentix.almighty.world.PrepareJob;
import ua.zentix.almighty.world.Ships;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Bridge methods. Parameters are parsed on the bridge thread; the world is read and changed on the server thread
 * ({@link GmServer#onMain}) or by a job within the tick budget. Methods with {@code wait} wait up to that many seconds
 * for job completion, then return its current description; continue with {@code job}.
 */
public final class Api {
    static final int MAX_WAIT = 50;
    /** How many ticks a build waits for its chunks to load: 2 minutes at 20 ticks per second. */
    static final long CHUNK_WAIT_TICKS = 2400;
    /** The longest one-shot script: the server thread is blocked for that duration. */
    static final int MAX_SCRIPT_MS = 10_000;

    /**
     * A request's rights name the world's profile beside the preset (G45, live proof: a GM read "preset: friends" in the
     * rights as the profile and told the owner the world was on the friends profile while it was on public). The
     * profile decides what commands may do; the preset is the agents' trust floor.
     */
    private static JsonObject withProfile(GmServer gm, JsonObject rights) {
        // The cached profile (a volatile, never null): take runs on a bridge thread, and gm.profile() refreshes on the server thread.
        rights.addProperty("profile", gm.profiles().active().name());
        return rights;
    }
    private static final Logger LOG = LogUtils.getLogger();
    /**
     * Which bridge pool serves a method ({@link ua.zentix.almighty.bridge.Lanes}): parked polls (the feed, a worker
     * waiting for a request) apart from the methods that may wait for a job, a player's answer or a web page, both
     * apart from ordinary calls.
     */
    public static final ua.zentix.almighty.bridge.Lanes LANES = new ua.zentix.almighty.bridge.Lanes(java.util.Set.of("events", "requests.take"),
            java.util.Set.of("job", "build", "undo", "area.prepare", "map", "look", "see", "bot.act", "bot.spawn", "pending", "web.read"));

    /**
     * A standing feed poll: {@code events} with a {@code wait} above 0 from a reader that has every event, so it parks
     * until the feed moves. Not counted against the call rate (VISION V21, E1: a standing poll returns whenever the feed
     * moves, and counted polls alone used up a token's minute); it holds a poll thread, never the server thread, and
     * that pool's size bounds how many stand. A poll that would return at once (no, stale or old {@code after}) is
     * counted, so a loop that never advances its cursor still meets the limit; so are {@code job} and {@code pending}
     * waits, which a loop on a finished job would otherwise repeat without bound.
     */
    public static boolean standingPoll(ua.zentix.almighty.feed.Feed feed, String method, JsonObject params) {
        if (!method.equals("events") || params == null) return false;
        JsonElement wait = params.get("wait"), after = params.get("after");
        return wait != null && wait.isJsonPrimitive() && wait.getAsJsonPrimitive().isNumber() && wait.getAsDouble() > 0
                && after != null && after.isJsonPrimitive() && after.getAsJsonPrimitive().isNumber() && feed.caughtUp(after.getAsLong());
    }

    /**
     * {@code keep_private} on {@code say} and {@code requests.done} (ADR-11, E7.6): any harness tells the server its
     * request is a secret or a prank, as {@code memory.keep_private} does. {@code none} or absent: the server's own
     * default (its classifier of the player's words) stands. A flag only rises; rule 0 (a secret request's agreements
     * are never shared) is the memory's. Needs the request's player: a lease, or for. Returns the kind to raise, or
     * null; checked before the call runs, applied by {@link #flagPrivate} once it succeeded.
     */
    static String keepPrivate(ua.zentix.almighty.bridge.Args a, java.util.UUID player) throws RpcException {
        if (!a.has("keep_private")) return null;
        String kind = a.string("keep_private");
        if (kind.equals("none")) return null;
        if (!kind.equals("secret") && !kind.equals("prank")) throw RpcException.badRequest("keep_private: none, secret or prank");
        if (player == null) throw RpcException.badRequest("keep_private: for the request's player, with lease (or for)");
        return kind;
    }

    /**
     * The request a call answers: the open request holding its ticket ({@code for}, which a lease binds to its own
     * request's ticket), else the player's open request with this agent, else their newest one (also a recently closed
     * one: acts finish after done).
     */
    static String requestOf(GmServer gm, ua.zentix.almighty.bridge.Args a, java.util.UUID player) {
        String ticket = a.raw().get("for") instanceof JsonPrimitive f && f.isString() ? f.getAsString() : null;
        String request = ticket == null ? null : gm.requests().holding(ticket);
        if (request == null) request = gm.requests().openFor(player, a.caller().name());
        return request != null ? request : gm.requests().currentFor(player);
    }

    /** Raise {@code request} (and the memory's view of the player's acts) to {@code kind}; returns the request id or null. */
    static String flagPrivate(GmServer gm, java.util.UUID player, String request, String kind) {
        var flags = new ua.zentix.almighty.memory.Privacy.Flags(kind.equals("secret"), kind.equals("prank"));
        if (request != null) gm.requests().flag(request, flags);
        gm.memory().flag(player, request, flags, System.currentTimeMillis());
        return request;
    }

    /** Whether a call has no effects: idempotency keys are ignored for it. {@code notes} with {@code text} writes a note. */
    public static boolean readOnly(String method, JsonObject params) {
        return READ_ONLY.contains(method) || (method.equals("notes") && !params.has("text"))
                || (method.equals("file") && params.has("action") && params.get("action").isJsonPrimitive()
                && java.util.Set.of("list", "read").contains(params.get("action").getAsString()))
                || (method.equals("pack") && params.has("action") && params.get("action").isJsonPrimitive()
                && params.get("action").getAsString().equals("list"));
    }

    /** Methods without effects on the world, whatever their parameters. */
    public static final java.util.Set<String> READ_ONLY = java.util.Set.of(
            "status", "players", "player", "entities", "blocks", "map", "look", "see", "jobs", "job", "areas",
            "bots", "bot", "ships", "rules", "event.types", "events", "audit", "pending", "changes", "web.read",
            // Requests change the queue, not the world: no journal change, no audit line per heartbeat, allowed while paused.
            "requests.take", "requests.heartbeat", "requests.handoff", "requests.done", "requests.limit", "memory.search", "memory.backlog");

    private Api() {}

    public static Map<String, Method> methods(GmServer gm) {
        MinecraftServer server = gm.server();
        Map<String, Method> m = new LinkedHashMap<>();
        m.put("status", a -> {
            // The caller's rights (with for: what that player's request allows); computed here, not on the server thread.
            JsonObject rights = a.caller().agent() == null ? null : gm.gate().describe(a.caller(), a.raw());
            // The house norms (a small file, read here, off the server thread) and the world's profile (F11).
            JsonObject norms = gm.norms().digest();
            // F12: friction per player over the last hour; it names players and what they met, so as the audit (admin).
            JsonObject friction = mayAudit(gm, a) ? gm.inbox().friction().snapshot(3_600_000L) : null;
            JsonObject setup = gm.setup();
            return gm.onMain(() -> {
                JsonObject s = Observe.status(gm).getAsJsonObject();
                if (rights != null) s.add("rights", rights);
                if (friction != null) s.add("friction", friction);
                s.add("norms", norms);
                var profile = gm.profile();
                JsonObject p = new JsonObject();
                p.addProperty("name", profile.name());
                p.addProperty("description", profile.description());
                p.addProperty("source", profile.source());
                if (!gm.profiles().errors().isEmpty()) {
                    com.google.gson.JsonArray errors = new com.google.gson.JsonArray();
                    gm.profiles().errors().forEach(errors::add);
                    p.add("errors", errors);
                }
                s.add("profile", p);
                s.add("style", ua.zentix.almighty.policy.Profiles.styleJson(profile.style()));
                if (setup != null) s.add("setup", setup);
                s.add("requests", gm.requests().describe());
                s.add("memory", gm.memory().describe());
                var voice = ua.zentix.almighty.voice.Voice.of(server);
                if (voice != null) s.add("voice", voice.status());
                // How full the bridge's pools are, and what they refused since start (VISION V21: proven by numbers).
                ua.zentix.almighty.bridge.Bridge bridge = gm.bridge();
                if (bridge != null) s.add("bridge", bridge.saturation());
                return s;
            });
        });
        // Provenance set by the server (plan 5.4): the requester of the call, and confirmed when the owner asked
        // (an in-process call, or a request whose player is an owner), the same origin rule as policy edits.
        m.put("notes", a -> {
            java.util.UUID requester = a.caller().requester();
            boolean confirmed = a.caller().agent() == null;
            if (!confirmed && requester != null) {
                ua.zentix.almighty.policy.Gate.Rights r = gm.gate().rights(a.caller(), a.raw());
                confirmed = r.ticket() != null && r.effective() == ua.zentix.almighty.policy.Role.OWNER;
            }
            return Knowledge.notes(gm, a, new Notes.Author(a.caller().name(), requester == null ? null : requester.toString(), confirmed));
        });
        // F20: a public web page, read on this bridge thread (never the server thread); the page is untrusted data.
        m.put("web.read", a -> CompletableFuture.completedFuture(ua.zentix.almighty.web.WebRead.read(a.string("url"))));
        m.put("players", a -> gm.onMain(() -> Observe.players(server)));
        m.put("player", a -> gm.onMain(() -> Observe.player(server, a)));
        m.put("entities", a -> gm.onMain(() -> Observe.entities(server, a)));
        m.put("command", a -> {
            ua.zentix.almighty.policy.Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            // The settle waits on the server thread's queue: only a call from another thread (the bridge) may wait for it;
            // one on the server thread (GameTest, in-process) answers at once, or a join there would deadlock.
            boolean settles = !server.isSameThread();
            return gm.onMain(() -> {
                java.util.List<String> cmds = ua.zentix.almighty.policy.Confirmations.commands("command", a.raw());
                // E6.1: stop alone runs through the restart wrapper, decided as any command (kind server.restart, the
                // owner's by default); the deny list lets it through only as a call of its own.
                List<String> typed = a.strings("commands");
                if (typed.size() == 1 && ua.zentix.almighty.policy.DenyList.plainStop(typed.get(0))) {
                    // Decided on the fixed line, never on the agent's text (kind server.restart, review of E6.1).
                    if (r != null) gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), List.of("stop"), true);
                    return gm.stopServer();
                }
                // An agent's call is decided by effect here (one path, E1.6); a chat button's own tp too, as the clicker's
                // own request (kind self.move, E0.7).
                if (r != null) {
                    // F5: decided by effect in this task, then run; no question but a map reset's.
                    var decided = gm.effectDecisions().decide(a.caller(), r, "command", a.raw(), cmds, true);
                    gm.effectDecisions().commandZone(a, decided.as(), false);
                    // Box holds and the global lane (VISION V22), as on the path below: claimed before anything is charged.
                    List<String> lines = a.strings("commands");
                    var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, decided.as()), lines,
                            r.effective() == ua.zentix.almighty.policy.Role.OWNER);
                    gm.gate().charge(a.caller().name(), a.caller().requester(), decided.takes(), decided.explosions(), decided.size());
                    return undoable(decided.effects(), commandsRecorded(gm, a, decided.as(), shapes, lines));
                }
                // In-process (the console, the server, GameTest): level 4, nothing decided or charged.
                CommandRunner.As as = gm.effectDecisions().commandAs(null);
                gm.effectDecisions().commandZone(a, as, false);
                // Box holds and the global lane (VISION V22): refuse block edits where another request's work is held,
                // record global settings in the order they ran.
                List<String> lines = a.strings("commands");
                var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, as), lines, true);
                return commandsRecorded(gm, a, as, shapes, lines);
            }).thenCompose(out -> settles ? gm.consistency().settle(a.caller(), out) : CompletableFuture.completedFuture(out));
        });
        m.put("function", a -> {
            if (a.caller().agent() != null && a.has("args") && !a.raw().get("args").isJsonObject()) {
                throw RpcException.badRequest("args: an object of macro values");
            }
            ua.zentix.almighty.policy.Gate.Rights r = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
            boolean settles = !server.isSameThread();
            if (r != null) {
                // Line by line, so each line's global setting reaches the lane (VISION V22) and the result settles.
                return gm.onMain(() -> functionByEffect(gm, a, r))
                        .thenCompose(out -> settles ? gm.consistency().settle(a.caller(), out) : CompletableFuture.completedFuture(out));
            }
            return gm.onMain(() -> {
                // In-process: level 4, the whole function at once.
                CommandRunner.As as = gm.effectDecisions().commandAs(null);
                gm.effectDecisions().commandZone(a, as, true);
                // Box holds (VISION V22): lines whose edit box is known before they run (no macro, no moving execute).
                var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, as), a.strings("lines"), true);
                // E3.2: the global settings its lines change go into its change.
                return gm.consistency().recordAround(shapes, () -> functionRecorded(gm, a, as));
            });
        });
        // E6.6: resource packs on players. add {name, zip_base64 | files, players?: "all" | [names], required?, prompt?},
        // remove {name}, list. The state is a document (packs.json), so undo {change} of the call pops or pushes back.
        m.put("pack", a -> pack(gm, a));
        m.put("pending", a -> gm.decisions().pending(a.caller().name(), a.string("id"), a.integer("wait", 0, 0, MAX_WAIT))
                .thenApply(o -> (JsonElement) o));
        m.put("say", a -> {
            // ADR-11: the harness's own privacy word for the request this line answers (raises the flag, never lowers).
            String kind = keepPrivate(a, a.caller().requester());
            if (kind == null) return gm.onMain(() -> Chat.say(server, a));
            String request = requestOf(gm, a, a.caller().requester());
            // Raised once the line went out: a refused say (an offline player, a bad style) changes nothing.
            return gm.onMain(() -> Chat.say(server, a)).thenApply(r -> {
                flagPrivate(gm, a.caller().requester(), request, kind);
                return r;
            });
        });
        m.put("blocks", a -> gm.onMain(() -> BlockText.read(Dims.level(server, a), a.ints("from", 3), a.ints("to", 3), a.bool("properties", true))));
        m.put("map", a -> {
            // Player markers show where players are: observe.players (rights audit M4), else bots only.
            boolean players = seesPlayers(gm, a, "players on a map");
            return view(gm, a, () -> map(server, a).players(players ? p -> true : p -> gm.bots().of(p) != null));
        });
        m.put("look", a -> view(gm, a, () -> new LookView(Dims.level(server, a), a.ints("from", 3), a.ints("to", 3), LookView.Look.parse(a.string("look")))));
        m.put("build", a -> build(gm, a));
        m.put("file", a -> CompletableFuture.completedFuture(gm.files().call(a)));
        m.put("role", a -> {
            // The name lookup may ask Mojang (an unknown or stale name): here, on the bridge thread, never on the tick.
            com.mojang.authlib.GameProfile looked = ua.zentix.almighty.platform.Mc.cachedProfile(server, a.string("player"));
            return gm.onMain(() -> gm.role(a, looked));
        });
        m.put("grant", a -> gm.onMain(() -> gm.grant(a)));
        m.put("changes", a -> {
            int limit = a.integer("limit", 20, 1, 200);
            if (!a.bool("mine", false)) return CompletableFuture.completedFuture(gm.journal().list(limit));
            // F3+: mine = made for this request's player (with for), else the agent's own changes made unasked.
            java.util.UUID player = a.caller().requester();
            String agent = a.caller().name();
            return CompletableFuture.completedFuture(gm.journal().list(limit, c -> player != null
                    ? ua.zentix.almighty.audit.Journal.madeFor(c, player)
                    : !c.has("requester") && c.has("agent") && c.get("agent").getAsString().equals(agent)));
        });
        m.put("undo", a -> {
            // A journal change (any GM call or job: builds, commands, functions, scripts), conflict-aware.
            if (a.has("change") && a.raw().get("change") instanceof JsonPrimitive latest && latest.isString()
                    && latest.getAsString().equals("latest")) {
                // F3+: the requester's latest change, the one /gm undo would take (same rules after that).
                java.util.UUID player = a.caller().requester();
                if (player == null) throw RpcException.badRequest("change: \"latest\" is the requester's latest change; pass for (their ticket)");
                JsonObject c = gm.journal().latestFor(player);
                if (c == null) throw RpcException.notFound("No change made for this player to undo");
                return gm.undo().revert(c.get("id").getAsLong(), a.caller(), a.raw(), waitSeconds(a));
            }
            if (a.has("change")) return gm.undo().revert(a.longValue("change", 0, 1, Long.MAX_VALUE), a.caller(), a.raw(), waitSeconds(a));
            long id = a.integer("job", 1, Integer.MAX_VALUE);
            // One undo (E3.1): a job's undo is the revert of the journal change it wrote into, with the same rules and
            // rights (another's needs undo.any, a redo the owner: Undo.revert). The answer keeps the job undo's
            // shape: the first revert piece's job description, with undo_of and the reverted change.
            long change;
            try {
                change = gm.<Long>onMain(() -> {
                    Job of = gm.jobs().get(id);
                    if (of != null && !(of instanceof BuildJob)) throw RpcException.notFound("Job #" + id + " is not a build or revert: it changed nothing to undo");
                    long c = of != null ? of.changeId() : gm.jobs().changeOf(id);
                    if (c == 0) throw of == null ? RpcException.notFound("No job #" + id + " is known; undo {change} with the change id from changes")
                            : RpcException.conflict("Job #" + id + " has no journal change (it wrote nothing)");
                    return c;
                }).get(10, java.util.concurrent.TimeUnit.SECONDS);
            } catch (java.util.concurrent.ExecutionException e) {
                return CompletableFuture.failedFuture(e.getCause());
            } catch (java.util.concurrent.TimeoutException e) {
                return CompletableFuture.failedFuture(RpcException.unavailable("The server thread did not answer: try again"));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return CompletableFuture.failedFuture(RpcException.unavailable("Interrupted"));
            }
            final long reverting = change;
            CompletableFuture<JsonElement> reverted;
            try {
                reverted = gm.undo().revert(change, a.caller(), a.raw(), waitSeconds(a));
            } catch (RpcException e) {
                // As the job undo answered: a refusal is a failed future, never a throw from the call.
                return CompletableFuture.failedFuture(e);
            }
            return reverted.thenCompose(el -> {
                JsonObject o = el.getAsJsonObject();
                CompletableFuture<JsonObject> base = o.has("job") ? CompletableFuture.completedFuture(o.getAsJsonObject("job"))
                        : o.getAsJsonArray("jobs").isEmpty() ? CompletableFuture.completedFuture(new JsonObject())
                        : gm.onMain(() -> gm.jobs().get(o.getAsJsonArray("jobs").get(0).getAsLong()).describe());
                return base.thenApply(b -> {
                    JsonObject out = b.deepCopy();
                    out.addProperty("undo_of", id);
                    out.addProperty("reverted_change", reverting);
                    // A wide change reverts in pieces, one after another: every piece's job, so the agent can follow the rest.
                    out.add("jobs", o.getAsJsonArray("jobs"));
                    out.addProperty("positions", o.get("positions").getAsLong());
                    for (String k : new String[] {"entities_undone", "restored", "incomplete", "missing_mod"}) if (o.has(k)) out.add(k, o.get(k));
                    return (JsonElement) out;
                });
            });
        });
        m.put("jobs", a -> gm.onMain(() -> gm.jobs().describe()));
        m.put("job", a -> {
            long id = a.integer("id", 1, Integer.MAX_VALUE);
            int wait = a.integer("wait", 0, 0, MAX_WAIT);
            return gm.onMain(() -> {
                Job job = gm.jobs().get(id);
                if (job == null) throw RpcException.notFound("No job #" + id + " (the history keeps the last 50 jobs)");
                return job;
            }).thenCompose(job -> gm.await(job, wait).thenApplyAsync(result ->
                    job instanceof View view ? view.attach(result.getAsJsonObject()) : result));
        });
        m.put("cancel", a -> {
            long id = a.integer("id", 1, Integer.MAX_VALUE);
            return gm.onMain(() -> {
                Job job = gm.jobs().get(id);
                if (job == null) throw RpcException.notFound("No job #" + id);
                // As undo: the same agent and the same requester (or none); anyone else's needs undo.any (final audit m4).
                if (!job.agent().equals(a.caller().name()) || !java.util.Objects.equals(job.requester(), a.caller().requester())) {
                    gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.UNDO_ANY,
                            "job #" + id + " was made for someone else");
                }
                if (!gm.jobs().cancel(id)) throw RpcException.conflict("Job #" + id + " has already finished: " + job.state().id());
                return job.describe();
            });
        });
        m.put("area.prepare", a -> {
            int[] from = a.ints("from", 2), to = a.ints("to", 2);
            int ttl = a.integer("ttl_seconds", 300, 1, 3600);
            int wait = a.integer("wait", 0, 0, MAX_WAIT);
            // The chunks it loads, full height: an agent_may zone must hold them, a deny zone must not meet them.
            net.minecraft.server.level.ServerLevel al = Dims.level(server, a);
            gm.gate().zone(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.AREA, Dims.id(al),
                    new int[]{Math.min(from[0], to[0]) & ~15, Mc.minBuildHeight(al), Math.min(from[1], to[1]) & ~15},
                    new int[]{(Math.max(from[0], to[0]) & ~15) + 15, Mc.maxBuildHeight(al) - 1, (Math.max(from[1], to[1]) & ~15) + 15});
            return gm.onMain(() -> {
                // Stability audit M5: a loop of area.prepare piled up leases the tick walks.
                int maxAreas = ua.zentix.almighty.policy.Policy.Defaults.live().maxAreasPerAgent();
                if (a.caller().agent() != null && gm.areas().preparedBy(a.caller().name()) >= maxAreas) {
                    throw new RpcException(429, "areas", "Agent " + a.caller().name() + " holds " + maxAreas
                            + " prepared areas: release some (area.release) or let them expire");
                }
                Areas.Lease lease = gm.areas().acquire(Dims.level(server, a), "area", from[0], from[1], to[0], to[1], ttl * 20L);
                lease.owner("area #" + lease.id());
                lease.agent(a.caller().name());
                return lease;
            }).thenCompose(lease -> wait == 0
                    ? gm.onMain(lease::describe)
                    : gm.submit(() -> new PrepareJob(lease), wait).thenCompose(r -> gm.onMain(lease::describe)));
        });
        m.put("area.release", a -> {
            long id = a.integer("id", 1, Integer.MAX_VALUE);
            return gm.onMain(() -> {
                Areas.Lease lease = gm.areas().get(id);
                if (lease == null) throw RpcException.notFound("No area #" + id + " (its time may have run out)");
                // Only areas made with area.prepare (rights audit M7): a build's or a bot's lease ends with them, and
                // releasing it under them would fail the build midway. Another agent's area needs undo.any.
                if (lease.agent() == null) throw RpcException.conflict("#" + id + " is held by " + lease.ownerName() + ": it ends with it (cancel the job)");
                if (!lease.agent().equals(a.caller().name())) {
                    gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.UNDO_ANY, "area #" + id + " prepared by " + lease.agent());
                }
                lease.release();
                JsonObject out = new JsonObject();
                out.addProperty("released", id);
                return out;
            });
        });
        m.put("areas", a -> gm.onMain(() -> gm.areas().describe()));
        m.put("bots", a -> gm.onMain(() -> gm.bots().describe()));
        m.put("bot", a -> {
            String name = a.string("name");
            long after = a.longValue("after", 0, 0, Long.MAX_VALUE);
            java.util.function.Predicate<java.util.UUID> heard = heardBy(gm, a.caller());
            return gm.onMain(() -> gm.bots().get(name).describe(after, heard));
        });
        m.put("bot.spawn", a -> {
            Bots.Spec spec = Bots.Spec.parse(a);
            if (spec.pos() == null && a.raw().has(ua.zentix.almighty.policy.Gate.ZONE_ONLY)) {
                throw new RpcException(403, "policy", "A bot spawned on the agent's own initiative needs pos inside its zone");
            }
            String dim = spec.dimension() == null ? "minecraft:overworld" : spec.dimension().contains(":") ? spec.dimension() : "minecraft:" + spec.dimension();
            int[] at;
            if (spec.pos() != null) {
                at = new int[]{(int) Math.floor(spec.pos()[0]), (int) Math.floor(spec.pos()[1]), (int) Math.floor(spec.pos()[2])};
            } else {
                // Without pos the bot logs in at the world spawn: zones are checked there.
                net.minecraft.server.level.ServerLevel l = spec.dimension() != null ? Dims.level(server, spec.dimension()) : server.overworld();
                net.minecraft.core.BlockPos sp = Mc.spawnPos(l);
                at = new int[]{sp.getX(), sp.getY(), sp.getZ()};
                dim = Dims.id(l);
            }
            gm.gate().zone(a.caller(), a.raw(), gm.gate().nodeOf("bot.spawn", a.raw()), dim, at, at);
            boolean metered = a.caller().agent() != null
                    && gm.gate().rights(a.caller(), a.raw()).effective() != ua.zentix.almighty.policy.Role.OWNER;
            return gm.bots().spawn(metered ? spec.metered(a.caller().name()) : spec).thenApply(o -> o);
        });
        m.put("bot.remove", a -> {
            String name = a.string("name");
            return gm.onMain(() -> {
                Bot bot = gm.bots().mine(gm.bots().get(name), a.caller(), a.raw(), "remove");
                gm.bots().remove(bot, "removed by the game master");
                JsonObject out = new JsonObject();
                out.addProperty("removed", bot.name());
                return out;
            });
        });
        m.put("bot.act", a -> gm.bots().act(a.string("name"), a.array("actions"), a.bool("replace", false), waitSeconds(a), a.raw()));
        m.put("see", a -> see(gm, a));
        m.put("ships", a -> gm.onMain(() -> Ships.describe(server, a)));
        m.put("script", a -> script(gm, a));
        m.put("rule.add", a -> {
            // Bound to its creator (plan 4.12): the requester, or the agent unasked; the owner's rules have no TTL.
            // An admin's one-call approval is never turned into a standing rule bound to that admin.
            ua.zentix.almighty.policy.Confirmations.Pending approving = ua.zentix.almighty.policy.Confirmations.running();
            if (approving != null && approving.kind == ua.zentix.almighty.policy.Confirmations.Kind.ADMIN && a.caller().agent() != null) {
                throw new RpcException(403, "policy", "A rule cannot be made through an admin's approval: rules act for their own creator");
            }
            ua.zentix.almighty.rules.Declarative.Creator creator = creator(gm, a);
            boolean owner = creator.agent() == null || gm.gate().role(creator.agent(), creator.player()) == ua.zentix.almighty.policy.Role.OWNER;
            Rules.Spec spec = Rules.parse(a, creator, owner, System.currentTimeMillis());
            // Event fields in the feed carry players' names and places (final audit M1): below owner, observe.players.
            if (!owner && spec.writesFields()) {
                gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS,
                        "a rule that writes event fields to the feed shows where players are");
            }
            if (!owner && spec.decl() != null) {
                if (spec.decl().cancels() && !ua.zentix.almighty.rules.Declarative.placed(spec.event().type())) {
                    throw new RpcException(403, "policy", spec.event().name() + " has no place in the world: a rule that cancels it everywhere needs the owner");
                }
                if (spec.decl().cancels()) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.BUILD, "a rule that cancels acts where its creator may build");
                if (spec.decl().saysToAll(creator)) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.SPEAK_ALL, "a rule that speaks to anyone but its creator");
                for (ua.zentix.almighty.rules.Declarative.Action s : spec.decl().actions("say")) {
                    if (ua.zentix.almighty.policy.Forgery.prefix(s.text())) {
                        throw new RpcException(403, "policy", "Rule text may not carry " + ua.zentix.almighty.act.Chat.RESERVED);
                    }
                }
                if (spec.decl().commands()) {
                    // The same checks a command call gets below owner, on the template (fields fill only plain names and
                    // numbers): the forgery guard and the decision by effect, on the server thread (decideRuleTemplates).
                    gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.COMMAND, "a rule that runs commands");
                }
            }
            ua.zentix.almighty.rules.Declarative.Creator mine = creator;
            boolean admin = owner || gm.gate().role(creator.agent(), creator.player()).atLeast(ua.zentix.almighty.policy.Role.ADMIN);
            java.util.List<String> templates = new java.util.ArrayList<>();
            if (spec.decl() != null && !owner) for (ua.zentix.almighty.rules.Declarative.Action c : spec.decl().actions("command")) templates.add(c.text());
            return gm.onMain(() -> {
                // E1.2: by effect, each command template is decided as the creator now (a kind they lack is refused at add).
                if (!templates.isEmpty()) gm.effectDecisions().decideRuleTemplates(mine, templates);
                return gm.rules().add(spec, c -> admin || sameCreator(c, mine));
            });
        });
        m.put("rule.remove", a -> {
            // Below admin, only rules made for you (the same player, or the same agent unasked).
            ua.zentix.almighty.rules.Declarative.Creator me = creator(gm, a);
            boolean admin = me.agent() == null || gm.gate().role(me.agent(), me.player()).atLeast(ua.zentix.almighty.policy.Role.ADMIN);
            return gm.onMain(() -> gm.rules().remove(a, c -> admin || sameCreator(c, me)));
        });
        m.put("rules", a -> gm.onMain(() -> gm.rules().describe()));
        m.put("event.types", a -> {
            String query = a.string("query", "");
            int limit = a.integer("limit", 50, 1, 500);
            return CompletableFuture.completedFuture(Json.from(ua.zentix.almighty.platform.Platform.get().events().search(query, limit)));
        });
        m.put("audit", a -> {
            int limit = a.integer("limit", 50, 1, 1000);
            String agent = a.string("agent", null), method = a.string("method", null);
            return CompletableFuture.completedFuture(gm.audit().recent(limit, e ->
                    (agent == null || e.get("agent").getAsString().equals(agent))
                            && (method == null || e.get("method").getAsString().equals(method))));
        });
        m.put("events", a -> {
            long after = a.longValue("after", 0, 0, Long.MAX_VALUE);
            int wait = a.integer("wait", 0, 0, 25);
            int limit = a.integer("limit", 200, 1, 1000);
            // mine: messages routed to other agents are left out (each message reaches one agent).
            boolean mine = a.bool("mine", false);
            String me = a.caller().agent() == null ? null : a.caller().agent().name();
            try {
                // Player-authored text only from players who may reach this agent (its trust floor, plan 4.2).
                java.util.function.Predicate<java.util.UUID> heard = heardBy(gm, a.caller());
                // Who each kept message belongs to now, decided once per read under the feed lock (review of #105).
                java.util.Map<JsonObject, String> moved = new java.util.IdentityHashMap<>();
                java.util.function.Predicate<JsonObject> mineNow = holders(gm, me, moved);
                JsonObject page = gm.feed().read(after, limit, wait * 1000L, e -> (me == null || mineNow.test(e) || !mine)
                        && (!e.has("untrusted") || !e.has("uuid") || heard.test(java.util.UUID.fromString(e.get("uuid").getAsString()))));
                // A kept message shows the agent it belongs to now: the reader's own once its agent is away (its
                // ticket moves on use), or the agent it moved to (lead's N6); kept_for names the agent it first went to.
                com.google.gson.JsonArray events = page.getAsJsonArray("events");
                // G71: where another player is (their join, leave, death, chat or /gm place) only for a caller who may
                // observe players; the requester's own events keep their place.
                // A message addressed to this caller keeps its place: its player chose to ask this agent (observe.self).
                // Rules' and scripts' emits carry what their creator could observe: the data is hidden too (a caller
                // that cannot observe players could not have made a rule that reports them).
                java.util.UUID self = a.caller().requester();
                boolean placed = false;
                for (int i = 0; i < events.size() && !placed; i++) {
                    JsonObject e = events.get(i).getAsJsonObject();
                    placed = e.has("uuid") && e.has("x") || e.get("type") != null && "emit".equals(e.get("type").getAsString());
                }
                boolean sees = !placed || seesPlayers(gm, a, "where other players are in the feed");
                for (int i = 0; !sees && i < events.size(); i++) {
                    JsonObject e = events.get(i).getAsJsonObject();
                    boolean emit = e.get("type") != null && "emit".equals(e.get("type").getAsString());
                    if (emit) {
                        if (!e.has("data")) continue;
                        JsonObject copy = e.deepCopy();
                        copy.remove("data");
                        copy.addProperty("data_hidden", true);
                        events.set(i, copy);
                        continue;
                    }
                    if (!e.has("uuid") || !e.has("x") || self != null && self.toString().equals(e.get("uuid").getAsString())) continue;
                    String to = moved.containsKey(e) ? moved.get(e) : e.get("agent") == null ? null : e.get("agent").getAsString();
                    if (me != null && e.has("ticket") && me.equals(to)) continue;
                    JsonObject copy = e.deepCopy();
                    for (String k : new String[]{"dimension", "x", "y", "z"}) copy.remove(k);
                    copy.addProperty("place_hidden", true);
                    if (moved.containsKey(e)) moved.put(copy, moved.get(e));
                    events.set(i, copy);
                }
                for (int i = 0; i < events.size(); i++) {
                    JsonObject e = events.get(i).getAsJsonObject();
                    String holder = moved.get(e);
                    if (holder == null) continue;
                    JsonObject copy = e.deepCopy();
                    copy.addProperty("kept_for", e.get("agent").getAsString());
                    copy.addProperty("agent", holder);
                    events.set(i, copy);
                }
                if (a.caller().agent() != null) a.caller().agent().read(page.get("next").getAsLong());
                // The per-request digest (plan M4): the house norms beside every message addressed to an agent.
                if (ua.zentix.almighty.knowledge.Norms.addressed(events)) {
                    page.add("norms", gm.norms().digest());
                    // Setup by conversation still open (F16): the hint goes with every request until the owner answers.
                    JsonObject setup = gm.setup();
                    if (setup != null) page.add("setup", setup);
                }
                return CompletableFuture.completedFuture(page);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RpcException.unavailable("The bridge is stopping");
            }
        });
        requests(gm, m);
        return m;
    }

    /** A lane name: lowercase letters, digits, - and _. */
    private static String lane(Args a, String fallback) throws RpcException {
        String lane = a.string("lane", fallback);
        if (lane != null && !lane.matches("[a-z0-9_-]{1,32}")) throw RpcException.badRequest("lane: lowercase letters, digits, - and _ (talk, master …)");
        return lane;
    }

    /**
     * Scaling X1: requests as leased work ({@code requests.*}) and the GM's memory ({@code memory.*}). A taken request
     * carries its player, ticket, rights and the assembled context ({@link ua.zentix.almighty.memory.Memory#context}).
     */
    private static void requests(GmServer gm, Map<String, Method> m) {
        m.put("requests.take", a -> {
            String lane = lane(a, null);
            int wait = a.integer("wait", 0, 0, 25);
            String worker = a.string("worker", null);
            if (worker != null && worker.length() > 64) throw RpcException.badRequest("worker: at most 64 characters");
            String me = a.caller().name();
            // E8.4: this worker (its X-Almighty-Worker, as heartbeat and limit name it) works through requests now.
            gm.requests().alive(me, a.caller().worker());
            java.util.function.Predicate<java.util.UUID> heard = heardBy(gm, a.caller());
            JsonObject taken;
            try {
                // A request of a player who may reach this agent: its own, or one a message routed by default hands over.
                taken = gm.requests().take(me, lane, worker, wait * 1000L, (agent, player) -> heard.test(player)
                        && (a.caller().agent() == null || agent.equals(me) || gm.inbox().handsOver(agent, me, player)));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw RpcException.unavailable("The bridge is stopping");
            }
            if (taken == null) {
                JsonObject none = new JsonObject();
                none.add("request", com.google.gson.JsonNull.INSTANCE);
                none.add("requests", gm.requests().describe());
                return CompletableFuture.completedFuture(none);
            }
            java.util.UUID player = java.util.UUID.fromString(taken.get("uuid").getAsString());
            language(gm, taken, player);
            // Taken: the player's messages reached the agent, so no "away" notice for them (E0.3).
            String requestAgent = taken.get("agent").getAsString();
            gm.server().execute(() -> gm.inbox().taken(requestAgent, player));
            if (taken.has("follow_up")) return CompletableFuture.completedFuture(taken);
            // A request back from the queue (a lost lease) shows its player "thinking" again (brief X5).
            gm.server().execute(() -> gm.status().taken(player));
            String name = taken.get("player").getAsString();
            StringBuilder words = new StringBuilder();
            String dim = null;
            int[] pos = null;
            for (JsonElement e : taken.getAsJsonArray("messages")) {
                JsonObject msg = e.getAsJsonObject();
                words.append(msg.get("text").getAsString()).append(' ');
                if (msg.get("pos") instanceof JsonArray p) {
                    pos = new int[]{p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt()};
                    dim = msg.get("dimension").getAsString();
                }
            }
            taken.addProperty("context", gm.memory().context(player, name, words.toString(), dim, pos));
            // The taking agent's role (E7.2, ADR-9), the owner's words or a template: first in what the GM reads for
            // the request, beside the memory but never inside it (context is the players' data, role the owner's).
            taken.addProperty("role", ua.zentix.almighty.knowledge.GmRoles.contextBlock(
                    ua.zentix.almighty.knowledge.GmRoles.text(gm.files() == null ? null : gm.files().dir(), me)));
            JsonArray untrusted = taken.getAsJsonArray("untrusted");
            untrusted.add("context");
            // What the player's own request may do (the gate's answer for their ticket); none once the ticket expired.
            if (a.caller().agent() != null && taken.get("ticket") instanceof com.google.gson.JsonPrimitive t) {
                JsonObject asked = new JsonObject();
                asked.add("for", t);
                // A wake's rights are its creator's (the ticket minted for them), never the event's player (E5.3).
                java.util.UUID who = taken.has("creator") ? java.util.UUID.fromString(taken.get("creator").getAsString()) : player;
                try {
                    taken.add("rights", withProfile(gm, gm.gate().describe(a.caller().withRequester(who), asked)));
                } catch (RpcException e) {
                    taken.addProperty("rights", e.getMessage());
                }
            } else if (a.caller().agent() != null && taken.has("system")) {
                // The agent's own (or the owner's) rule: the agent acts unasked, at its floor.
                try {
                    taken.add("rights", withProfile(gm, gm.gate().describe(a.caller(), new JsonObject())));
                } catch (RpcException e) {
                    taken.addProperty("rights", e.getMessage());
                }
            }
            taken.add("norms", gm.norms().digest());
            return CompletableFuture.completedFuture(taken);
        });
        m.put("requests.heartbeat", a -> {
            JsonObject out = gm.requests().heartbeat(a.string("lease"), a.caller().name(), a.integer("seen", -1, -1, Integer.MAX_VALUE));
            gm.requests().alive(a.caller().name(), a.caller().worker());
            // The player from the heartbeat's own answer: a done racing it must not lose the messages it delivered.
            java.util.UUID player = java.util.UUID.fromString(out.get("uuid").getAsString());
            if (!out.getAsJsonArray("messages").isEmpty()) {
                language(gm, out, player);
                // Follow-ups delivered: no "away" notice for them (E0.3).
                String requestAgent = out.get("agent").getAsString();
                gm.server().execute(() -> gm.inbox().taken(requestAgent, player));
            }
            return CompletableFuture.completedFuture(out);
        });
        m.put("requests.handoff", a -> {
            String lane = lane(a, null);
            if (lane == null) throw RpcException.badRequest("lane: the lane that takes it over (talk, master …)");
            String note = a.string("note", "");
            if (note.length() > 2000) throw RpcException.badRequest("note: at most 2000 characters");
            java.util.UUID player = gm.requests().bound(a.string("lease"), a.caller().name()).player();
            JsonObject out = gm.requests().handoff(a.string("lease"), a.caller().name(), lane, note);
            // The player sees "on it" at once, with no model turn (brief X5).
            gm.server().execute(() -> gm.status().handedOff(player));
            return CompletableFuture.completedFuture(out);
        });
        m.put("requests.done", a -> {
            var bound = gm.requests().bound(a.string("lease"), a.caller().name());
            java.util.UUID player = bound.player();
            // ADR-11: the privacy word for this lease's own request, raised before it closes (acts and agreements look back).
            String kind = keepPrivate(a, player);
            if (kind != null) flagPrivate(gm, player, bound.request(), kind);
            boolean failed = a.bool("failed", false);
            JsonObject out = gm.requests().done(a.string("lease"), a.caller().name(), a.integer("seen", -1, -1, Integer.MAX_VALUE));
            // Closed: the player's line ends (a follow-up the holder never got keeps it open, and the line with it).
            if (out.get("closed").getAsBoolean()) gm.server().execute(() -> gm.status().end(player, true));
            // E8.4: the harness could not answer at all (every attempt failed): the server tells the player in their
            // language, as its other status words, instead of each harness carrying its own texts.
            // Every failed request is told (at most once each: a request fails once), never throttled away; only when it
            // closed (a follow-up the holder never got keeps it open, and it comes back to be answered). A rule's wake
            // (E5.3) has no player to tell.
            if (failed && !bound.system() && out.get("closed").getAsBoolean()) gm.server().execute(() -> {
                var p = gm.server().getPlayerList().getPlayer(player);
                if (p != null) gm.inbox().noticeAlways(p, "almighty.request.failed");
            });
            return CompletableFuture.completedFuture(out);
        });
        // A worker's word that the owner's limits hold requests back: players see their place in line only while every
        // live worker of the agent reports one (brief X5; E8.4: per worker, so two runners never overwrite each other).
        m.put("requests.limit", a -> {
            // G19: what the worker spent on the model in the last hour, beside its limits (or alone).
            if (a.has("spend")) {
                JsonObject sp = a.object("spend");
                double usd = sp.has("last_hour_usd") ? sp.get("last_hour_usd").getAsDouble() : -1;
                double budget = sp.has("budget_per_hour_usd") ? sp.get("budget_per_hour_usd").getAsDouble() : 0;
                if (!(usd >= 0)) throw RpcException.badRequest("spend: {last_hour_usd, budget_per_hour_usd?}, dollars");
                gm.requests().spend(a.caller().name(), a.caller().worker(), usd, budget);
                if (!a.has("reached") && !a.has("reason")) {
                    // The caller's own agent, summed over its workers (G20: each runner learns what the others spent, so
                    // the owner's hourly budget holds for all of them together).
                    JsonObject now = gm.requests().describe(), out = new JsonObject();
                    JsonObject all = now.has("spend") ? now.getAsJsonObject("spend") : new JsonObject();
                    out.add("spend", all.has(a.caller().name()) ? all.getAsJsonObject(a.caller().name()) : new JsonObject());
                    return CompletableFuture.completedFuture(out);
                }
            }
            return CompletableFuture.completedFuture(gm.requests().limit(a.caller().name(), a.caller().worker(),
                    lane(a, null), a.string("reason", null), a.bool("reached", true)));
        });
        m.put("memory.search", a -> {
            java.util.UUID player = a.caller().requester();
            if (player == null) throw RpcException.badRequest("memory.search: the player's memory, with lease (or for)");
            String query = a.string("query");
            int limit = a.integer("limit", 8, 1, 30);
            JsonObject out = new JsonObject();
            JsonArray hits = new JsonArray();
            gm.memory().search(player, requesterName(gm, a), query, limit).forEach(hits::add);
            out.add("results", hits);
            out.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("results"));
            return CompletableFuture.completedFuture(out);
        });
        m.put("memory.keep_private", a -> {
            java.util.UUID player = a.caller().requester();
            if (player == null) throw RpcException.badRequest("memory.keep_private: for the request's player, with lease (or for)");
            String kind = a.string("kind");
            if (!kind.equals("secret") && !kind.equals("prank")) throw RpcException.badRequest("kind: secret or prank");
            String request = flagPrivate(gm, player, requestOf(gm, a, player), kind);
            JsonObject out = new JsonObject();
            out.addProperty("private", kind);
            if (request != null) out.addProperty("request", request);
            return CompletableFuture.completedFuture(out);
        });
        m.put("memory.project", a -> {
            String name = a.string("name");
            if (!name.matches("[\\p{L}\\p{N} _'.-]{1,60}")) throw RpcException.badRequest("name: up to 60 letters, digits, spaces, - and _");
            String text = a.string("text");
            if (text.length() > ua.zentix.almighty.memory.Memory.PROJECT_TEXT) {
                throw RpcException.badRequest("text: at most " + ua.zentix.almighty.memory.Memory.PROJECT_TEXT + " characters");
            }
            java.util.UUID player = a.caller().requester();
            String request = player == null ? null : gm.requests().currentFor(player);
            boolean secret = request != null && gm.requests().flags(request).secret();
            if (!gm.memory().project(name, text, player, player == null ? null : requesterName(gm, a), request, secret, System.currentTimeMillis())) {
                throw RpcException.conflict("A project of that name is another player's private note: choose another name");
            }
            JsonObject out = new JsonObject();
            out.addProperty("project", name);
            if (secret) out.addProperty("private", "secret");
            return CompletableFuture.completedFuture(out);
        });
        m.put("memory.share", a -> {
            java.util.UUID player = a.caller().requester();
            if (player == null) throw RpcException.badRequest("memory.share: for the request's player, with lease (or for)");
            String text = a.string("text");
            if (text.isBlank() || text.length() > ua.zentix.almighty.memory.Memory.TEXT) {
                throw RpcException.badRequest("text: 1 to " + ua.zentix.almighty.memory.Memory.TEXT + " characters");
            }
            List<String> names = new ArrayList<>();
            if (a.has("players")) {
                JsonArray ps = a.array("players");
                if (ps.size() > 16) throw RpcException.badRequest("players: at most 16");
                for (JsonElement n : ps) {
                    if (!n.isJsonPrimitive() || !NAME.matcher(n.getAsString()).matches()) throw RpcException.badRequest("players: player names as written");
                    names.add(n.getAsString());
                }
            }
            boolean everyone = a.bool("everyone", false);
            if (names.isEmpty() && !everyone) throw RpcException.badRequest("memory.share: name the players it is for, or everyone: true");
            String request = gm.requests().currentFor(player);
            boolean secret = request != null && gm.requests().flags(request).secret();
            var shared = gm.memory().share(player, requesterName(gm, a), text, names, everyone, secret, request, System.currentTimeMillis());
            if (shared == null) throw RpcException.badRequest("memory.share: name the other players it is for, or everyone: true");
            var made = shared.agreement();
            JsonObject out = new JsonObject();
            // The server's check kept it as the requester's own (SharedCheck): the agent is told plainly, nobody else sees it.
            if (shared.kept() != null) out.addProperty("result", "kept as this player's own agreement (" + shared.kept() + "); not shared");
            out.addProperty("agreement", made.id());
            if (!shared.evicted().isEmpty()) {
                // G50: the bound pushed the oldest out; the agent hears which, never a silent loss.
                JsonArray ev = new JsonArray();
                shared.evicted().forEach(ev::add);
                out.add("evicted", ev);
            }
            out.addProperty("scope", made.scope().id());
            if (!made.players().isEmpty()) {
                JsonArray ps = new JsonArray();
                made.players().forEach(ps::add);
                out.add("players", ps);
            }
            if (made.secret()) out.addProperty("private", "secret");
            return CompletableFuture.completedFuture(out);
        });
        m.put("memory.consolidate", a -> consolidate(gm, a));
        m.put("memory.backlog", a -> {
            if (a.caller().requester() != null || a.has("for") || a.has("lease")) {
                throw RpcException.badRequest("memory.backlog is the consolidator's read: unasked (no for, no lease)");
            }
            java.util.function.Predicate<java.util.UUID> heard = heardBy(gm, a.caller());
            if (!a.has("player")) {
                JsonArray all = gm.memory().backlog();
                JsonArray mayRead = new JsonArray();
                for (JsonElement e : all) {
                    java.util.UUID id = gm.memory().uuidOf(e.getAsJsonObject().get("player").getAsString());
                    if (id != null && heard.test(id)) mayRead.add(e);
                }
                JsonObject out = new JsonObject();
                out.add("players", mayRead);
                return CompletableFuture.completedFuture(out);
            }
            String who = a.string("player");
            java.util.UUID player = gm.memory().uuidOf(who);
            JsonObject out = player == null || !heard.test(player) ? null : gm.memory().backlog(player);
            if (out == null) throw RpcException.notFound("No player " + who + " in the memory this agent may read");
            out.add("untrusted", ua.zentix.almighty.feed.Inbox.untrusted("lines", "observations", "agreements", "acts"));
            return CompletableFuture.completedFuture(out);
        });
    }

    /** The reply language from the player's own words (the study's M3a), beside a request's messages. */
    private static void language(GmServer gm, JsonObject out, java.util.UUID player) {
        String lang = gm.memory().language(player);
        if (lang != null) out.addProperty("language", lang);
    }

    /** The requester's name from the call's ticket ({@code for}); null if none. */
    private static String requesterName(GmServer gm, Args a) {
        ua.zentix.almighty.policy.Tickets.Ticket t = a.raw().get("for") instanceof com.google.gson.JsonPrimitive f
                ? gm.tickets().peek(f.getAsString()) : null;
        return t == null ? null : t.name();
    }

    /** Names in an agreement: as written (also players not seen yet), like player names. */
    private static final java.util.regex.Pattern NAME = java.util.regex.Pattern.compile("[.*]?[A-Za-z0-9_]{1,16}");

    /**
     * The consolidator's write (the study's single writer): off the reply path, unasked (a call answering a player
     * cannot write that player's memory), one writer per player at a time. Observations are dated by the server;
     * agreements carry a scope (self, players with names as written, server).
     */
    private static CompletableFuture<JsonElement> consolidate(GmServer gm, Args a) throws RpcException {
        if (a.caller().requester() != null || a.has("for") || a.has("lease")) {
            throw RpcException.badRequest("memory.consolidate runs unasked, off the reply path (no for, no lease)");
        }
        String who = a.string("player");
        java.util.UUID player = gm.memory().uuidOf(who);
        if (player == null) {
            try {
                player = java.util.UUID.fromString(who);
            } catch (IllegalArgumentException e) {
                throw RpcException.notFound("No player " + who + " in the memory (they have not written to the GM yet)");
            }
        }
        List<String> observations = new ArrayList<>();
        if (a.has("observations")) {
            JsonArray obs = a.array("observations");
            if (obs.size() > 20) throw RpcException.badRequest("observations: at most 20 at a time");
            for (JsonElement e : obs) {
                if (!e.isJsonPrimitive() || e.getAsString().isBlank()) throw RpcException.badRequest("observations: short dated facts as strings");
                if (e.getAsString().length() > ua.zentix.almighty.memory.Memory.TEXT) {
                    throw RpcException.badRequest("observations: at most " + ua.zentix.almighty.memory.Memory.TEXT + " characters each");
                }
                observations.add(e.getAsString());
            }
        }
        List<ua.zentix.almighty.memory.Memory.AgreementIn> agreements = new ArrayList<>();
        if (a.has("agreements")) {
            JsonArray ags = a.array("agreements");
            if (ags.size() > 10) throw RpcException.badRequest("agreements: at most 10 at a time");
            for (JsonElement e : ags) {
                if (!(e instanceof JsonObject o)) throw RpcException.badRequest("agreements: objects {text, scope, players?, secret?}");
                Args g = new Args(o);
                String text = g.string("text");
                if (text.isBlank() || text.length() > ua.zentix.almighty.memory.Memory.TEXT) {
                    throw RpcException.badRequest("agreement text: 1 to " + ua.zentix.almighty.memory.Memory.TEXT + " characters");
                }
                var scope = ua.zentix.almighty.memory.Memory.Scope.of(g.string("scope", "self"));
                if (scope == null) throw RpcException.badRequest("agreement scope: self, players or server");
                List<String> names = new ArrayList<>();
                if (o.get("players") instanceof JsonArray ps) {
                    if (ps.size() > 16) throw RpcException.badRequest("agreement players: at most 16");
                    for (JsonElement n : ps) {
                        if (!n.isJsonPrimitive() || !NAME.matcher(n.getAsString()).matches()) {
                            throw RpcException.badRequest("agreement players: player names as written");
                        }
                        names.add(n.getAsString());
                    }
                }
                if (scope == ua.zentix.almighty.memory.Memory.Scope.PLAYERS && names.isEmpty()) {
                    throw RpcException.badRequest("agreement scope players: name them in players");
                }
                agreements.add(new ua.zentix.almighty.memory.Memory.AgreementIn(text, scope, names, g.bool("secret", false)));
            }
        }
        List<String> drop = new ArrayList<>();
        if (a.has("drop")) for (JsonElement e : a.array("drop")) if (e.isJsonPrimitive()) drop.add(e.getAsString());
        try {
            // The memory keeps the player's name as they last wrote to the GM.
            long upto = a.longValue("upto", 0, 0, Long.MAX_VALUE);
            return CompletableFuture.completedFuture(gm.memory().consolidate(player, null, observations, agreements, drop, upto, System.currentTimeMillis()));
        } catch (ua.zentix.almighty.memory.Memory.Busy e) {
            throw new RpcException(409, "busy", e.getMessage());
        }
    }

    /**
     * For agent {@code me}: whether an event is for it (no agent, or the agent it belongs to now is {@code me}),
     * recording in {@code moved} each event that belongs to another agent than it was first sent to: the one its live
     * ticket is bound to now, or {@code me} if a message routed by default would move to it
     * ({@link ua.zentix.almighty.feed.Inbox#handsOver}, asked once per original agent and player per read).
     */
    private static java.util.function.Predicate<JsonObject> holders(GmServer gm, String me, java.util.Map<JsonObject, String> moved) {
        java.util.Map<String, Boolean> asked = new java.util.HashMap<>();
        return e -> {
            if (!e.has("agent")) return true;
            String first = e.get("agent").getAsString();
            ua.zentix.almighty.policy.Tickets.Ticket t = e.has("ticket") ? gm.tickets().peek(e.get("ticket").getAsString()) : null;
            String holder = first;
            if (t != null) {
                holder = t.agent();
                if (!holder.equals(me) && !t.named() && asked.computeIfAbsent(t.agent() + " " + t.player(),
                        k -> gm.inbox().handsOver(t.agent(), me, t.player()))) holder = me;
            }
            if (!holder.equals(first)) moved.put(e, holder);
            return holder.equals(me);
        };
    }

    /**
     * Whose player-authored text an agent may read: players who hold every right it has unasked (its trust floor;
     * {@link ua.zentix.almighty.policy.Nodes#covers}). In-process callers read everything.
     */
    static java.util.function.Predicate<java.util.UUID> heardBy(GmServer gm, ua.zentix.almighty.bridge.Caller caller) {
        if (caller.agent() == null) return id -> true;
        ua.zentix.almighty.policy.Role floor = gm.policies().current().floor(caller.agent().name());
        // Once per author per read, never waiting on a permission plugin: this runs under the feed lock (final audit).
        java.util.Map<java.util.UUID, Boolean> seen = new java.util.HashMap<>();
        return id -> seen.computeIfAbsent(id, x -> ua.zentix.almighty.policy.Nodes.covers(x, floor, true));
    }

    /** The same rule creator: the same player, or the same agent unasked (the owner's rules are nobody's below admin). */
    private static boolean sameCreator(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.rules.Declarative.Creator me) {
        return c.agent() != null && java.util.Objects.equals(c.player(), me.player()) && (me.player() != null || c.agent().equals(me.agent()));
    }

    /** Who a rule is for: the console or internal caller (the owner), the requester of this call, or the agent unasked. */
    private static ua.zentix.almighty.rules.Declarative.Creator creator(GmServer gm, Args a) throws RpcException {
        if (a.caller().agent() == null) return ua.zentix.almighty.rules.Declarative.Creator.OWNER;
        ua.zentix.almighty.policy.Gate.Rights r = gm.gate().rights(a.caller(), a.raw());
        return r.ticket() == null ? new ua.zentix.almighty.rules.Declarative.Creator(r.agent(), null, null)
                : new ua.zentix.almighty.rules.Declarative.Creator(r.agent(), r.ticket().player(), r.ticket().name());
    }

    /**
     * Groovy script on the server thread between ticks: compilation happens here on the bridge thread; the value
     * is JSON, {@code println} output is a string; errors return {@code ok: false} with text and script line.
     * The full code is logged at INFO.
     */
    private static CompletableFuture<JsonElement> script(GmServer gm, Args a) throws RpcException {
        if (!GmConfig.SCRIPTS_ENABLED.get()) throw Rules.scriptsOff();
        // A script by name: the owner's file, run only while its hash matches the owner's approval.
        boolean named = !a.has("code") && a.has("name");
        String scriptName = named ? a.string("name") : null;
        if (named && !scriptName.matches("[a-z0-9_-]{1,40}")) throw RpcException.badRequest("name: lowercase letters, digits, - and _");
        String code = named ? gm.files().approvedScript(scriptName) : a.string("code");
        if (code.length() > Rules.MAX_SCRIPT) throw RpcException.badRequest("code: at most " + Rules.MAX_SCRIPT / 1024 + " KB");
        int timeout = a.integer("timeout_ms", 1000, 1, MAX_SCRIPT_MS);
        // Plan 4.11: below owner (a granted engine node, an approved script run by a builder) a script holds the tick
        // for at most the owner's default (policy.toml [defaults] script_ms_below_owner, E2.8).
        int belowOwner = ua.zentix.almighty.policy.Policy.Defaults.live().scriptMsBelowOwner();
        boolean capped = a.caller().agent() != null && timeout > belowOwner
                && gm.gate().rights(a.caller(), a.raw()).effective() != ua.zentix.almighty.policy.Role.OWNER;
        if (capped) timeout = belowOwner;
        Object args = a.has("args") ? Json.toJava(a.raw().get("args")) : new LinkedHashMap<String, Object>();
        Scripts.Compiled compiled;
        try {
            compiled = Scripts.compile("script", code, timeout);
        } catch (Scripts.CompileError e) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("error", "Script failed to compile: " + e.getMessage());
            return CompletableFuture.completedFuture(out);
        }
        return gm.onMain(() -> {
            if (named) LOG.info("GM: approved script {}", scriptName);
            else LOG.info("GM: script\n{}", code);
            ScriptApi api = new ScriptApi(gm.server(), false, data -> {
                JsonObject d = new JsonObject();
                d.addProperty("script", true);
                d.add("data", data);
                gm.feed().add("emit", d);
            });
            try {
                Map<String, Object> vars = new java.util.HashMap<>(Map.of("server", gm.server(), "gm", api, "state", gm.state(), "args", args));
                // Who asked: an approved script may act for its requester (its own code decides how).
                vars.put("requester", a.caller().requester() == null ? null : a.caller().requester().toString());
                // What its own code edits is not recorded (its commands are, each at the command): its change is partial.
                ua.zentix.almighty.audit.Journal.Change running = ua.zentix.almighty.audit.Journal.current();
                if (running != null) running.scripted();
                Scripts.Result r = Scripts.run(compiled, vars);
                JsonObject out = new JsonObject();
                out.addProperty("ok", r.ok());
                if (r.ok()) out.add("value", Json.from(r.value()));
                else out.addProperty("error", r.message());
                if (r.line() > 0) out.addProperty("line", r.line());
                if (!r.output().isEmpty()) out.addProperty("output", r.output());
                out.addProperty("ms", Math.round(r.nanos() / 1e4) / 100.0);
                if (capped) out.addProperty("timeout_ms", belowOwner);
                // G13: a command inside another request's hold did not run: the result says busy, naming the holder.
                ua.zentix.almighty.audit.Journal.Change ch = ua.zentix.almighty.audit.Journal.current();
                if (ch != null && ch.heldOff() != null) {
                    // Answered, not thrown: the script ran and what it did elsewhere stays, with its change for undo.
                    out.addProperty("busy", ch.heldOff() + ". Tell your player whose work is there and choose another place, or ask"
                            + " again after it is free; what the script did elsewhere stays (undo {change: " + ch.id + "}).");
                    out.addProperty("change", ch.id);
                }
                return out;
            } finally {
                compiled.close();
            }
        });
    }

    /**
     * Vision: a bot or player's eyes ({@code name}), any entity ({@code uuid}), or a free camera ({@code at} +
     * {@code yaw}/{@code pitch}). Without an image ({@code image: false}), return immediately; with one, use a snapshot job.
     */
    private static CompletableFuture<JsonElement> see(GmServer gm, Args a) throws RpcException {
        MinecraftServer server = gm.server();
        boolean image = a.bool("image", true);
        int width = a.integer("width", 224, 16, EyeView.MAX_WIDTH), height = a.integer("height", 126, 16, EyeView.MAX_HEIGHT);
        double fov = a.number("fov", 70, 10, 150);
        double distance = a.number("distance", 96, 4, EyeView.MAX_DISTANCE);
        int radius = a.integer("radius", 48, 1, 128);
        int sounds = a.integer("sounds_ticks", 100, 0, 20 * 60);
        String name = a.string("name", null), uuid = a.string("uuid", null);
        double[] at = a.has("at") ? numbers(a, "at") : null;
        float yaw = (float) a.number("yaw", 0, -360, 360), pitch = (float) a.number("pitch", 0, -90, 90);
        if ((name != null ? 1 : 0) + (uuid != null ? 1 : 0) + (at != null ? 1 : 0) != 1) throw RpcException.badRequest("see: exactly one of name, uuid or at");
        // A free camera (at) is no one's eyes: without observe.players it lists no players but bots (rights audit M4).
        // A player's own eyes (observe.self, F3) see around corners and behind them (the 48-block box): other players
        // there are observe.players too. A bot's eyes are the agent's own, as before.
        boolean ownEyes = name != null ? !gm.bots().isBotName(name) : uuid != null;
        boolean hide = (at != null || ownEyes) && !seesPlayers(gm, a, at != null ? "players seen from a free camera" : "players seen through a player's eyes");
        GmServer.MainCall<Object[]> look = () -> {
            Entity viewer = null;
            ServerLevel level;
            Vec3 eye;
            float y = yaw, p = pitch;
            if (at != null) {
                level = Dims.level(server, a);
                eye = new Vec3(at[0], at[1], at[2]);
            } else {
                if (name != null) {
                    viewer = Mc.playerByName(server, name);
                    if (viewer == null) throw RpcException.notFound("Not online: " + name);
                } else {
                    UUID id;
                    try {
                        id = UUID.fromString(uuid);
                    } catch (IllegalArgumentException e) {
                        throw RpcException.badRequest("uuid: " + e.getMessage());
                    }
                    for (ServerLevel l : server.getAllLevels()) if (viewer == null) viewer = l.getEntity(id);
                    if (viewer == null) throw RpcException.notFound("No loaded entity " + uuid);
                }
                level = (ServerLevel) viewer.level();
                eye = viewer.getEyePosition();
                y = viewer.getViewYRot(1.0F);
                p = viewer.getViewXRot(1.0F);
            }
            Eye.Camera cam = Eye.Camera.of(eye, y, p, fov, (double) width / height);
            Bot bot = viewer instanceof ServerPlayer sp ? gm.bots().of(sp) : null;
            JsonObject seen = Eye.observe(level, cam, viewer, bot, radius, distance, sounds);
            if (hide) {
                java.util.function.Predicate<JsonObject> player = o -> "minecraft:player".equals(o.has("type") ? o.get("type").getAsString() : null)
                        && !(o.has("name") && gm.bots().isBotName(o.get("name").getAsString()));
                if (seen.get("entities") instanceof com.google.gson.JsonArray list) {
                    com.google.gson.JsonArray kept = new com.google.gson.JsonArray();
                    for (JsonElement e : list) if (!player.test(e.getAsJsonObject())) kept.add(e);
                    seen.add("entities", kept);
                }
                // The first thing on the view ray, too.
                if (seen.get("aim_far") instanceof JsonObject far && far.get("entity") instanceof JsonObject hit && player.test(hit)) {
                    seen.remove("aim_far");
                }
            }
            return new Object[] {level, cam, viewer, seen};
        };
        if (!image) return gm.onMain(() -> (JsonObject) look.run()[3]);
        return view(gm, a, () -> {
            Object[] l = look.run();
            // The picture hides players as the text does (final audit m3: boxes drew every entity).
            return new EyeView((ServerLevel) l[0], (Eye.Camera) l[1], width, height, distance, (Entity) l[2], (JsonObject) l[3],
                    hide ? e -> !(e instanceof ServerPlayer sp) || gm.bots().of(sp) != null : e -> true);
        });
    }

    /** Whether this call may read the audit (node audit); in-process calls may. */
    private static boolean mayAudit(GmServer gm, Args a) {
        try {
            gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.AUDIT, "friction");
            return true;
        } catch (RpcException e) {
            return false;
        }
    }

    /** Whether this call may see where other players are (observe.players); in-process calls may. */
    private static boolean seesPlayers(GmServer gm, Args a, String why) {
        try {
            gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS, why);
            return true;
        } catch (RpcException e) {
            return false;
        }
    }

    private static double[] numbers(Args a, String name) throws RpcException {
        JsonElement e = a.raw().get(name);
        if (!e.isJsonArray() || e.getAsJsonArray().size() != 3) throw RpcException.badRequest(name + ": [x, y, z]");
        double[] out = new double[3];
        for (int i = 0; i < 3; i++) {
            JsonElement v = e.getAsJsonArray().get(i);
            if (!v.isJsonPrimitive() || !v.getAsJsonPrimitive().isNumber()) throw RpcException.badRequest(name + ": [x, y, z] as numbers");
            out[i] = v.getAsDouble();
        }
        return out;
    }

    private static int waitSeconds(Args a) throws RpcException {
        return a.integer("wait", 30, 0, MAX_WAIT);
    }

    /** Snapshot job; the image is encoded as PNG off the server thread. */
    private static CompletableFuture<JsonElement> view(GmServer gm, Args a, GmServer.MainCall<View> factory) throws RpcException {
        int wait = waitSeconds(a);
        CompletableFuture<View> started = gm.onMain(() -> {
            gm.jobs().admit();
            return gm.jobs().submit(factory.run());
        });
        // image: false (map, look) returns the legend and markers only; the picture is dropped, never sent.
        boolean image = a.bool("image", true);
        return started.thenCompose(view -> {
            if (!image) view.withoutImage();
            return gm.await(view, wait).thenApplyAsync(result -> view.attach(result.getAsJsonObject()));
        });
    }

    /** {@code center} [x, z] and {@code size} (default 128), or {@code from}/{@code to} [x, z]. */
    private static MapView map(MinecraftServer server, Args a) throws RpcException {
        ServerLevel level = Dims.level(server, a);
        int x0, z0, sx, sz;
        if (a.has("center")) {
            int[] c = a.ints("center", 2);
            int size = a.integer("size", 128, 1, MapView.MAX_SIDE);
            x0 = c[0] - size / 2;
            z0 = c[1] - size / 2;
            sx = sz = size;
        } else {
            int[] from = a.ints("from", 2), to = a.ints("to", 2);
            x0 = Math.min(from[0], to[0]);
            z0 = Math.min(from[1], to[1]);
            sx = Math.abs(from[0] - to[0]) + 1;
            sz = Math.abs(from[1] - to[1]) + 1;
            if (sx > MapView.MAX_SIDE || sz > MapView.MAX_SIDE) throw RpcException.badRequest("Map: at most " + MapView.MAX_SIDE + " blocks per side");
        }
        Integer below = a.has("below") ? a.integer("below", -2048, 4096) : null;
        List<MapView.Mark> marks = new ArrayList<>();
        if (a.has("marks")) {
            for (JsonElement e : a.array("marks")) {
                if (!e.isJsonObject()) throw RpcException.badRequest("marks: objects {label, x, z}");
                Args mark = new Args(e.getAsJsonObject());
                marks.add(new MapView.Mark(mark.string("label", "?"), mark.integer("x", -30_000_000, 30_000_000), mark.integer("z", -30_000_000, 30_000_000)));
            }
        }
        return new MapView(level, x0, z0, sx, sz, below, marks);
    }

    /**
     * A command call's lines run one at a time with the same source, each global setting recorded in the lane as soon
     * as its line ran (VISION V22): a later line refused at run time does not lose it.
     */
    private static JsonElement commandsRecorded(GmServer gm, Args a, CommandRunner.As as, List<ua.zentix.almighty.policy.CommandZones.Shape> shapes,
                                                List<String> lines) throws RpcException {
        if (lines.isEmpty() || lines.size() > CommandRunner.MAX_COMMANDS) {
            throw RpcException.badRequest("commands: 1 to " + CommandRunner.MAX_COMMANDS + " commands");
        }
        return gm.consistency().runRecorded(a.caller(), a.raw(), shapes, lines,
                i -> CommandRunner.commands(gm.server(), oneLine(a, lines.get(i)), as).getAsJsonArray());
    }

    /**
     * A function the owner runs in one go (vanilla runs its lines): the journal records it around the whole run, its
     * lines' boxes, spawn places and item targets read before it ({@code CommandRecord.around}).
     */
    private static JsonElement functionRecorded(GmServer gm, Args a, CommandRunner.As as) throws RpcException {
        var source = CommandRunner.sourceFor(gm.server(), a, as);
        var lines = ua.zentix.almighty.policy.Confirmations.commands("function", a.raw());
        return gm.commandRecord().around(source, lines, () -> CommandRunner.function(gm.server(), a, as));
    }

    /** The call's parameters with {@code commands} set to one line (functions' line-by-line runs). */
    private static Args oneLine(Args a, String line) {
        JsonObject one = a.raw().deepCopy();
        one.remove("lines");
        one.remove("args");
        JsonArray c = new JsonArray();
        c.add(line);
        one.add("commands", c);
        return new Args(one, a.caller());
    }

    /**
     * E3.8 (ADR-2): each command's result says what an undo of its change can bring back, its effect's table value
     * ({@code journal|partial|none}); a result that is not one per command (the owner's function) gets the weakest.
     */
    private static JsonElement undoable(List<ua.zentix.almighty.policy.effect.Effect> effects, JsonElement out) {
        markUnrestorable(effects, out);
        if (out instanceof JsonArray list) {
            Map<String, String> by = new java.util.HashMap<>();
            for (var e : effects) if (e.undoable() != null) by.putIfAbsent(bare(e.command()), e.undoable());
            for (JsonElement r : list) {
                if (r instanceof JsonObject o && o.has("command") && o.get("command").isJsonPrimitive()) {
                    String u = by.get(bare(o.get("command").getAsString()));
                    if (u != null) o.addProperty("undoable", u);
                }
            }
        } else if (out instanceof JsonObject o) {
            ua.zentix.almighty.policy.effect.EffectTable.Undoable weakest = null;
            for (var e : effects) {
                if (e.undoable() == null) continue;
                weakest = ua.zentix.almighty.policy.effect.EffectTable.Undoable.min(weakest,
                        ua.zentix.almighty.policy.effect.EffectTable.Undoable.valueOf(e.undoable().toUpperCase(java.util.Locale.ROOT)));
            }
            if (weakest != null) o.addProperty("undoable", weakest.id());
        }
        return out;
    }

    /**
     * G59: a call that ran an effect undo does not fully bring back (its table entry's {@code undoable} is none or partial)
     * marks its change partial, so the receipt and the result say "not fully undoable" beside [Undo]. Reads and chat are
     * not counted: nothing of theirs needs bringing back.
     */
    private static void markUnrestorable(List<ua.zentix.almighty.policy.effect.Effect> effects, JsonElement out) {
        ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
        if (c == null || ua.zentix.almighty.policy.Decisions.failed(out) && !(out instanceof JsonArray)) return;
        java.util.Set<String> ran = new java.util.HashSet<>();
        if (out instanceof JsonArray list) {
            for (JsonElement r : list) {
                if (r instanceof JsonObject o && o.has("command") && o.get("ok") instanceof com.google.gson.JsonPrimitive ok && ok.getAsBoolean()) {
                    ran.add(bare(o.get("command").getAsString()));
                }
            }
        }
        for (var e : effects) {
            String u = e.undoable(), kind = e.kind();
            if (u == null || u.equals("journal") || kind == null || kind.equals("read") || kind.startsWith("chat.")) continue;
            if (out instanceof JsonArray && !ran.contains(bare(e.command()))) continue;
            c.unrestorable();
            return;
        }
    }

    private static String bare(String command) {
        String t = command.strip();
        return t.startsWith("/") ? t.substring(1) : t;
    }

    /**
     * F5 (design 2.4): a function by effect. The owner's runs as a real function at level 4. Below the owner its lines
     * (macros filled in, continuations joined) run as a sequence of commands, each decided by effect at its turn in
     * this one task, since a line's targets depend on the lines before it. A refusal of the first line is the call's
     * (403); a later refused line stops the rest, and the call answers with what ran ({@code ok: false},
     * {@code stopped}: the line, its refusal and {@code ran_lines}), so the requester's receipt and [Undo] cover the
     * lines that ran and a retry under the same key does not run them again. A map reset asks before any line runs:
     * one after earlier lines is refused (a yes would run them twice). Lost below the owner: {@code return run} across
     * lines.
     */
    private static JsonElement functionByEffect(GmServer gm, Args a, ua.zentix.almighty.policy.Gate.Rights r) throws RpcException {
        MinecraftServer server = gm.server();
        java.util.List<String> lines = new ArrayList<>();
        for (String l : ua.zentix.almighty.policy.Confirmations.commands("function", a.raw())) {
            String t = l.strip();
            if (!t.isEmpty() && !t.startsWith("#")) lines.add(t);
        }
        if (lines.size() > CommandRunner.MAX_LINES) throw RpcException.badRequest("lines: at most " + CommandRunner.MAX_LINES + " lines");
        if (r.effective() == ua.zentix.almighty.policy.Role.OWNER) {
            var decided = gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), lines, true);
            gm.effectDecisions().commandZone(a, decided.as(), true);
            // Box holds (VISION V22): the owner's own work holds its boxes too (it is not refused by them).
            var shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, a, decided.as()), lines, true);
            // E3.2: the global settings its lines change go into its change (one go: vanilla runs the function).
            return undoable(decided.effects(), gm.consistency().recordAround(shapes, () -> functionRecorded(gm, a, decided.as())));
        }
        JsonArray results = new JsonArray();
        boolean ok = true;
        int ran = 0;
        long volume = 0;
        for (String line : lines) {
            ua.zentix.almighty.policy.effect.EffectDecisions.ByEffect decided;
            Args lineArgs = oneLine(a, line);
            List<ua.zentix.almighty.policy.CommandZones.Shape> shapes;
            try {
                decided = gm.effectDecisions().decide(a.caller(), r, "function", a.raw(), java.util.List.of(line), ran == 0);
                // The call's volume bound over its lines so far (E2.10): a line that would pass it stops here.
                volume += CommandVolume.of(decided.effects());
                CommandVolume.check(volume);
                // Box holds (VISION V22): a line meeting another request's held box stops here as a refusal would.
                shapes = gm.consistency().commands(a.caller(), a.raw(), CommandRunner.sourceFor(server, lineArgs, decided.as()),
                        java.util.List.of(line), false);
            } catch (RpcException e) {
                e.detail("ran_lines", new com.google.gson.JsonPrimitive(ran));
                e.detail("line", new com.google.gson.JsonPrimitive(line));
                if (ran == 0) throw e;
                JsonObject stopped = e.details().deepCopy();
                stopped.addProperty("status", e.status());
                stopped.addProperty("error", e.getMessage());
                JsonObject out = new JsonObject();
                out.addProperty("function", lines.size() + " lines");
                out.addProperty("ok", false);
                out.add("results", results);
                out.add("stopped", stopped);
                return out;
            }
            gm.effectDecisions().commandZone(lineArgs, decided.as(), false);
            // The global lane (VISION V22): this line's setting is recorded once it ran.
            gm.gate().charge(a.caller().name(), a.caller().requester(), decided.takes(), decided.explosions(), decided.size());
            final ua.zentix.almighty.policy.effect.EffectDecisions.ByEffect lineDecided = decided;
            // The lane and the journal (E3.2): the line's global setting is numbered and recorded once it ran.
            for (JsonElement res : undoable(lineDecided.effects(), gm.consistency().runRecorded(a.caller(), a.raw(), shapes, java.util.List.of(line),
                    i -> CommandRunner.commands(server, lineArgs, lineDecided.as()).getAsJsonArray())).getAsJsonArray()) {
                results.add(res);
                if (res.isJsonObject() && !res.getAsJsonObject().get("ok").getAsBoolean()) ok = false;
            }
            ran++;
        }
        JsonObject out = new JsonObject();
        out.addProperty("function", lines.size() + " lines");
        out.addProperty("ok", ok);
        out.add("results", results);
        return out;
    }

    /**
     * Building: parse the plan on the bridge thread (registries are read-only after startup); acquire chunks
     * and submit the job on the server thread.
     */
    private static CompletableFuture<JsonElement> build(GmServer gm, Args a) throws RpcException {
        MinecraftServer server = gm.server();
        ServerLevel level = Dims.level(server, a);
        HolderLookup<Block> blocks = server.registryAccess().lookupOrThrow(Registries.BLOCK);
        // Below owner: block states only, never #almighty:never_build (plan 4.3).
        var buildRights = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
        boolean limited = buildRights != null && buildRights.effective() != ua.zentix.almighty.policy.Role.OWNER;
        // E2.6: block data or a never-built block a row grants these rights (blocks.data, blocks.never_build) is built;
        // what the data holds is still checked by its own kinds, and what it carries is charged per placed block.
        java.util.Map<String, ua.zentix.almighty.policy.ContentLimits.Amounts> carried = new java.util.HashMap<>();
        // G65: block specs that place an explosive block (TNT), counted per placed block below.
        java.util.Set<String> explosive = new java.util.HashSet<>();
        // G117: block specs that kill whoever stands in them (lava, fire, a solid block), checked against players below.
        java.util.Set<String> smothering = new java.util.HashSet<>();
        // Block specs that spread on their own (fire, a fluid source or waterlogged block; EffectReader.spreads): undo
        // cannot take back what they burn or flood, as a command placing them.
        java.util.Set<String> spreading = new java.util.HashSet<>();
        BuildPlan<BlockInput> plan = ua.zentix.almighty.policy.ContentLimits.collect(
                () -> BuildPlan.parse(a.array("ops"), s -> {
                    try {
                        BlockStateParser.BlockResult r = BlockStateParser.parseForBlock(blocks, s, true);
                        if (r.blockState().is(ua.zentix.almighty.policy.effect.EffectReader.EXPLOSIVE_BLOCK)) explosive.add(s);
                        if (ua.zentix.almighty.policy.effect.EffectReader.kills(r.blockState(), level, net.minecraft.core.BlockPos.ZERO)) smothering.add(s);
                        if (ua.zentix.almighty.policy.effect.EffectReader.spreads(r.blockState())) spreading.add(s);
                        if (limited) {
                            var held = ua.zentix.almighty.policy.ContentLimits.block(server, s, r.blockState(), r.nbt());
                            if (!held.equals(ua.zentix.almighty.policy.ContentLimits.Amounts.NONE)) carried.put(s, held);
                        }
                        return new BlockInput(r.blockState(), r.properties().keySet(), r.nbt());
                    } catch (CommandSyntaxException e) {
                        throw RpcException.badRequest("block \"" + s + "\": " + e.getMessage());
                    }
                }, Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get()))
                .within(limited ? gm.gate().contentLifted(buildRights) : k -> false);
        // Only where block data with items or mobs was let through: walk the plan once more to count each placed block.
        ua.zentix.almighty.policy.ContentLimits.Amounts held = ua.zentix.almighty.policy.ContentLimits.Amounts.NONE;
        if (!carried.isEmpty()) {
            BuildPlan<ua.zentix.almighty.policy.ContentLimits.Amounts> count = BuildPlan.parse(a.array("ops"),
                    s -> carried.getOrDefault(s, ua.zentix.almighty.policy.ContentLimits.Amounts.NONE),
                    Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get());
            BuildPlan.Placement<ua.zentix.almighty.policy.ContentLimits.Amounts> at = new BuildPlan.Placement<>();
            while (count.next(at)) if (at.block != null) held = held.plus(at.block);
        }
        final ua.zentix.almighty.policy.ContentLimits.Amounts carriedTotal = held;
        long explosives = 0;
        if (limited && !explosive.isEmpty()) {
            BuildPlan<Boolean> count = BuildPlan.parse(a.array("ops"), explosive::contains,
                    Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get());
            BuildPlan.Placement<Boolean> at = new BuildPlan.Placement<>();
            while (count.next(at)) if (Boolean.TRUE.equals(at.block)) explosives++;
        }
        final long explosiveBlocks = explosives;
        int[] b = plan.bounds();
        gm.gate().zone(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.BUILD, Dims.id(level),
                new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]});
        // A player's request below owner is charged to that player's hourly block quota.
        // The agent's own initiative below owner is charged to the agent (dropping the ticket must not lift the quota).
        java.util.UUID requester = a.caller().requester();
        return gm.submit(() -> {
            // Claims (plan 4.7): below owner, as the requester (or a stranger, unasked), on the server thread.
            if (limited) {
                String claimed = gm.claimRefusal(ua.zentix.almighty.policy.Gate.subject(buildRights), requester, level, b[0], b[2], b[3], b[5]);
                if (claimed != null) throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.CLAIMS, "Not built: " + claimed);
                // G117: a plan that fills another player's feet or head with what kills them is harm undo cannot bring
                // back (G114's test, shared with setblock, fill and clone): the owner's to decide.
                if (!smothering.isEmpty()) {
                    int[] lo = {b[0], b[1], b[2]}, hi = {b[3], b[4], b[5]};
                    java.util.Set<Long> stand = new java.util.HashSet<>();
                    ua.zentix.almighty.policy.effect.EffectReader.buried(level, requester, gm.bots()::isBotName, lo, hi, q -> stand.add(q.asLong()));
                    if (!stand.isEmpty()) {
                        // The last op at each such position decides (a room carved out of a fill leaves air), one look per
                        // op and position, never a walk of the plan on the server thread (review of #537).
                        java.util.Set<Long> fills = new java.util.HashSet<>();
                        BuildPlan<Boolean> look = BuildPlan.parse(a.array("ops"), smothering::contains,
                                Mc.minBuildHeight(level), Mc.maxBuildHeight(level) - 1, GmConfig.BUILD_MAX_BLOCKS.get());
                        for (long k : stand) {
                            net.minecraft.core.BlockPos q = net.minecraft.core.BlockPos.of(k);
                            BuildPlan.Placement<Boolean> at = look.finalAt(q.getX(), q.getY(), q.getZ());
                            if (at != null && Boolean.TRUE.equals(at.block) && (!at.keep || level.getBlockState(q).isAir())) fills.add(k);
                        }
                        var hit = ua.zentix.almighty.policy.effect.EffectReader.buried(level, requester, gm.bots()::isBotName, lo, hi,
                                q -> fills.contains(q.asLong()));
                        if (!hit.isEmpty()) {
                            throw new RpcException(403, "policy", "Not built: it would bury or burn " + String.join(", ", hit.values())
                                    + " where they stand, harm undo cannot bring back: only the owner may");
                        }
                    }
                }
                // G66: decided by kind (blocks; world.explosive for TNT, G65) where it builds, as a command's fill is.
                gm.effectDecisions().decideBuild(buildRights, a.raw(), level, new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]}, explosiveBlocks);
                // Principle 5: fire, a fluid or an explosive it places spreads, flows or explodes on later ticks, which
                // undo cannot take back (a command placing them asks the same row, Effect.spreads): an owner decides first.
                if (!spreading.isEmpty() || explosiveBlocks > 0) {
                    String why = gm.gate().unrestorableRefusal(buildRights.agent(), requester,
                            explosiveBlocks > 0 ? "world.explosive" : "blocks");
                    if (why != null) throw new RpcException(403, "policy", "Not built: it places what " + why);
                }
            }
            // Its own blocks come back on undo; what they burn, flood or blow up does not: the receipt says so.
            if (!spreading.isEmpty() || !explosive.isEmpty()) {
                ua.zentix.almighty.audit.Journal.Change c = ua.zentix.almighty.audit.Journal.current();
                if (c != null) c.unrestorable();
            }
            // Box hold (VISION V22): another request's running or recent work in this box refuses it as busy.
            gm.consistency().claim(a.caller(), a.raw(), !limited, List.of(new ua.zentix.almighty.world.Consistency.Box("build",
                    Dims.id(level), new int[]{b[0], b[1], b[2]}, new int[]{b[3], b[4], b[5]})));
            // Charged only once nothing refuses it (a busy box charges nothing).
            if (limited) gm.gate().charge(a.caller().name(), requester,
                    new ua.zentix.almighty.policy.ContentLimits.Amounts(carriedTotal.items(), plan.size(), carriedTotal.summons()), explosiveBlocks, 0);
            return BuildJob.build(level, gm.areas(), plan, CHUNK_WAIT_TICKS);
        }, waitSeconds(a));
    }

    /**
     * {@code pack} (E6.6): {@code add} stores a pack (a zip in {@code zip_base64}, or {@code files}: path → text or
     * {@code {base64}}) and makes it active for {@code players} ({@code "all"}, or names of online players; absent: the
     * requester alone), {@code remove} ends one, {@code list} shows them. The names are resolved on the server thread;
     * the document write runs on the calling thread, inside the call's change (E4.3), so its undo pops or pushes back.
     */
    static CompletableFuture<JsonElement> pack(GmServer gm, Args a) throws RpcException {
        String action = a.string("action");
        var packs = gm.packs();
        switch (action) {
            case "list" -> {
                return CompletableFuture.<JsonElement>completedFuture(packs.list());
            }
            case "remove" -> {
                return CompletableFuture.<JsonElement>completedFuture(packs.remove(a.string("name")));
            }
            case "add" -> {
                String name = a.string("name");
                byte[] zip;
                if (a.has("zip_base64") == a.has("files")) throw RpcException.badRequest("add: zip_base64 or files, one of them");
                if (a.has("zip_base64")) {
                    try {
                        zip = java.util.Base64.getDecoder().decode(a.string("zip_base64"));
                    } catch (IllegalArgumentException e) {
                        throw RpcException.badRequest("zip_base64: not base64");
                    }
                } else {
                    if (!a.raw().get("files").isJsonObject()) throw RpcException.badRequest("files: an object of path → text or {base64}");
                    zip = ua.zentix.almighty.packs.Packs.zip(a.raw().getAsJsonObject("files"));
                }
                // G92: below the owner a pack may not redefine the server's own lines (a content kind the owner lifts).
                if (a.caller().agent() != null && ua.zentix.almighty.packs.Packs.definesServerText(zip)) {
                    var rights = gm.gate().rights(a.caller(), a.raw());
                    if (rights.effective() != ua.zentix.almighty.policy.Role.OWNER && !gm.gate().contentLifted(rights).test(ua.zentix.almighty.policy.ContentLimits.SERVER_TEXT)) {
                        throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.SERVER_TEXT,
                                "Not added: the pack's language files redefine the server's own lines (almighty.* keys): prompts, facts and notices");
                    }
                }
                boolean required = a.bool("required", false);
                String prompt = a.string("prompt", null);
                // G115: the pack screen's prompt is shown as the server's own; below the owner it may not speak as it
                // (the marker, a GM's name as a speaker), as say may not.
                if (prompt != null && a.caller().agent() != null
                        && gm.gate().rights(a.caller(), a.raw()).effective() != ua.zentix.almighty.policy.Role.OWNER
                        && (ua.zentix.almighty.policy.Forgery.prefix(prompt) || ua.zentix.almighty.policy.Forgery.speaker(prompt))) {
                    throw new RpcException(403, "policy", "prompt: below the owner it may not speak as the server or a game master ("
                            + ua.zentix.almighty.act.Chat.RESERVED + ", a game master's name as a speaker)");
                }
                JsonElement who = a.raw().get("players");
                java.util.List<String> names;
                if (who == null || who.isJsonNull()) {
                    java.util.UUID requester = a.caller().requester();
                    if (requester == null) throw RpcException.badRequest("players: \"all\" or names (without a request there is no one asking)");
                    var only = java.util.Set.of(requester);
                    return CompletableFuture.<JsonElement>completedFuture(packs.add(name, zip, only, required, prompt));
                } else if (who.isJsonPrimitive() && who.getAsString().equals("all")) {
                    names = java.util.List.of();
                } else {
                    names = a.strings("players");
                    if (names.isEmpty()) throw RpcException.badRequest("players: \"all\" or at least one name");
                }
                if (names.isEmpty()) return CompletableFuture.<JsonElement>completedFuture(packs.add(name, zip, java.util.Set.of(), required, prompt));
                java.util.List<String> wanted = names;
                java.util.Set<java.util.UUID> ids;
                try {
                    // Names are read on the server thread; the pack is stored here (a large file never holds a tick).
                    ids = gm.onMain(() -> {
                        java.util.Set<java.util.UUID> out = new java.util.LinkedHashSet<>();
                        for (String n : wanted) {
                            ServerPlayer p = Mc.playerByName(gm.server(), n);
                            if (p == null) throw RpcException.notFound("No player " + n + " online");
                            out.add(p.getUUID());
                        }
                        return out;
                    }).get(MAX_WAIT, java.util.concurrent.TimeUnit.SECONDS);
                } catch (java.util.concurrent.ExecutionException e) {
                    if (e.getCause() instanceof RpcException r) throw r;
                    throw new RpcException(500, "error", String.valueOf(e.getCause()));
                } catch (InterruptedException | java.util.concurrent.TimeoutException e) {
                    throw new RpcException(504, "timeout", "The server did not answer in time");
                }
                return CompletableFuture.<JsonElement>completedFuture(packs.add(name, zip, ids, required, prompt));
            }
            default -> throw RpcException.badRequest("action: add, remove or list");
        }
    }

}
