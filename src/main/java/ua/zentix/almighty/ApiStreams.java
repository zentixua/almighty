package ua.zentix.almighty;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.act.Deliveries;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.diagnose.Seen;
import ua.zentix.almighty.mcp.ResultBudget;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.stream.Streams;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * The stream methods: {@code events} reads any stream from a cursor, {@code say} puts deliveries on output
 * streams ({@link Deliveries}).
 *
 * <p>Who reads what ({@link #reader}): an event is readable by whoever could have received it. A person's line
 * ({@code player/<p>}) by the agent it was delivered to (or that took it over while its agent was away), and of a
 * line to the GM host's agent by the mind it was delivered to; what a person was shown ({@code to/<p>}) by its sender, how their game ran ({@code seen/<p>}) by themselves,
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

    /** Events read at a time for a page of the latest ones. */
    private static final int PART = 1000;

    private ApiStreams() {}

    static void register(GmServer gm, Map<String, Method> m) {
        m.put("events", a -> events(gm, a));
        m.put("say", a -> say(gm, a));
    }

    private static CompletableFuture<JsonElement> say(GmServer gm, Args a) throws RpcException {
        List<Deliveries.Delivery> deliveries = a.has("pass") && !a.has("deliveries") ? List.of() : Deliveries.parse(a);
        if (a.has("pass")) {
            if (a.caller().mind() == null) throw RpcException.badRequest("pass: only a mind is handed lines");
            List<String> pass = a.strings("pass");
            if (pass.isEmpty()) throw RpcException.badRequest("pass: at least one delivery id");
            gm.minds().pass(a.caller().mind(), pass);
            if (deliveries.isEmpty()) {
                JsonObject out = new JsonObject();
                out.add("passed", a.raw().get("pass").deepCopy());
                return CompletableFuture.completedFuture(out);
            }
        }
        Streams.Source source = Streams.Source.of(a.caller());
        return gm.onMain(() -> Deliveries.deliver(gm, a.caller(), a.raw(), deliveries, source));
    }

    private static CompletableFuture<JsonElement> events(GmServer gm, Args a) throws RpcException {
        // Without a cursor the caller asks what happened lately: the newest events, not the log's first ones.
        // It walks the whole log (160 ms for a full one of 50,000, on this bridge thread) to say what it leaves out, a
        // part at a time: the log parsed whole would be some 270 MB for each such call.
        boolean latest = !a.has("after");
        long after = a.longValue("after", 0, 0, Long.MAX_VALUE);
        int wait = a.integer("wait", 0, 0, Api.MAX_WAIT);
        int limit = a.integer("limit", 100, 1, 1000);
        List<String> streams = a.has("streams") ? a.strings("streams") : DEFAULT_STREAMS;
        if (streams.isEmpty() || streams.size() > 64) throw RpcException.badRequest("streams: 1 to 64 names or patterns");
        for (String s : streams) {
            if (!Streams.validName(s.replace("*", "x"))) throw RpcException.badRequest("streams: " + s + " is no stream name or pattern");
            String unknown = Streams.unknown(s);
            if (unknown != null) throw RpcException.badRequest("streams: " + unknown);
        }
        // Asked of the event as this caller sees it: what is not theirs to read, or taken out of it, matches nothing.
        ua.zentix.almighty.query.Condition where = ua.zentix.almighty.query.Condition.parse(a.raw().get("where"), "where");
        Streams.Reader mine = reader(gm, a);
        Streams.Reader reader = where.isEmpty() ? mine : e -> {
            JsonObject seen = mine.view(e);
            return seen != null && where.holds(seen) ? seen : null;
        };
        // One who follows it with wait gets each minute as it ends.
        List<String> records = wait > 0 ? List.of() : streams.stream().filter(s -> s.toLowerCase(java.util.Locale.ROOT).startsWith("seen/")).toList();
        if (!records.isEmpty()) told(gm, e -> Streams.matches(records, e.get("stream").getAsString()) && mine.view(e) != null);
        JsonObject page;
        try {
            page = gm.streams().read(streams, after, latest ? PART : limit, wait * 1000L, reader);
            if (latest) {
                page.addProperty("earlier", 0);
                for (JsonObject part = page; ; ) {
                    JsonArray kept = page.getAsJsonArray("events");
                    boolean more = part.getAsJsonArray("events").size() == PART;
                    if (part != page) kept.addAll(part.getAsJsonArray("events"));
                    ResultBudget.leaveOutEarlier(page, kept, Math.max(0, kept.size() - limit));
                    if (!more) break;
                    part = gm.streams().read(streams, page.get("next").getAsLong(), PART, 0, reader);
                    page.add("next", part.get("next"));
                    page.addProperty("dropped", page.get("dropped").getAsLong() + part.get("dropped").getAsLong());
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RpcException.unavailable("The bridge is stopping");
        }
        JsonArray events = page.getAsJsonArray("events");
        // The away timer reads how far the agent has read people's lines: only a read that covers them counts.
        // The page's next as read, before an MCP result budget may cut it (mcp/ResultBudget): a cut page counts as read
        // up to here for the away notice; the agent reads on from the kept cursor, or is told where a left-out line is.
        // One with where read past lines it was not shown.
        if (a.caller().agent() != null && where.isEmpty() && Streams.matches(streams, "player/*")) {
            a.caller().agent().read(page.get(page.has(ResultBudget.LINES_AFTER) ? ResultBudget.LINES_AFTER : "next").getAsLong());
        }
        // The per-request digest: the house norms beside every message addressed to an agent.
        if (ua.zentix.almighty.knowledge.Norms.addressed(events)) {
            page.add("norms", gm.norms().digest());
            // Setup by conversation still open: the hint goes with every request until the owner answers.
            JsonObject setup = gm.setup().pending();
            if (setup != null) page.add("setup", setup);
        }
        return CompletableFuture.completedFuture(page);
    }

    /** The minute that runs in the players' records ends before it is read, for whom this caller may read. */
    private static void told(GmServer gm, java.util.function.Predicate<JsonObject> may) {
        try {
            gm.onMain(() -> {
                gm.seen().closeFor(may);
                return null;
            }).get(5, java.util.concurrent.TimeUnit.SECONDS);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } catch (java.util.concurrent.ExecutionException | java.util.concurrent.TimeoutException e) {
            // A server that stands still: what is told already is answered.
        }
    }

    /**
     * What this caller may read of each event (the class comment), redacted where it may read the event but not
     * where another player is. Runs for every event a read examines (outside the streams' lock): nothing here waits
     * on a permission plugin.
     */
    static Streams.Reader reader(GmServer gm, Args a) throws RpcException {
        if (a.caller().agent() == null) return Streams.ALL;
        String me = a.caller().agent().name();
        String mind = a.caller().mind();
        UUID self = a.caller().requester();
        java.util.function.Predicate<UUID> heard = heardBy(gm, a.caller());
        java.util.function.Predicate<JsonObject> mine = mine(gm, me);
        boolean lines = gm.gate().holds(a.caller(), a.raw(), Node.OBSERVE_LINES);
        // Asked once, before the read.
        boolean players = Api.seesPlayers(gm, a, "where other players are in the streams");
        // A mind serves the people whose lines reached it (asked once per person, before nothing waits).
        Map<UUID, Boolean> serving = new java.util.HashMap<>();
        ua.zentix.almighty.documents.FileAccess.Who files = gm.asker().of(a);
        boolean all = gm.gate().rights(a.caller(), a.raw()).owner();
        return e -> {
            String stream = e.get("stream").getAsString();
            String kind = stream.contains("/") ? stream.substring(0, stream.indexOf('/')) : stream;
            UUID author = e.get("uuid") instanceof com.google.gson.JsonPrimitive u ? UUID.fromString(u.getAsString()) : null;
            // Player-authored text only from players who may reach this agent (its trust floor).
            if (e.has("untrusted") && author != null && !heard.test(author)) return null;
            // The sender is this caller only when kind and name both match (a player or a rule may share its name).
            JsonObject source = e.getAsJsonObject("source");
            boolean sent = source.get("kind").getAsString().equals(mind != null ? "mind" : "agent")
                    && source.get("name").getAsString().equals(mind != null ? mind : me);
            switch (kind) {
                case "player" -> {
                    if (!lines && e.has("agent")) {
                        if (!mine.test(e)) return null;
                        // A kept message shows the agent it belongs to now; kept_for names the agent it first went to.
                        String first = e.get("agent").getAsString();
                        if (!first.equals(me)) {
                            e.addProperty("kept_for", first);
                            e.addProperty("agent", me);
                        }
                    }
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
                    if (meta != null) e.getAsJsonObject("meta").remove("ids");
                }
                case "client", "seen" -> {
                    // What a player's client says: whom its player's lines reach, and of a program whoever made it; not
                    // a mind that dropped the program's path, which the stream has too.
                    if (mind != null && gm.minds().hidden(mind, stream)) return null;
                    if (!lines && !a.caller().principal().equals(ua.zentix.almighty.platform.JsonFields.string(e, "by"))
                            && (author == null || !author.equals(self) && (mind == null || !serving.computeIfAbsent(author, p -> gm.minds().serves(mind, p))))) return null;
                }
                default -> {
                }
            }
            // What somebody's script or command answered, at its job's end: as job tells it.
            if (!all && ua.zentix.almighty.stream.Words.anothers(e, me, self, mind)) ua.zentix.almighty.stream.Words.strip(e);
            if (!players) hidePlace(e, self, me);
            if (kind.equals("seen")) Seen.shown(e, players);
            return ua.zentix.almighty.stream.Words.shown(e);
        };
    }

    /**
     * Takes out of {@code e} where another player is, for a caller who may not observe players (their join, leave, death, chat or
     * /gm place); the requester's own events keep their place, and so does a message addressed to this caller (its player
     * chose to ask this agent, observe.self). Rules' and scripts' emits carry what their creator could observe: their
     * data is hidden too (a caller that cannot observe players could not have made a rule that reports them).
     */
    private static void hidePlace(JsonObject e, UUID self, String me) {
        if ("emit".equals(ua.zentix.almighty.platform.JsonFields.string(e, "type"))) {
            if (e.remove("data") != null) e.addProperty("data_hidden", true);
            return;
        }
        if (!e.has("uuid") || !e.has("x") || self != null && self.toString().equals(e.get("uuid").getAsString())) return;
        if (e.has("ticket") && me.equals(ua.zentix.almighty.platform.JsonFields.string(e, "agent"))) return;
        for (String k : new String[]{"dimension", "x", "y", "z", "looking_at"}) e.remove(k);
        e.addProperty("place_hidden", true);
    }

    /**
     * Whether a line to an agent belongs to {@code me} now: the agent it was sent to, the one its live ticket is bound to now, or {@code me} if a message routed by default would move to it
     * ({@link ua.zentix.almighty.feed.Inbox#handsOver}, asked once per original agent and player per read).
     */
    private static java.util.function.Predicate<JsonObject> mine(GmServer gm, String me) {
        Map<String, Boolean> asked = new java.util.HashMap<>();
        return e -> {
            ua.zentix.almighty.policy.Tickets.Ticket t = e.has("ticket") ? gm.tickets().peek(e.get("ticket").getAsString()) : null;
            if (t == null) return e.get("agent").getAsString().equals(me);
            return t.agent().equals(me) || !t.named()
                    && asked.computeIfAbsent(t.agent() + " " + t.player(), k -> gm.inbox().handsOver(t.agent(), me, t.player()));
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
}
