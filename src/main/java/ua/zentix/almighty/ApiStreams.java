package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.act.Deliveries;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.mcp.ResultBudget;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.stream.Streams;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The stream methods (C3, C6): {@code events} reads any stream from a cursor, {@code say} puts deliveries on output
 * streams ({@link Deliveries}).
 *
 * <p>Who reads what ({@link #reader}): an event is readable by whoever could have received it. A person's line
 * ({@code player/<p>}) by the agent it was delivered to (or that took it over while its agent was away, N6), and of a
 * line to the GM host's agent by the mind it was delivered to; what a person was shown ({@code to/<p>}) by its sender
 * and a mind holding a line of theirs it may still act for (it serves them now); both by
 * holders of {@code observe.lines} (a rights-table row, admin by default), and a line with no agent (a control such as
 * {@code gm_stop}) by every agent that person may reach. A mind's inbox ({@code mind/<m>}) by that mind and the
 * note's sender. A file's change ({@code file/<path>}) by whoever may read the file ({@code FileAccess.mayRead} with
 * its readers when it changed). Everything a player wrote only from players who may reach the reader (its trust
 * floor), and where other players are ({@code game/*}, {@code chat}) only with {@code observe.players}. The rest
 * ({@code server}, {@code system}, {@code out/*}) by every agent holding {@code knowledge}. In-process callers read
 * everything.
 */
final class ApiStreams {
    /** The streams {@code events} reads when none are named. */
    static final List<String> DEFAULT_STREAMS = List.of("player/*", "chat", "game/*");

    private ApiStreams() {}

    static void register(GmServer gm, Map<String, Method> m) {
        m.put("events", a -> events(gm, a));
        m.put("say", a -> say(gm, a));
    }

    private static CompletableFuture<JsonElement> say(GmServer gm, Args a) throws RpcException {
        List<Deliveries.Delivery> deliveries = Deliveries.parse(a);
        Streams.Source source = Streams.Source.of(a.caller());
        return gm.onMain(() -> Deliveries.deliver(gm, a.caller(), a.raw(), deliveries, source));
    }

    private static CompletableFuture<JsonElement> events(GmServer gm, Args a) throws RpcException {
        // Without a cursor the caller asks what happened lately: the newest events, not the log's first ones.
        // It walks the whole log (160 ms for a full one of 50,000, on this bridge thread) to say what it leaves out.
        boolean latest = !a.has("after");
        long after = a.longValue("after", 0, 0, Long.MAX_VALUE);
        int wait = a.integer("wait", 0, 0, Api.MAX_WAIT);
        int limit = a.integer("limit", 100, 1, 1000);
        List<String> streams = a.has("streams") ? a.strings("streams") : DEFAULT_STREAMS;
        if (streams.isEmpty() || streams.size() > 64) throw RpcException.badRequest("streams: 1 to 64 names or patterns");
        for (String s : streams) {
            if (!Streams.validName(s.replace("*", "x"))) throw RpcException.badRequest("streams: " + s + " is no stream name or pattern");
        }
        Map<JsonObject, String> moved = new java.util.IdentityHashMap<>();
        Streams.Reader reader = reader(gm, a, moved);
        JsonObject page;
        try {
            page = gm.streams().read(streams, after, latest ? Integer.MAX_VALUE : limit, wait * 1000L, reader);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RpcException.unavailable("The bridge is stopping");
        }
        JsonArray events = page.getAsJsonArray("events");
        if (latest) {
            page.addProperty("earlier", 0);
            ResultBudget.leaveOutEarlier(page, events, Math.max(0, events.size() - limit));
        }
        // A kept message shows the agent it belongs to now (lead's N6); kept_for names the agent it first went to.
        for (int i = 0; i < events.size(); i++) {
            JsonObject e = events.get(i).getAsJsonObject();
            String holder = moved.get(e);
            if (holder == null) continue;
            JsonObject copy = e.deepCopy();
            copy.addProperty("kept_for", e.get("agent").getAsString());
            copy.addProperty("agent", holder);
            events.set(i, copy);
        }
        // The away timer reads how far the agent has read people's lines: only a read that covers them counts.
        // The page's next as read, before an MCP result budget may cut it (mcp/ResultBudget): a cut page counts as read
        // up to here for the away notice; the agent reads on from the kept cursor, or is told where a left-out line is.
        if (a.caller().agent() != null && Streams.matches(streams, "player/*")) {
            a.caller().agent().read(page.get(page.has(ResultBudget.LINES_AFTER) ? ResultBudget.LINES_AFTER : "next").getAsLong());
        }
        // The per-request digest (plan M4): the house norms beside every message addressed to an agent.
        if (ua.zentix.almighty.knowledge.Norms.addressed(events)) {
            page.add("norms", gm.norms().digest());
            // Setup by conversation still open (F16): the hint goes with every request until the owner answers.
            JsonObject setup = gm.setup();
            if (setup != null) page.add("setup", setup);
        }
        return CompletableFuture.completedFuture(page);
    }

    /**
     * What this caller may read of each event (the class comment), redacted where it may read the event but not
     * where another player is. Runs for every event a read examines (outside the streams' lock): nothing here waits
     * on a permission plugin.
     * {@code moved}: kept messages that belong to another agent now, by event.
     */
    static Streams.Reader reader(GmServer gm, Args a, Map<JsonObject, String> moved) throws RpcException {
        if (a.caller().agent() == null) return Streams.ALL;
        String me = a.caller().agent().name();
        String mind = a.caller().mind();
        UUID self = a.caller().requester();
        java.util.function.Predicate<UUID> heard = heardBy(gm, a.caller());
        java.util.function.Predicate<JsonObject> mine = holders(gm, me, moved);
        boolean lines = holds(gm, a, Node.OBSERVE_LINES);
        // Asked once, before the read.
        boolean players = Api.seesPlayers(gm, a, "where other players are in the streams");
        // A mind serves the people whose lines reached it (asked once per person, before nothing waits).
        Map<UUID, Boolean> serving = new java.util.HashMap<>();
        ua.zentix.almighty.documents.FileAccess.Who files = gm.who(a);
        return e -> {
            String stream = e.get("stream").getAsString();
            String kind = stream.contains("/") ? stream.substring(0, stream.indexOf('/')) : stream;
            UUID author = e.get("uuid") instanceof com.google.gson.JsonPrimitive u ? UUID.fromString(u.getAsString()) : null;
            // Player-authored text only from players who may reach this agent (its trust floor, plan 4.2).
            if (e.has("untrusted") && author != null && !heard.test(author)) return null;
            // The sender is this caller only when kind and name both match (a player or a rule may share its name).
            JsonObject source = e.getAsJsonObject("source");
            boolean sent = source.get("kind").getAsString().equals(mind != null ? "mind" : "agent")
                    && source.get("name").getAsString().equals(mind != null ? mind : me);
            switch (kind) {
                case "player" -> {
                    if (!lines && e.has("agent") && !mine.test(e)) return null;
                    // A line to the host's agent is its mind's: another mind of the same host does not read it.
                    if (!lines && mind != null && e.has("agent") && !(e.get("mind") instanceof com.google.gson.JsonPrimitive to
                            && to.getAsString().equals(mind))) return null;
                    if (!e.has("agent") && author != null && !heard.test(author)) return null;
                }
                case "to" -> {
                    if (!lines && !sent && (author == null || mind == null
                            || !serving.computeIfAbsent(author, p -> gm.minds().serves(mind, p)))) return null;
                }
                case "mind" -> {
                    if (!sent && (mind == null || !stream.substring(5).equalsIgnoreCase(mind))) return null;
                }
                case "file" -> {
                    // A file's change only to those who may read the file (its readers when it changed).
                    ua.zentix.almighty.documents.FileAccess.Meta meta = e.get("meta") instanceof JsonObject m
                            ? ua.zentix.almighty.documents.FileAccess.Meta.parse(m.toString()) : null;
                    if (!gm.fileTree().mayRead(files, stream.substring(5), meta)) return null;
                    // Whom the names stand for is the check's; a reader is told names, as by a read.
                    if (meta != null) {
                        e = e.deepCopy();
                        e.getAsJsonObject("meta").remove("ids");
                    }
                }
                case "client" -> {
                    // What a program on a client reported: whoever made the program, and whom its player's lines reach.
                    if (!lines && !a.caller().principal().equals(ua.zentix.almighty.platform.JsonFields.string(e, "by"))
                            && (author == null || !author.equals(self) && (mind == null || !serving.computeIfAbsent(author, p -> gm.minds().serves(mind, p))))) return null;
                }
                default -> {
                }
            }
            JsonObject placed = placeHidden(e, self, me, moved, players), shown = ua.zentix.almighty.stream.Words.shown(placed);
            if (shown != placed && moved.containsKey(placed)) moved.put(shown, moved.get(placed));
            return shown;
        };
    }

    /**
     * G71: where another player is (their join, leave, death, chat or /gm place) only for a caller who may observe
     * players; the requester's own events keep their place, and so does a message addressed to this caller (its player
     * chose to ask this agent, observe.self). Rules' and scripts' emits carry what their creator could observe: their
     * data is hidden too (a caller that cannot observe players could not have made a rule that reports them).
     * {@code players}: whether the caller may observe players.
     */
    private static JsonObject placeHidden(JsonObject e, UUID self, String me, Map<JsonObject, String> moved, boolean players) {
        boolean emit = "emit".equals(ua.zentix.almighty.platform.JsonFields.string(e, "type"));
        boolean placed = e.has("uuid") && e.has("x");
        if (!emit && !placed || players) return e;
        if (emit) {
            if (!e.has("data")) return e;
            JsonObject copy = e.deepCopy();
            copy.remove("data");
            copy.addProperty("data_hidden", true);
            return copy;
        }
        if (self != null && self.toString().equals(e.get("uuid").getAsString())) return e;
        String to = moved.containsKey(e) ? moved.get(e) : e.get("agent") == null ? null : e.get("agent").getAsString();
        if (me != null && e.has("ticket") && me.equals(to)) return e;
        JsonObject copy = e.deepCopy();
        for (String k : new String[]{"dimension", "x", "y", "z", "looking_at"}) copy.remove(k);
        copy.addProperty("place_hidden", true);
        if (moved.containsKey(e)) moved.put(copy, moved.get(e));
        return copy;
    }

    /**
     * For agent {@code me}: whether an event is for it (no agent, or the agent it belongs to now is {@code me}),
     * recording in {@code moved} each event that belongs to another agent than it was first sent to: the one its live
     * ticket is bound to now, or {@code me} if a message routed by default would move to it
     * ({@link ua.zentix.almighty.feed.Inbox#handsOver}, asked once per original agent and player per read).
     */
    static java.util.function.Predicate<JsonObject> holders(GmServer gm, String me, Map<JsonObject, String> moved) {
        Map<String, Boolean> asked = new java.util.HashMap<>();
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
    static java.util.function.Predicate<UUID> heardBy(GmServer gm, ua.zentix.almighty.bridge.Caller caller) {
        if (caller.agent() == null) return id -> true;
        ua.zentix.almighty.policy.Role floor = gm.policies().current().floor(caller.agent().name());
        // Once per author per read, never waiting on a permission plugin: this runs for every event a stream read examines.
        Map<UUID, Boolean> seen = new java.util.HashMap<>();
        return id -> seen.computeIfAbsent(id, x -> ua.zentix.almighty.policy.Nodes.covers(x, floor));
    }

    /** Whether this call's rights hold {@code node} (no refusal: a read leaves out what it may not see). */
    private static boolean holds(GmServer gm, Args a, Node node) {
        try {
            gm.gate().require(a.caller(), a.raw(), node, "read");
            return true;
        } catch (RpcException e) {
            return false;
        }
    }
}
