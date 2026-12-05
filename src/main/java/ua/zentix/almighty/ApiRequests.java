package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Map;
import java.util.concurrent.CompletableFuture;

/**
 * The {@code requests.*} methods of {@link Api} (scaling X1).
 */
final class ApiRequests {
    private ApiRequests() {}

    /**
     * Scaling X1: requests as leased work ({@code requests.*}). A taken request carries its player, ticket, rights and a
     * short context (who, where; what the game masters keep about them is in files, {@code memory/<person>/}).
     */
    static void register(GmServer gm, Map<String, Method> m) {
        m.put("requests.take", a -> {
            String lane = Api.lane(a, null);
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
            String dim = null;
            int[] pos = null;
            for (JsonElement e : taken.getAsJsonArray("messages")) {
                JsonObject msg = e.getAsJsonObject();
                if (msg.get("pos") instanceof JsonArray p) {
                    pos = new int[]{p.get(0).getAsInt(), p.get(1).getAsInt(), p.get(2).getAsInt()};
                    dim = msg.get("dimension").getAsString();
                }
            }
            // WP5: the memory that used to be assembled here is files now (memory/<person>/, read with file).
            taken.addProperty("context", context(name, dim, pos));
            // The taking agent's role (E7.2, ADR-9), the owner's words or a template: first in what the GM reads for
            // the request, beside the context but never inside it (context is the players' data, role the owner's).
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
                    taken.add("rights", Api.withProfile(gm, gm.gate().describe(a.caller().withRequester(who), asked)));
                } catch (RpcException e) {
                    taken.addProperty("rights", e.getMessage());
                }
            } else if (a.caller().agent() != null && taken.has("system")) {
                // The agent's own (or the owner's) rule: the agent acts unasked, at its floor.
                try {
                    taken.add("rights", Api.withProfile(gm, gm.gate().describe(a.caller(), new JsonObject())));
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
            String lane = Api.lane(a, null);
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
            String lane = Api.lane(a, null), reason = a.string("reason", null);
            boolean reached = a.bool("reached", true);
            JsonObject result = gm.requests().limit(a.caller().name(), a.caller().worker(), lane, reason, reached);
            // C3: the harness's limits are on the system stream, for every mind and the owner to read.
            JsonObject e = new JsonObject();
            e.addProperty("reached", reached);
            if (reason != null) e.addProperty("reason", reason);
            if (lane != null) e.addProperty("lane", lane);
            if (a.caller().worker() != null) e.addProperty("worker", a.caller().worker());
            gm.streams().append("system", ua.zentix.almighty.stream.Streams.Source.of(a.caller()), GmServer.typed("limit", e));
            return CompletableFuture.completedFuture(result);
        });
    }

    /** The language of the player's game (their client's locale, while online), beside a request's messages. */
    private static void language(GmServer gm, JsonObject out, java.util.UUID player) {
        var online = gm.server().getPlayerList().getPlayer(player);
        String lang = online == null ? null : ua.zentix.almighty.feed.GmMessages.languageName(ua.zentix.almighty.feed.GmMessages.language(online));
        if (lang != null) out.addProperty("language", lang);
    }

    /** Who asked and where: the start of what a worker reads; what is kept about them is in files ({@code memory/<name>/}). */
    static String context(String name, String dim, int[] pos) {
        StringBuilder out = new StringBuilder("Player: ").append(name);
        if (pos != null) out.append(String.format(java.util.Locale.ROOT, "\nWhere: %d %d %d in %s", pos[0], pos[1], pos[2], dim));
        out.append("\nWhat the game masters keep about them: file {action: \"list\", path: \"memory/")
                .append(name.toLowerCase(java.util.Locale.ROOT)).append("/\"}");
        return out.toString();
    }

    /**
     * For agent {@code me}: whether an event is for it (no agent, or the agent it belongs to now is {@code me}),
     * recording in {@code moved} each event that belongs to another agent than it was first sent to: the one its live
     * ticket is bound to now, or {@code me} if a message routed by default would move to it
     * ({@link ua.zentix.almighty.feed.Inbox#handsOver}, asked once per original agent and player per read).
     */
    static java.util.function.Predicate<JsonObject> holders(GmServer gm, String me, java.util.Map<JsonObject, String> moved) {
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
        // Once per author per read, never waiting on a permission plugin: this runs for every event a stream read examines.
        java.util.Map<java.util.UUID, Boolean> seen = new java.util.HashMap<>();
        return id -> seen.computeIfAbsent(id, x -> ua.zentix.almighty.policy.Nodes.covers(x, floor, true));
    }
}
