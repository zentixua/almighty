package ua.zentix.almighty.feed;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import java.util.UUID;
import java.util.function.LongSupplier;

/**
 * Friction per player (F12, "never silent"): how often the GM's players were asked, refused or not heard, and how long
 * they waited for the first word and for the work. {@code status.friction} shows the last hour, {@code /almighty
 * friction} the last 24 hours. In memory, reset by a restart (the audit keeps the lasting record). Synchronized: the
 * bridge's threads and the server thread both report.
 */
public final class Friction {
    static final long KEEP_MS = 24 * 3_600_000L;
    /** Requests waiting for a reply or a receipt are forgotten after this long (never answered: still a message). */
    static final long OPEN_MS = 30 * 60_000L;
    static final int MAX_EVENTS = 2000;
    static final int MAX_OPEN = 4096;

    /** What happened to a player's request, at {@code at} (epoch ms); {@code ms}: a latency, {@code reason}: a drop's. */
    private record Event(String kind, long at, long ms, String reason) {}

    private record Open(UUID player, long at, boolean replied) {}

    private final LongSupplier clock;
    private final Map<UUID, Deque<Event>> events = new HashMap<>();
    private final Map<UUID, String> names = new HashMap<>();
    private final LinkedHashMap<String, Open> open = new LinkedHashMap<>();
    private long pruned;

    public Friction(LongSupplier clock) {
        this.clock = clock;
    }

    /** A message reached the agent with ticket {@code ticket}. */
    public synchronized void asked(UUID player, String name, String ticket) {
        long now = clock.getAsLong();
        if (name != null) names.put(player, name);
        add(player, new Event("message", now, 0, null));
        if (ticket == null) return;
        open.put(ticket, new Open(player, now, false));
        for (Iterator<Open> it = open.values().iterator(); it.hasNext(); ) {
            Open o = it.next();
            if (open.size() <= MAX_OPEN && now - o.at < OPEN_MS) break;
            it.remove();
        }
    }

    /** The agent's first reply to that request: the first-reply latency (later replies change nothing). */
    public synchronized void replied(String ticket) {
        Open o = open.get(ticket);
        if (o == null || o.replied) return;
        long now = clock.getAsLong();
        open.put(ticket, new Open(o.player, o.at, true));
        add(o.player, new Event("first_reply", now, now - o.at, null));
    }

    /** The request's receipt ("Done for you"): the done latency; the request is closed. */
    public synchronized void done(String ticket) {
        Open o = open.remove(ticket);
        if (o == null) return;
        long now = clock.getAsLong();
        add(o.player, new Event("done", now, now - o.at, null));
    }

    /** A question put to this player about their own request (202 pending, theirs to answer). */
    public synchronized void question(UUID player) {
        add(player, new Event("question", clock.getAsLong(), 0, null));
    }

    /**
     * The GM asked this player something back before acting (a reply marked {@code say {ask: true}}): within the
     * player's rights such a question is friction, so the owner can count needless ones per request.
     */
    public synchronized void askedBack(UUID player) {
        add(player, new Event("ask_back", clock.getAsLong(), 0, null));
    }

    /** A refusal by the policy of something the GM tried to do for this player (403 on a call with effects). */
    public synchronized void refused(UUID player) {
        add(player, new Event("refusal", clock.getAsLong(), 0, null));
    }

    /** A message the server did not pass on, and why ({@code not_heard}, {@code limit}, {@code cooling}). */
    public synchronized void dropped(UUID player, String name, String reason) {
        if (name != null) names.put(player, name);
        add(player, new Event("drop", clock.getAsLong(), 0, reason));
    }

    private void add(UUID player, Event e) {
        // Now and then (at most every 10 minutes), the players who went quiet a day ago are forgotten.
        if (e.at - pruned >= 600_000L) {
            pruned = e.at;
            prune(e.at);
        }
        Deque<Event> d = events.computeIfAbsent(player, p -> new ArrayDeque<>());
        d.addLast(e);
        while (d.size() > MAX_EVENTS || (!d.isEmpty() && e.at - d.peekFirst().at >= KEEP_MS)) d.pollFirst();
    }

