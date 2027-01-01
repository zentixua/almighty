package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.logging.LogUtils;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import ua.zentix.almighty.bot.Bot;
import ua.zentix.almighty.bot.BotLogin;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.rules.RuleSpec;
import ua.zentix.almighty.script.Json;
import ua.zentix.almighty.script.Scripts;
import ua.zentix.almighty.view.LookView;
import ua.zentix.almighty.view.View;
import ua.zentix.almighty.work.Job;
import ua.zentix.almighty.world.Areas;
import ua.zentix.almighty.world.Dims;
import ua.zentix.almighty.world.Observe;
import ua.zentix.almighty.world.PrepareJob;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * Bridge methods. Parameters are parsed on the bridge thread; the world is read and changed on the server thread
 * ({@link GmServer#onMain}) or by a job within the tick budget. Methods with {@code wait} wait up to that many seconds
 * for job completion, then return its current description; continue with {@code job}.
 */
public final class Api {
    /**
     * The longest {@code wait} of any call, in seconds: below the bridge's 60 s for an answer and an MCP client's own
     * timeout, so a waiting call answers rather than times out ({@code events} allowed 60 and timed out).
     * Every tool's {@code wait} in tools.json says this maximum ({@code WaitTest}).
     */
    static final int MAX_WAIT = 50;
    /** Web addresses one pack's files are read from: each may keep the call waiting 20 s. */
    static final int MAX_URLS = 16;
    /** The longest a {@code gm.sync} block may hold the server thread, ms (an owner's own; below: script_ms_below_owner). */
    static final int MAX_SYNC_MS = 1_000;

    private static final Logger LOG = LogUtils.getLogger();
    /**
     * A standing feed poll: {@code events} with a {@code wait} above 0 from a reader that has every event, so it parks
     * until the feed moves. Not counted against the call rate (a standing poll returns whenever the feed
     * moves, and counted polls alone used up a token's minute); it holds a poll thread, never the server thread, and
     * that pool's size bounds how many stand. A poll that would return at once (no, stale or old {@code after}) is
     * counted, so a loop that never advances its cursor still meets the limit; so are {@code job} and {@code pending}
     * waits, which a loop on a finished job would otherwise repeat without bound.
     */
    public static boolean standingPoll(ua.zentix.almighty.stream.Streams streams, String method, JsonObject params) {
        if (!method.equals("events") || params == null) return false;
        // Read as the method reads them (a number given as text too), so a quoted poll stands as a plain one does.
        Args a = new Args(params);
        try {
            long after = a.longValue("after", -1, 0, Long.MAX_VALUE);
            return a.number("wait", 0, 0, Double.MAX_VALUE) > 0 && after >= 0 && streams.caughtUp(after);
        } catch (RpcException e) {
            return false;
        }
    }

    private Api() {}

    public static Map<String, Method> methods(GmServer gm) {
        MinecraftServer server = gm.server();
        Map<String, Method> m = new LinkedHashMap<>();
        m.put("status", a -> {
            // Concise unless detail asks for sections: only those are computed and sent.
            java.util.Set<String> detail = ApiDetail.status(a);
            // The caller's rights (with for: what that player's request allows); computed here, not on the server thread.
            JsonObject rights = a.caller().agent() == null ? null : gm.gate().describe(a.caller(), a.raw());
            // The house norms (a small file, read here, off the server thread) and the world's profile.
            JsonObject norms = detail.contains("norms") ? gm.norms().digest() : null;
            JsonObject setup = gm.setup().pending();
            return gm.onMain(() -> {
                JsonObject s = Observe.status(gm).getAsJsonObject();
                if (rights != null) s.add("rights", rights);
                if (norms != null) s.add("norms", norms);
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
                JsonObject style = ua.zentix.almighty.policy.Profiles.styleJson(profile.style());
                // Where a reply to a request belongs now (say names every audience: to/<requester> or to/@all).
                style.addProperty("reply_privately", profile.style().replyPrivately(ua.zentix.almighty.policy.Logins.players(server).size()));
                s.add("style", style);
                if (setup != null) s.add("setup", setup);
                var voice = ua.zentix.almighty.voice.Voice.of(server);
                if (voice != null) s.add("voice", voice.status());
                // How full the bridge's pools are, and what they refused since start (proven by numbers).
                ua.zentix.almighty.bridge.Bridge bridge = gm.bridge();
                if (bridge != null) s.add("bridge", bridge.saturation());
                return ApiDetail.status(s, detail);
            });
        });
        m.put("players", a -> gm.onMain(() -> Observe.players(server)));
        m.put("player", a -> {
            // Someone's own request (observe.self) sees through their eyes, where another player is observe.players, as in see.
            boolean others = seesPlayers(gm, a, "players under a player's crosshair");
            return gm.onMain(() -> Observe.player(server, a, others));
        });
        m.put("entities", a -> ApiViews.entities(gm, a));
        ApiCommands.register(gm, m);
        // Resource packs on players. add {name, zip_base64 | files, keep?, players?: "all" | [names], required?, prompt?},
        // remove {name}, read {name}, list. The state is a document (packs.json), so undo {change} of the call pops or pushes back.
        m.put("pack", a -> pack(gm, a));
        // Programs on players' clients: file on client/<name>, script {on}.
        ua.zentix.almighty.clients.ClientMethods.add(gm, m);
        m.put("pending", a -> gm.decisions().pending(a.caller().name(), a.string("id"), a.integer("wait", 0, 0, MAX_WAIT))
                .thenApply(o -> (JsonElement) o));
        ua.zentix.almighty.policy.Asked asked = new ua.zentix.almighty.policy.Asked(gm);
        m.put("asked", a -> gm.onMain(() -> asked.read(a)));
        m.put("withdraw", a -> gm.onMain(() -> asked.withdraw(a)));
        m.put("refused", a -> gm.onMain(() -> asked.refused(a)));
        m.put("blocks", a -> ApiViews.blocks(gm, a));
        m.put("map", a -> {
            // Player markers show where players are: observe.players, else bots only.
            boolean players = seesPlayers(gm, a, "players on a map");
            return ApiViews.view(gm, a, () -> ApiViews.map(gm, a).players(players ? p -> true : p -> gm.bots().of(p) != null));
        });
        m.put("look", a -> ApiViews.view(gm, a, () -> new LookView(ApiViews.used(gm, a, a.ints("from", 3)[0], a.ints("from", 3)[2], a.ints("to", 3)[0], a.ints("to", 3)[2]), a.ints("from", 3), a.ints("to", 3), LookView.Look.parse(a.string("direction")))));
        ApiHistory history = new ApiHistory(gm);
        m.put("history", history::history);
        m.put("build", a -> ApiBuild.build(gm, a));
        // A picture as the world's own maps, their ids: {picture: a media/ file, wide}.
        m.put("picture", a -> ApiPicture.maps(gm, a));
        // One file tree (memory, games, skills, notes, the manual, the catalog) beside the owner's tables.
        m.put("file", a -> gm.fileTree().call(a, gm.asker().of(a)));
        m.put("role", a -> {
            // The name lookup may ask Mojang (an unknown or stale name): here, on the bridge thread, never on the tick.
            com.mojang.authlib.GameProfile looked = ua.zentix.almighty.platform.Mc.findProfile(server, a.string("player"));
            return gm.onMain(() -> gm.roleChanges().role(a, looked));
        });
        m.put("rights", a -> {
            com.mojang.authlib.GameProfile looked = a.has("player") ? ua.zentix.almighty.platform.Mc.findProfile(server, a.string("player")) : null;
            return gm.onMain(() -> new ua.zentix.almighty.policy.rights.HeldRights(gm).read(a, looked));
        });
        m.put("grant", a -> gm.onMain(() -> gm.roleChanges().grant(a)));
        m.put("changes", a -> {
            int limit = a.integer("limit", 20, 1, 200);
            if (!a.bool("mine", false)) return CompletableFuture.completedFuture(gm.journal().list(limit));
            // mine = made for this request's player (with for), else the agent's own changes made unasked.
            java.util.UUID player = a.caller().requester();
            String agent = a.caller().name();
            return CompletableFuture.completedFuture(gm.journal().list(limit, c -> player != null
                    ? ua.zentix.almighty.audit.Journal.madeFor(c, player)
                    : !c.has("requester") && c.has("agent") && c.get("agent").getAsString().equals(agent)));
        });
        m.put("undo", a -> {
            // What others did, from the server's logging mod (#744): its own change, which this method undoes too.
            if (a.has("history")) {
                if (a.has("change")) throw RpcException.badRequest("undo: change or history, not both");
                Args rows = new Args(a.object("history"), a.caller());
                if (rows.has("page")) throw RpcException.badRequest("history: since and until, not a page");
                return gm.historyUndo().rollback(a.caller(), a.raw(), history.query(rows), waitSeconds(a));
            }
            // A journal change (any GM call or job: builds, commands, functions, scripts), conflict-aware.
            if (a.has("change") && a.raw().get("change") instanceof JsonPrimitive latest && latest.isString()
                    && latest.getAsString().equals("latest")) {
                // The requester's latest change, the one /gm undo would take (same rules after that).
                java.util.UUID player = a.caller().requester();
                if (player == null) throw RpcException.badRequest("change: \"latest\" is the requester's latest change; pass for (their ticket)");
                JsonObject c = gm.journal().latestFor(player);
                if (c == null) throw RpcException.notFound("No change made for this player to undo");
                return gm.undo().revert(c.get("id").getAsLong(), a.caller(), a.raw(), waitSeconds(a));
            }
            return gm.undo().revert(a.longValue("change", 0, 1, Long.MAX_VALUE), a.caller(), a.raw(), waitSeconds(a));
        });
        m.put("jobs", a -> {
            boolean detail = ApiDetail.job(a);
            return gm.onMain(() -> {
                boolean all = readsAll(gm, a);
                return ApiDetail.jobs(gm.jobs().describe(job -> all || answers(a, job)), detail);
            });
        });
        m.put("job", a -> {
            long id = a.integer("id", 1, Integer.MAX_VALUE);
            int wait = a.integer("wait", 0, 0, MAX_WAIT);
            boolean detail = ApiDetail.job(a);
            return gm.onMain(() -> {
                Job job = gm.jobs().get(id);
                if (job == null) throw RpcException.notFound("No job #" + id + " (the history keeps the last 50 jobs): what it changed is undone by its change id, not by the job");
                return job;
            }).thenCompose(job -> gm.await(job, wait)
                    // Somebody else's result only with the right it was read by; how far it got is anyone's to see.
                    .thenCompose(result -> gm.onMain(() -> {
                        JsonObject told = mayRead(gm, a, job) ? result.getAsJsonObject() : job.describe();
                        return answers(a, job) || readsAll(gm, a) ? told : job.forOthers(told);
                    }))
                    .thenApplyAsync(result -> ApiDetail.job(job instanceof View view ? view.attach(result) : result, detail)));
        });
        m.put("cancel", a -> {
            long id = a.integer("id", 1, Integer.MAX_VALUE);
            return gm.onMain(() -> {
                Job job = gm.jobs().get(id);
                if (job == null) throw RpcException.notFound("No job #" + id);
                gm.gate().requireEnds(a.caller(), "cancel", a.raw(), job.scope());
                gm.gate().requireOwn(a.caller(), a.raw(), job.agent(), job.requester(), job.scope(), "job #" + id);
                if (!gm.jobs().cancel(id)) throw RpcException.conflict("Job #" + id + " has already finished: " + job.state().id());
                return job.describe();
            });
        });
        m.put("area.prepare", a -> {
            int[] from = a.ints("from", 2), to = a.ints("to", 2);
            // 0 holds the area until it is released or its scope stops: work.max_chunks and max_areas_per_agent bound it.
            int ttl = a.integer("ttl_seconds", 300, 0, 3600);
            int wait = a.integer("wait", 0, 0, MAX_WAIT);
            // The chunks it loads, full height: an agent_may zone must hold them, a deny zone must not meet them.
            net.minecraft.server.level.ServerLevel al = Dims.level(server, a);
            gm.gate().zone(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.AREA, Dims.id(al),
                    new int[]{Math.min(from[0], to[0]) & ~15, Mc.minBuildHeight(al), Math.min(from[1], to[1]) & ~15},
                    new int[]{(Math.max(from[0], to[0]) & ~15) + 15, Mc.maxBuildHeight(al) - 1, (Math.max(from[1], to[1]) & ~15) + 15});
            return gm.onMain(() -> {
                // A loop of area.prepare piled up leases the tick walks.
                long maxAreas = ua.zentix.almighty.policy.PolicyNumbers.live(ua.zentix.almighty.policy.PolicyNumbers.Key.MAX_AREAS_PER_AGENT);
                if (a.caller().agent() != null && gm.areas().preparedBy(a.caller().name()) >= maxAreas) {
                    throw new RpcException(429, "areas", "Agent " + a.caller().name() + " holds " + maxAreas
                            + " prepared areas: release some (area {action: \"release\", id}); one with a time also frees itself when it runs out");
                }
                Areas.Lease lease = gm.areas().acquire(Dims.level(server, a), "area", from[0], from[1], to[0], to[1], ttl * 20L);
                lease.owner("area #" + lease.id());
                lease.agent(a.caller().name());
                lease.scope(gm.scopes().here());
                return lease;
            }).thenCompose(lease -> wait == 0
                    ? gm.onMain(lease::describe)
                    : gm.submit(() -> new PrepareJob(lease), wait).thenCompose(r -> gm.onMain(lease::describe)));
        });
        m.put("area.release", a -> {
            long id = a.integer("id", 1, Integer.MAX_VALUE);
            return gm.onMain(() -> {
                Areas.Lease lease = gm.areas().get(id);
                if (lease == null) throw RpcException.notFound("No area #" + id + " (its time may have run out, or its scope stopped)");
                // Only areas made with area.prepare: a build's or a bot's lease ends with them, and
                // releasing it under them would fail the build midway. Another agent's area needs undo.any.
                if (lease.agent() == null) throw RpcException.conflict("#" + id + " is held by " + lease.ownerName() + ": it ends with it (cancel the job)");
                gm.gate().requireEnds(a.caller(), "area.release", a.raw(), lease.scope());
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
            java.util.function.Predicate<java.util.UUID> heard = ApiStreams.heardBy(gm, a.caller());
            return gm.onMain(() -> {
                Bot bot = gm.bots().get(name);
                // What was sent to another's bot is another's lines.
                boolean lines = ua.zentix.almighty.policy.Gate.own(a.caller(), bot.spawner, bot.spawnedFor, bot.scope)
                        || gm.gate().holds(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_LINES);
                return bot.describe(after, heard, lines);
            });
        });
        m.put("bot.spawn", a -> {
            BotLogin.Spec spec = BotLogin.Spec.parse(a);
            if (spec.pos() == null && a.raw().has(ua.zentix.almighty.policy.Gate.ZONE_ONLY)) {
                throw new RpcException(403, "policy", "A bot spawned on the agent's own initiative needs pos inside its zone");
            }
            String dim = spec.dimension() == null ? "minecraft:overworld" : Dims.id(spec.dimension());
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
                    && !gm.gate().rights(a.caller(), a.raw()).owner();
            return gm.bots().spawn(metered ? spec.metered(a.caller().name()) : spec).thenApply(o -> o);
        });
        m.put("bot.remove", a -> {
            String name = a.string("name");
            return gm.onMain(() -> {
                Bot bot = gm.bots().get(name);
                gm.gate().requireEnds(a.caller(), "bot.remove", a.raw(), bot.scope);
                gm.gate().requireOwn(a.caller(), a.raw(), bot.spawner, bot.spawnedFor, bot.scope, "bot " + bot.name());
                gm.bots().remove(bot, "removed by the game master");
                JsonObject out = new JsonObject();
                out.addProperty("removed", bot.name());
                return out;
            });
        });
        m.put("bot.act", a -> gm.bots().act(a.string("name"), a.array("actions"), a.bool("replace", false), waitSeconds(a), a.raw()));
        m.put("see", a -> ApiViews.see(gm, a));
        m.put("script", a -> script(gm, a));
        m.put("rule.add", a -> addRule(gm, a, null));
        m.put("rule.set", a -> setRule(gm, a));
        m.put("rule.remove", a -> {
            // Without undo.any (an admin's by default), only rules made for you (the same player, or the same agent unasked).
            ua.zentix.almighty.rules.Declarative.Creator me = creator(gm, a);
            boolean admin = me.agent() == null || gm.gate().holds(me.doer(), ua.zentix.almighty.policy.Node.UNDO_ANY);
            return gm.onMain(() -> gm.rules().remove(a, c -> {
                gm.gate().requireEnds(a.caller(), "rule.remove", a.raw(), c.scope());
                return admin || sameCreator(c, me, a.caller().mind());
            }));
        });
        m.put("rules", a -> {
            // Yours (every rule for an admin), and every rule that takes people's lines: who routes whose lines.
            ua.zentix.almighty.rules.Declarative.Creator me = creator(gm, a);
            boolean admin = me.agent() == null || gm.gate().holds(me.doer(), ua.zentix.almighty.policy.Node.UNDO_ANY);
            String query = a.string("query", null);
            boolean detail = a.bool("detail", false);
            return gm.onMain(() -> {
                JsonArray all = gm.rules().describe(c -> admin || sameCreator(c, me, a.caller().mind()), detail);
                if (query == null) return all;
                // query: the rules whose name holds it (a cut list names this as the way to the rest).
                JsonArray out = new JsonArray();
                for (JsonElement r : all) {
                    if (r instanceof JsonObject o && o.has("name") && o.get("name").getAsString().contains(query)) out.add(r);
                }
                return out;
            });
        });
        // The ownership tree: scope.open, scope.use, scopes, scope.pause|resume|stop|undo.
        ua.zentix.almighty.scope.ScopeMethods.add(gm, m);
        m.put("event.types", a -> {
            String query = a.string("query", "");
            int limit = a.integer("limit", 50, 1, 500);
            var events = ua.zentix.almighty.platform.Platform.get().events();
            JsonObject out = new JsonObject();
            // How many there are beside those shown: a list cut in silence reads as all of them.
            out.addProperty("matched", events.matched(query));
            out.add("types", Json.from(events.search(query, limit)));
            return CompletableFuture.completedFuture(out);
        });
        m.put("audit", a -> {
            int limit = a.integer("limit", 50, 1, 1000);
            String agent = a.string("agent", null), method = a.string("method", null);
            return CompletableFuture.completedFuture(gm.audit().recent(limit, e ->
                    (agent == null || e.get("agent").getAsString().equals(agent))
                            && (method == null || e.get("method").getAsString().equals(method))));
        });
        ApiStreams.register(gm, m);
        // The minds and the host protocol.
        ua.zentix.almighty.mind.MindMethods.add(gm, m);
        ua.zentix.almighty.mind.Drops.hold(m, gm.minds()::hidden);
        return m;
    }

    /**
     * The same rule creator: the same player, or the same agent unasked (the owner's rules are nobody's below admin);
     * and a mind's own rules, whoever it made them for, are the calling mind's whether or not this call names a person
     * (a mind listed none of the rules it had just made for its person, and could not remove them).
     */
    public static boolean sameCreator(ua.zentix.almighty.rules.Declarative.Creator c, ua.zentix.almighty.rules.Declarative.Creator me, String callerMind) {
        if (c.agent() == null) return false;
        if (c.agent().equals(me.agent()) && ua.zentix.almighty.scope.ScopePaths.ofMind(c.scope(), callerMind)) return true;
        return java.util.Objects.equals(c.player(), me.player()) && (me.player() != null
                || c.agent().equals(me.agent()) && java.util.Objects.equals(c.mind(), me.mind()));
    }

    /**
     * Who a rule is for: the console or internal caller (the owner), the requester of this call, or the agent unasked;
     * in the scope the call acts in (a stop or pause of it reaches the rule).
     */
    public static ua.zentix.almighty.rules.Declarative.Creator creator(GmServer gm, Args a) throws RpcException {
        String scope = gm.scopes().here();
        if (a.caller().agent() == null) return ua.zentix.almighty.rules.Declarative.Creator.OWNER.in(scope);
        ua.zentix.almighty.policy.Gate.Rights r = gm.gate().rights(a.caller(), a.raw());
        return (r.ticket() == null ? new ua.zentix.almighty.rules.Declarative.Creator(r.agent(), null, null)
                : new ua.zentix.almighty.rules.Declarative.Creator(r.agent(), r.ticket().player(), r.ticket().name())).in(scope).through(gm.lines().limits(a.caller(), r.agent()));
    }

    /**
     * Who a rule kept for the server acts for: the same person through the same agent, but no mind and no scope of this
     * world. Both end with the map (a mind that is not live has no rights, so on the next map the rule would wait for a
     * mind to open), and the rule does not. It joins the agent's root, which the owner's {@code /almighty stop} reaches. A mind
     * whose opener took rights away keeps none: the rule would outlive what was taken.
     */
    private static ua.zentix.almighty.rules.Declarative.Creator keptForServer(GmServer gm, Args a, ua.zentix.almighty.rules.Declarative.Creator c) throws RpcException {
        gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.RULES_SERVER, "a rule kept for the server outlives this world");
        ua.zentix.almighty.mind.Minds.Caps caps = a.caller().mind() == null ? null : gm.minds().caps(a.caller().mind());
        // Every drop, a file:<path> too, which the gate's own set leaves out; and the drops of the mind whose note this call serves.
        // The agents the words came through go with the rule.
        boolean less = caps != null && !caps.drop().isEmpty()
                || a.caller().acts() != null && a.caller().acts().stream().anyMatch(by -> !by.drop().isEmpty());
        if (less) {
            throw new RpcException(403, "policy", "This work is for a mind held to less than the person's own rights, and a rule kept for the server would outlive that: the person asks for it themself, or whoever opened the mind");
        }
        return c.in("agent:" + (c.agent() != null ? c.agent() : ua.zentix.almighty.bridge.Agents.RESERVED));
    }

    private static CompletableFuture<JsonElement> addRule(GmServer gm, Args a, RuleSpec from) throws RpcException {
        return addRule(gm, a, from, true, true);
    }

    /** A new rule, or {@code from} with what the call changed ({@code a} holds the whole of it); {@code lives}, {@code on}: its {@code ttl_hours}, its {@code on} are among that. */
    private static CompletableFuture<JsonElement> addRule(GmServer gm, Args a, RuleSpec from, boolean lives, boolean on) throws RpcException {
        // Bound to its creator: the requester, or the agent unasked; the owner's rules have no TTL.
        // An admin's one-call approval is never turned into a standing rule bound to that admin.
        ua.zentix.almighty.policy.Confirmations.Pending approving = ua.zentix.almighty.policy.Confirmations.running();
        if (approving != null && approving.kind == ua.zentix.almighty.policy.Confirmations.Kind.ADMIN && a.caller().agent() != null) {
            throw new RpcException(403, "policy", "A rule cannot be made through an admin's approval: rules act for their own creator");
        }
        // A change leaves the scope it is in; whom it acts for is who makes the change (setRule).
        ua.zentix.almighty.rules.Declarative.Creator creator = from != null ? from.creator().through(creator(gm, a).via()) : creator(gm, a);
        if (RuleSpec.Keep.of(a.raw()) == RuleSpec.Keep.SERVER) creator = keptForServer(gm, a, creator);
        boolean owner = creator.agent() == null || gm.gate().role(creator.doer()) == ua.zentix.almighty.policy.Role.OWNER;
        // Only the owner's rule files are rules from a file (rules/RuleFiles): a call never makes one.
        a.raw().remove("file");
        RuleSpec spec = from == null ? RuleSpec.parse(a, creator, owner, System.currentTimeMillis()) : RuleSpec.changed(from.of(creator), a, owner, System.currentTimeMillis(), on, lives);
        try {
            mayAdd(gm, a, creator, owner, spec);
        } catch (RpcException | RuntimeException e) {
            spec.close();
            throw e;
        }
        ua.zentix.almighty.rules.Declarative.Creator mine = creator;
        String narrower = from == null || owner || gm.gate().role(creator.doer()).atLeast(gm.gate().role(from.creator().doer())) ? null
                : "from now on this rule does no more than agent " + String.join(", ", creator.via().stream().sorted().toList()) + " may, through which the change came;"
                + " rule.add under the same name, asked for directly, gives it its person's own rights again";
        boolean admin = owner || gm.gate().holds(creator.doer(), ua.zentix.almighty.policy.Node.UNDO_ANY);
        java.util.List<String> templates = new java.util.ArrayList<>();
        // At the owner's level unasked, the templates meet the owner's line (EffectDecisions.ownersLineOfRule).
        if (!owner || creator.agent() != null && (creator.player() == null || !gm.gate().dropped(creator.mind()).isEmpty())) {
            for (ua.zentix.almighty.rules.Declarative.Action c : spec.decl().actions("command")) templates.add(c.text());
        }
        String note;
        try {
            note = ua.zentix.almighty.rules.NeverFires.note(gm.streams(), spec, ApiStreams.reader(gm, a));
        } catch (RpcException | RuntimeException e) {
            spec.close();
            throw e;
        }
        return gm.<JsonElement>onMain(() -> {
            // By effect, each command template is decided as the creator now (a kind they lack is refused at add).
            if (!templates.isEmpty()) gm.effectDecisions().decideRuleTemplates(mine, templates);
            String unread = gm.ruleActions().mayAsk(spec);
            JsonObject out = from != null ? gm.rules().change(from, spec) : gm.rules().add(spec, c -> admin || sameCreator(c, mine, a.caller().mind()));
            String notes = java.util.stream.Stream.of(note, unread, narrower).filter(java.util.Objects::nonNull).collect(java.util.stream.Collectors.joining("; "));
            if (!notes.isEmpty()) out.addProperty("note", notes);
            return out;
        }).whenComplete((added, refused) -> {
            if (refused != null) spec.close();
        });
    }

    /** What a change may give anew: all {@code rule.set} takes but the name. */
    private static final java.util.List<String> RULE_FIELDS = ua.zentix.almighty.policy.Methods.takes("rule.set").stream().filter(k -> !k.equals("name")).toList();

    /** {@code rule.set}: the rule {@code name} with some fields given anew, null taking one away; the rest, its count and its time stay. {@code paused} alone leaves its programs under way. */
    private static CompletableFuture<JsonElement> setRule(GmServer gm, Args a) throws RpcException {
        String name = a.string("name");
        JsonObject given = a.raw();
        java.util.List<String> changed = given.keySet().stream().filter(RULE_FIELDS::contains).toList();
        if (changed.isEmpty()) throw RpcException.badRequest("rule set: the fields to change, such as paused: true or limit: 5 (null takes one away)");
        ua.zentix.almighty.rules.Declarative.Creator me = creator(gm, a);
        boolean admin = me.agent() == null || gm.gate().holds(me.doer(), ua.zentix.almighty.policy.Node.UNDO_ANY);
        if (changed.equals(java.util.List.of("paused"))) {
            boolean on = !given.get("paused").isJsonNull() && a.bool("paused", false);
            // Whoever may remove it may let it rest.
            return gm.onMain(() -> gm.rules().pause(name, on, c -> admin || sameCreator(c, me, a.caller().mind())));
        }
        // The changed rule acts with its creator's rights, so only a call with the very same makes it: this person through this agent and this
        // mind. A mind that made it for one person and serves another now is not that. A rule kept for the server is of no mind
        // (keptForServer refuses a mind held to less).
        RuleSpec from;
        try {
            from = gm.onMain(() -> {
                RuleSpec now = gm.rules().given(name, c -> true);
                ua.zentix.almighty.rules.Declarative.Creator c = now.creator();
                boolean same = java.util.Objects.equals(c.agent(), me.agent()) && java.util.Objects.equals(c.player(), me.player())
                        && (now.keep() == RuleSpec.Keep.SERVER || java.util.Objects.equals(c.mind(), me.mind()));
                if (!same) {
                    throw new RpcException(403, "policy", "Rule " + name + " was made for " + c.describe() + ", and this call is for " + me.describe()
                            + ": only the first changes it. Whoever may remove it may let it rest (paused alone)");
                }
                return now;
            // Off the server thread from here: its scripts are compiled anew.
            }).join();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException refused) throw refused;
            throw e;
        }
        JsonObject whole = from.params().deepCopy();
        for (String k : java.util.List.of("creator", "expires", "file")) whole.remove(k);
        for (String k : changed) {
            if (given.get(k).isJsonNull()) whole.remove(k);
            else whole.add(k, given.get(k));
        }
        for (String k : java.util.List.of("for", "scope")) if (given.has(k)) whole.add(k, given.get(k));
        return addRule(gm, new Args(whole, a.caller()), from, given.has("ttl_hours"), given.has("on"));
    }

    /** What a new rule needs beside {@code rules}: refuses it where its creator lacks a right its actions use. */
    private static void mayAdd(GmServer gm, Args a, ua.zentix.almighty.rules.Declarative.Creator creator, boolean owner, RuleSpec spec) throws RpcException {
        // The owner's line (hard limits): an agent at the owner's level unasked makes no rule with a script.
        if (owner && spec.decl().scripts() && a.caller().agent() != null
                && gm.effectDecisions().unaskedOwner(gm.gate().rights(a.caller(), a.raw()))) {
            throw ua.zentix.almighty.policy.effect.EffectDecisions.codeRefused("A rule with a script", a.caller().name());
        }
        java.util.Set<String> dropped = gm.gate().dropped(creator.mind());
        if (spec.decl().scripts() && dropped.contains(ua.zentix.almighty.policy.Node.ENGINE.kind())) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.ENGINE, "a rule with a script");
        if (spec.decl().sets() && dropped.stream().anyMatch(ua.zentix.almighty.policy.effect.Kinds.DROPPABLE::contains)) {
            throw new RpcException(403, "policy", "alter: giving an event's property a value may be any kind of effect. " + ua.zentix.almighty.policy.Gate.DROPPED);
        }
        if (!owner) {
            // Taking a person's lines: their own (the rule made for their request); one person's whose live lines
            // grant (their join, policy/Grants.LINES) reaches the creator's scope or mind, which also covers where
            // those lines say they stand; else observe.lines (an admin's). A refusal names the person first.
            String claimed = spec.claim() ? ((ua.zentix.almighty.rules.Trigger.Stream) spec.trigger()).person() : null;
            boolean joined = claimed != null && gm.ruleActions().linesGranted(creator, claimed);
            try {
                if (spec.claim() && !joined && (claimed == null || creator.name() == null || !claimed.equalsIgnoreCase(creator.name()))) {
                    gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_LINES, "a rule that takes other people's lines");
                }
                // Event fields that carry players' names and places: observe.players.
                if (spec.writesFields() && !joined) {
                    gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.OBSERVE_PLAYERS,
                            "a rule that hands on event fields shows where players are");
                }
            } catch (RpcException e) {
                if (claimed != null && e.status() == 403) {
                    throw ua.zentix.almighty.policy.Grants.linesFrom(e, claimed,
                            creator.mind() != null ? "mind " + creator.mind() : creator.scope() != null ? "scope " + creator.scope() : "this game master");
                }
                throw e;
            }
            if (spec.decl().cancels() && spec.trigger() instanceof ua.zentix.almighty.rules.Trigger.Bus b
                    && !ua.zentix.almighty.rules.Declarative.placed(b.event().type())) {
                gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.RULES_EVERYWHERE,
                        spec.on() + " has no place in the world: a rule that cancels or alters it does so everywhere");
            }
            if (spec.decl().sets()) {
                throw new RpcException(403, "policy", "alter: a rule made below the owner only takes elements out of an event's lists ({\"remove\": condition}); giving a property a value is the owner's");
            }
            if (spec.decl().cancels()) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.BUILD, "a rule that cancels or alters an event acts where its creator may build");
            if (spec.decl().saysToAll(creator)) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.SPEAK_ALL, "a rule that speaks to anyone but its creator");
            if (!spec.decl().actions("deliver").isEmpty() || !spec.decl().actions("say").isEmpty()) {
                gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.SPEAK_REPLY, "a rule that hands events to a mind or speaks");
            }
            // Also of a change that leaves the script it has: it would be held at its first fire.
            if (spec.scripts()) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.ENGINE, "a rule with a script");
            if (!spec.decl().files().isEmpty()) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.KNOWLEDGE, "a rule that reads files");
            if (!spec.decl().actions("file").isEmpty()) gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.FILES_WRITE, "a rule that writes files");
            // The same shown-text check as the GM's own say (#593), again when the rule fires (RuleActions.say).
            for (ua.zentix.almighty.rules.Declarative.Action s : spec.decl().actions("say")) {
                for (JsonElement d : s.deliveries()) {
                    if (d.getAsJsonObject().get("buttons") != null) throw new RpcException(403, "policy", "A rule below the owner sends no buttons (a click runs as whoever clicks)");
                    if (!(d.getAsJsonObject().get("text") instanceof com.google.gson.JsonPrimitive t)) continue;
                    String forged = ua.zentix.almighty.policy.Forgery.text(t.getAsString());
                    if (forged != null) throw new RpcException(403, "policy", "Rule text: " + forged);
                }
            }
            if (spec.commands()) {
                // The same checks a command call gets below owner, on the template (fields fill only plain names and
                // numbers): the forgery guard and the decision by effect, on the server thread (decideRuleTemplates).
                gm.gate().require(a.caller(), a.raw(), ua.zentix.almighty.policy.Node.COMMAND, "a rule that runs commands or asks the world as one does");
            }
        }
    }

    /**
     * A Groovy script as a job: compiled here on the bridge thread, run on its own thread
     * ({@code script/ScriptWorkers}), never the server's. Its world access is the caller's tools ({@code gm.call}, as this
     * call's caller, journaled into this call's change), and the owner's {@code gm.sync} blocks on the server thread under
     * {@code sync_ms}. Answers the result when the script ends within {@code wait} seconds, else the job (its {@code
     * calls} and {@code output} so far); {@code job {id}} follows it, {@code cancel} or a scope stop ends it. The full code
     * is logged at INFO, a file's by its path and version ({@link #scriptFile} read it).
     */
    private static CompletableFuture<JsonElement> script(GmServer gm, Args a) throws RpcException {
        if (!GmConfig.SCRIPTS_ENABLED.get()) throw Scripts.disabled();
        // A script by name: the owner's file, run only while its hash matches the owner's approval.
        boolean named = !a.has("code") && a.has("name");
        String scriptName = named ? a.string("name") : null;
        if (named && !scriptName.matches("[a-z0-9_-]{1,40}")) throw RpcException.badRequest("name: lowercase letters, digits, - and _");
        String code = named ? gm.files().scripts().code(scriptName) : a.string("code");
        if (code.length() > Scripts.MAX_SCRIPT) throw RpcException.badRequest("code: at most " + Scripts.MAX_SCRIPT / 1024 + " KB");
        int syncMs = a.integer("sync_ms", 50, 1, MAX_SYNC_MS);
        int timeoutS = a.integer("timeout_s", 0, 0, 86_400);
        int wait = waitSeconds(a);
        // Game objects (gm.sync) are the owner's: an owner's call, the console, or a script the owner approved. Below the
        // owner an approved script's sync blocks hold the tick for at most the owner's default (policy.toml [defaults]
        // script_ms_below_owner).
        // The owner's line (hard limits): an agent at the owner's level unasked runs its code as below the owner (no
        // gm.sync, its calls decided as every call is), since what it read could be anyone's words.
        ua.zentix.almighty.policy.Gate.Rights scriptRights = a.caller().agent() == null ? null : gm.gate().rights(a.caller(), a.raw());
        boolean ownerCall = scriptRights == null || scriptRights.owner() && !gm.effectDecisions().unaskedOwner(scriptRights);
        int belowOwner = (int) ua.zentix.almighty.policy.PolicyNumbers.live(ua.zentix.almighty.policy.PolicyNumbers.Key.SCRIPT_MS_BELOW_OWNER);
        boolean capped = named && !ownerCall && syncMs > belowOwner;
        if (capped) syncMs = belowOwner;
        if (!ownerCall && !named && ua.zentix.almighty.script.ScriptGuard.syncs(code)) {
            throw new RpcException(403, "owner_only", "gm.sync is the owner's: only the owner's code touches game objects directly. Reach"
                    + " the world through gm.call('<tool>', [...]) and gm.command('...'), or ask the owner to approve the script"
                    + " (/almighty script approve <name>) and run it by name");
        }
        if (!ownerCall) liveScripts(gm, a);
        Object args = a.has("args") ? Json.toJava(a.raw().get("args")) : new LinkedHashMap<String, Object>();
        Scripts.Compiled compiled;
        try {
            compiled = Scripts.compile("script", code, syncMs, true);
        } catch (Scripts.CompileError e) {
            JsonObject out = new JsonObject();
            out.addProperty("ok", false);
            out.addProperty("error", "Script failed to compile: " + e.getMessage());
            return CompletableFuture.completedFuture(out);
        }
        if (named) LOG.info("GM: approved script {}", scriptName);
        else if (a.has("path")) LOG.info("GM: script {} ({})", a.string("path"), a.string("version", "?"));
        else LOG.info("GM: script\n{}", code);
        Map<String, Object> vars = new java.util.HashMap<>();
        vars.put("args", args);
        // An approved script is the owner's code: its calls run with the owner's rights, and requester says who asked.
        if (named) vars.put("requester", a.caller().requester() == null ? null : a.caller().requester().toString());
        // An approved script's calls are the owner's (INTERNAL); any other's are for whom it was asked for, whatever
        // arrives while it runs, with the rights they hold at each call.
        var again = named ? null : ua.zentix.almighty.policy.Confirmations.running();
        // The console runs an allowed call in-process: its script is still the agent's that asked.
        ua.zentix.almighty.bridge.Caller by = again == null ? a.caller() : again.caller.withRequester(a.caller().requester());
        ua.zentix.almighty.bridge.Caller calls = named ? ua.zentix.almighty.bridge.Caller.INTERNAL
                : by.acts() != null ? by : by.withActs(asked(gm, a), by.requester());
        // gm.sync: the owner's code, approved by name or just now; else only while whoever it runs for is an owner.
        java.util.function.BooleanSupplier sync = named || again != null || calls.agent() == null ? () -> named || ownerCall
                : () -> ownerNow(gm, calls);
        int cap = syncMs;
        CompletableFuture<JsonElement> out;
        try {
            out = gm.submit(() -> {
                if (!ownerCall) gm.charges().chargeCounters(a.caller().name(), a.caller().requester(), Map.of("code", 1L));
                return new ua.zentix.almighty.script.ScriptJob(gm, compiled, vars, calls, sync, cap, timeoutS);
            }, wait);
        } catch (RuntimeException e) {
            compiled.close();
            throw e;
        }
        // Not admitted (too many jobs): the job never ran, so its classes unload here.
        out = out.whenComplete((v, e) -> {
            if (e != null) compiled.close();
        });
        if (!capped) return out;
        return out.thenApply(v -> {
            if (!(v instanceof JsonObject o)) return v;
            JsonObject marked = o.deepCopy();
            marked.addProperty("sync_ms", belowOwner);
            return marked;
        });
    }

    /** The methods whose {@code code} may come from a file ({@link #scriptFile}). */
    public static final java.util.Set<String> SCRIPTS = java.util.Set.of("script", "client.run");

    /**
     * A {@code script {path}} call with the file's text as its {@code code}, read as the caller ({@code file} read, its
     * readers and drops) before any check: the deny list, a question to a person and the run all see this one text, and
     * {@code path} and {@code version} stay in the call for the audit. The caller names the {@code version} it knows, as
     * {@code base} of a file write: a text somebody changed since is not its code and does not run. An allowed question runs again with the text asked about.
     * The same for code run once on a client ({@code client.run}).
     */
    public static JsonObject scriptFile(GmServer gm, ua.zentix.almighty.bridge.Caller caller, String method, JsonObject p) throws RpcException {
        var again = ua.zentix.almighty.policy.Confirmations.running();
        if (p.has("code") && again != null && again.method.equals(method)) return p;
        if (p.has("code") || p.has("name")) throw RpcException.badRequest(method + ": exactly one of code" + (method.equals("script") ? ", path or name" : " or path"));
        JsonObject read = new JsonObject();
        read.addProperty("action", "read");
        read.add("path", p.get("path"));
        if (p.has("for")) read.add("for", p.get("for"));
        CompletableFuture<JsonElement> answer = gm.dispatch().invoke(caller, "file", read);
        // The manual (notes/) comes from the server thread: a call made on that thread would wait for itself.
        if (!answer.isDone() && gm.server().isSameThread()) throw RpcException.badRequest("path: " + p.get("path") + " cannot be read from here; keep the script outside notes/");
        JsonObject file;
        try {
            file = answer.join().getAsJsonObject();
        } catch (java.util.concurrent.CompletionException e) {
            if (e.getCause() instanceof RpcException r) throw r;
            throw e;
        }
        if (!file.has("text") || !file.has("version")) throw RpcException.badRequest("path: " + p.get("path") + " has no text to run");
        String known = p.get("version") instanceof com.google.gson.JsonPrimitive v ? v.getAsString() : "";
        String now = file.get("version").getAsString();
        if (known.isEmpty()) throw RpcException.badRequest("version: which text of the file to run, as file write or file read answered it");
        // The whole version, never a prefix as base takes: it pins the code that runs.
        if (!now.equals(known)) {
            throw RpcException.conflict(p.get("path") + " is not version " + known + " (a version is given whole): not run; it is " + now + " now. Read it before you run it")
                    .detail("version", now);
        }
        JsonObject out = new JsonObject();
        // First, so the audit's clipped text always names them.
        out.add("path", p.get("path"));
        out.add("version", file.get("version"));
        out.add("code", file.get("text"));
        for (var e : p.entrySet()) if (!out.has(e.getKey())) out.add(e.getKey(), e.getValue());
        return out;
    }

    private static boolean ownerNow(GmServer gm, ua.zentix.almighty.bridge.Caller caller) {
        try {
            var r = gm.gate().rights(caller, new JsonObject());
            return r.owner() && !gm.effectDecisions().unaskedOwner(r);
        } catch (RpcException e) {
            return false;
        }
    }

    /** Whom an agent's script is for: the person of its ticket, or of the request an approval runs again; null: unasked. */
    private static java.util.List<ua.zentix.almighty.policy.Gate.Actor> asked(GmServer gm, Args a) throws RpcException {
        var again = ua.zentix.almighty.policy.Confirmations.running();
        if (again != null) {
            // Its ticket may have ended while it waited; whoever approved it, the console too, lent this call their rights,
            // not the calls its script makes.
            return again.requester == null ? null : java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(again.requester, again.requesterName));
        }
        String line = a.string("for", null);
        if (line == null) return null;
        var t = gm.tickets().check(line, a.caller().name());
        return java.util.List.of(new ua.zentix.almighty.policy.Gate.Actor(t.player(), t.name()));
    }

    /**
     * Below the owner, how many scripts one person's requests (or the agent's own, unasked) may run at once: the rights
     * table's {@code live_scripts} row (a profile's {@code [limits]}); none: only the job bounds and {@code scripts.threads}.
     */
    private static void liveScripts(GmServer gm, Args a) throws RpcException {
        Integer cap = null;
        for (var h : gm.charges().amounts(a.caller().name(), a.caller().requester()).values()) {
            if (h.type().equals("live") && h.counter().equals("live_scripts")) cap = (int) Math.min(Integer.MAX_VALUE, h.n());
        }
        if (cap == null) return;
        int limit = cap;
        java.util.UUID requester = a.caller().requester();
        String agent = a.caller().name();
        long running = gm.onMain(() -> gm.jobs().active().stream().filter(j -> j.kind().equals("script") && agent.equals(j.agent())
                && java.util.Objects.equals(requester, j.requester())).count()).join();
        if (running >= limit) {
            RpcException e = new RpcException(429, "limit", limit + " scripts running at once " + (requester == null ? "for the agent's own work"
                    : "for one player's requests") + " is this server's limit (" + running + " running): wait for one (job {id, wait}) or cancel it");
            e.detail("limit", new com.google.gson.JsonPrimitive(limit));
            throw e;
        }
    }

    /** Whether the caller is told what this job read and printed as whoever it was made for. */
    private static boolean answers(Args a, Job job) {
        return ua.zentix.almighty.policy.Gate.answers(a.caller().name(), a.caller().requester(), a.caller().mind(), job.agent(), job.requester(), job.scope());
    }

    /** The console and the owner are told what anybody's work read. */
    private static boolean readsAll(GmServer gm, Args a) throws RpcException {
        return a.caller().agent() == null || gm.gate().rights(a.caller(), a.raw()).owner();
    }

    /** Whether the caller may read what {@code job} answered: who started it, whoever has the right it was read by, the owner. */
    private static boolean mayRead(GmServer gm, Args a, Job job) throws RpcException {
        if (job.payloadNeeds() == null && !job.payloadOwn()) return true;
        if (answers(a, job)) return true;
        if (job.payloadOwn()) return readsAll(gm, a);
        return gm.gate().lacking(a.caller(), a.raw(), job.payloadNeeds()).isEmpty();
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
     * {@code pack}: {@code add} stores a pack (a zip in {@code zip_base64}, or {@code files}: path → text or
     * {@code {base64}}) and makes it active for {@code players} ({@code "all"}, or names of online players; absent: the
     * requester alone; with {@code keep}, whoever has the pack now), {@code keep} adds the files to the pack of that
     * name instead of replacing it, {@code remove} ends one, {@code list} shows them, {@code read} one with its files. The names are resolved on the server thread;
     * the document write runs on the calling thread, inside the call's change, so its undo pops or pushes back.
     */
    static CompletableFuture<JsonElement> pack(GmServer gm, Args a) throws RpcException {
        String action = a.string("action");
        var packs = gm.packs();
        switch (action) {
            case "list" -> {
                return CompletableFuture.<JsonElement>completedFuture(packs.list());
            }
            case "read" -> {
                return CompletableFuture.<JsonElement>completedFuture(packs.read(a.string("name")));
            }
            case "remove" -> {
                return CompletableFuture.<JsonElement>completedFuture(packs.remove(a.string("name")));
            }
            case "add" -> {
                String name = a.string("name");
                byte[] zip;
                // The files to put into the pack there is (null: a file to take out), or null to write the pack whole.
                java.util.Map<String, byte[]> into = null;
                if (a.has("zip_base64") == a.has("files")) throw RpcException.badRequest("add: zip_base64 or files, one of them");
                if (a.has("zip_base64") && a.bool("keep", false)) throw RpcException.badRequest("keep goes with files");
                if (a.has("zip_base64")) {
                    try {
                        zip = java.util.Base64.getDecoder().decode(a.string("zip_base64"));
                    } catch (IllegalArgumentException e) {
                        throw RpcException.badRequest("zip_base64: not base64");
                    }
                } else {
                    if (!a.raw().get("files").isJsonObject()) throw RpcException.badRequest("files: an object of path → text, {url}, {file} or {base64}");
                    boolean keep = a.bool("keep", false);
                    int[] urls = {0};
                    // One picture under many names is read once.
                    java.util.Map<String, byte[]> read = new java.util.HashMap<>();
                    var entries = ua.zentix.almighty.packs.Packs.entries(a.raw().getAsJsonObject("files"), keep, (what, o) -> {
                        if (o.has("url") && ++urls[0] > MAX_URLS) {
                            throw RpcException.badRequest("files: one call reads at most " + MAX_URLS + " web addresses: write the others under media/ first and name them {file: \"media/<name>\"}");
                        }
                        String file = o.size() == 1 ? ua.zentix.almighty.platform.JsonFields.string(o, "file") : null;
                        if (file == null) return gm.media().given(a, what, o).bytes();
                        if (!read.containsKey(file)) read.put(file, gm.fileTree().bytes(file, gm.asker().of(a)));
                        return read.get(file);
                    });
                    if (keep) into = entries;
                    zip = ua.zentix.almighty.packs.Packs.zip(entries);
                }
                // Below the owner a pack may not redefine the server's own lines (a content kind the owner lifts).
                if (a.caller().agent() != null && ua.zentix.almighty.packs.Packs.definesServerText(zip)) {
                    var rights = gm.gate().rights(a.caller(), a.raw());
                    if (!rights.owner() && !gm.gate().contentLifted(rights).test(ua.zentix.almighty.policy.ContentLimits.SERVER_TEXT)) {
                        throw ua.zentix.almighty.policy.ContentLimits.refusal(ua.zentix.almighty.policy.ContentLimits.SERVER_TEXT,
                                "Not added: the pack's language files redefine the server's own lines (almighty.* keys): prompts, facts and notices");
                    }
                }
                Boolean required = a.has("required") ? a.bool("required", false) : null;
                String prompt = a.string("prompt", null);
                // The pack screen's prompt is shown as the server's own; below the owner it may not speak as it
                // (the marker, a GM's name as a speaker), as say may not.
                String forged = prompt == null || a.caller().agent() == null
                        || gm.gate().rights(a.caller(), a.raw()).owner()
                        ? null : ua.zentix.almighty.policy.Forgery.text(prompt);
                if (forged != null) throw new RpcException(403, "policy", "prompt: " + forged);
                JsonElement who = a.raw().get("players");
                java.util.List<String> names;
                if (who == null || who.isJsonNull()) {
                    return CompletableFuture.<JsonElement>completedFuture(packs.add(name, zip, into, null, a.caller().requester(), required, prompt));
                } else if ("all".equals(ua.zentix.almighty.platform.JsonFields.string(who))) {
                    names = java.util.List.of();
                } else {
                    names = a.strings("players");
                    if (names.isEmpty()) throw RpcException.badRequest("players: \"all\" or at least one name");
                }
                if (names.isEmpty()) return CompletableFuture.<JsonElement>completedFuture(packs.add(name, zip, into, java.util.Set.of(), null, required, prompt));
                java.util.List<String> wanted = names;
                java.util.Set<java.util.UUID> ids;
                try {
                    // Names are read on the server thread; the pack is stored here (a large file never holds a tick).
                    ids = gm.onMain(() -> {
                        java.util.Set<java.util.UUID> out = new java.util.LinkedHashSet<>();
                        for (String n : wanted) {
                            ServerPlayer p = ua.zentix.almighty.policy.Logins.byName(gm.server(), n);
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
                return CompletableFuture.<JsonElement>completedFuture(packs.add(name, zip, into, ids, null, required, prompt));
            }
            default -> throw RpcException.badRequest("action: add, remove, read or list");
        }
    }

}
