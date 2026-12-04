package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerLevel;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.act.Chat;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.building.BuildJob;
import ua.zentix.almighty.knowledge.Knowledge;
import ua.zentix.almighty.knowledge.Notes;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.rules.Rules;
import ua.zentix.almighty.script.Json;
import ua.zentix.almighty.script.ScriptApi;
import ua.zentix.almighty.script.Scripts;
import ua.zentix.almighty.view.BlockText;
import ua.zentix.almighty.view.LookView;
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
    static JsonObject withProfile(GmServer gm, JsonObject rights) {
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
        ApiCommands.register(gm, m);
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
            return ApiViews.view(gm, a, () -> ApiViews.map(server, a).players(players ? p -> true : p -> gm.bots().of(p) != null));
        });
        m.put("look", a -> ApiViews.view(gm, a, () -> new LookView(Dims.level(server, a), a.ints("from", 3), a.ints("to", 3), LookView.Look.parse(a.string("look")))));
        m.put("build", a -> ApiBuild.build(gm, a));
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
            java.util.function.Predicate<java.util.UUID> heard = ApiRequests.heardBy(gm, a.caller());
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
        m.put("see", a -> ApiViews.see(gm, a));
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
                java.util.function.Predicate<java.util.UUID> heard = ApiRequests.heardBy(gm, a.caller());
                // Who each kept message belongs to now, decided once per read under the feed lock (review of #105).
                java.util.Map<JsonObject, String> moved = new java.util.IdentityHashMap<>();
                java.util.function.Predicate<JsonObject> mineNow = ApiRequests.holders(gm, me, moved);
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
        ApiRequests.register(gm, m);
        return m;
    }

    /** A lane name: lowercase letters, digits, - and _. */
    static String lane(Args a, String fallback) throws RpcException {
        String lane = a.string("lane", fallback);
        if (lane != null && !lane.matches("[a-z0-9_-]{1,32}")) throw RpcException.badRequest("lane: lowercase letters, digits, - and _ (talk, master …)");
        return lane;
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

    /** Whether this call may read the audit (node audit); in-process calls may. */
    static boolean mayAudit(GmServer gm, Args a) {
        try {
            gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.AUDIT, "friction");
            return true;
        } catch (RpcException e) {
            return false;
        }
    }

    /** Whether this call may see where other players are (observe.players); in-process calls may. */
    static boolean seesPlayers(GmServer gm, Args a, String why) {
        try {
            gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS, why);
            return true;
        } catch (RpcException e) {
            return false;
        }
    }

    static int waitSeconds(Args a) throws RpcException {
        return a.integer("wait", 30, 0, MAX_WAIT);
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