    /** Forget players with nothing in the last 24 hours (a public server's passers-by never pile up). */
    private void prune(long now) {
        for (Iterator<Map.Entry<UUID, Deque<Event>>> it = events.entrySet().iterator(); it.hasNext(); ) {
            var e = it.next();
            Deque<Event> d = e.getValue();
            while (!d.isEmpty() && now - d.peekFirst().at >= KEEP_MS) d.pollFirst();
            if (d.isEmpty()) {
                it.remove();
                names.remove(e.getKey());
            }
        }
    }

    /** Per player over the last {@code windowMs}: counts, drops by reason, latencies (median and max, ms). */
    public synchronized JsonObject snapshot(long windowMs) {
        long now = clock.getAsLong();
        prune(now);
        JsonObject out = new JsonObject();
        out.addProperty("window_minutes", windowMs / 60_000);
        JsonArray players = new JsonArray();
        for (var entry : events.entrySet()) {
            int messages = 0, questions = 0, refusals = 0, drops = 0, askBacks = 0;
            Map<String, Integer> why = new TreeMap<>();
            List<Long> first = new ArrayList<>(), done = new ArrayList<>();
            for (Event e : entry.getValue()) {
                if (now - e.at >= windowMs) continue;
                switch (e.kind) {
                    case "message" -> messages++;
                    case "question" -> questions++;
                    case "ask_back" -> askBacks++;
                    case "refusal" -> refusals++;
                    case "drop" -> {
                        drops++;
                        why.merge(e.reason, 1, Integer::sum);
                    }
                    case "first_reply" -> first.add(e.ms);
                    case "done" -> done.add(e.ms);
                    default -> { }
                }
            }
            if (messages + questions + refusals + drops + askBacks + first.size() + done.size() == 0) continue;
            JsonObject p = new JsonObject();
            p.addProperty("uuid", entry.getKey().toString());
            if (names.containsKey(entry.getKey())) p.addProperty("player", names.get(entry.getKey()));
            p.addProperty("messages", messages);
            p.addProperty("questions", questions);
            p.addProperty("ask_backs", askBacks);
            p.addProperty("refusals", refusals);
            p.addProperty("drops", drops);
            if (!why.isEmpty()) {
                JsonObject w = new JsonObject();
                why.forEach(w::addProperty);
                p.add("drop_reasons", w);
            }
            latency(p, "first_reply_ms", first);
            latency(p, "done_ms", done);
            players.add(p);
        }
        out.add("players", players);
        return out;
    }

    private static void latency(JsonObject p, String key, List<Long> ms) {
        if (ms.isEmpty()) return;
        Collections.sort(ms);
        JsonObject l = new JsonObject();
        l.addProperty("n", ms.size());
        l.addProperty("median", ms.get((ms.size() - 1) / 2));
        l.addProperty("max", ms.get(ms.size() - 1));
        p.add(key, l);
    }

    /** One line per player for the owner ({@code /almighty friction}), English, numbers in {@code Locale.ROOT}. */
    public static List<String> lines(JsonObject snapshot) {
        List<String> out = new ArrayList<>();
        for (var e : snapshot.getAsJsonArray("players")) {
            JsonObject p = e.getAsJsonObject();
            StringBuilder b = new StringBuilder(p.has("player") ? p.get("player").getAsString() : p.get("uuid").getAsString());
            b.append(": ").append(p.get("messages").getAsInt()).append(" messages, ")
                    .append(p.get("questions").getAsInt()).append(" questions, ")
                    .append(p.get("refusals").getAsInt()).append(" refusals, ")
                    .append(p.get("drops").getAsInt()).append(" not passed on");
            if (p.has("drop_reasons")) b.append(" ").append(p.get("drop_reasons"));
            if (p.has("ask_backs") && p.get("ask_backs").getAsInt() > 0) b.append(", ").append(p.get("ask_backs").getAsInt()).append(" asked back by the GM");
            for (String k : new String[] {"first_reply_ms", "done_ms"}) {
                if (!p.has(k)) continue;
                JsonObject l = p.getAsJsonObject(k);
                b.append(String.format(java.util.Locale.ROOT, "; %s median %.1f s (max %.1f s, %d)",
                        k.equals("first_reply_ms") ? "first reply" : "done", l.get("median").getAsLong() / 1000.0,
                        l.get("max").getAsLong() / 1000.0, l.get("n").getAsInt()));
            }
            out.add(b.toString());
        }
        return out;
    }
}
