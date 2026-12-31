package ua.zentix.almighty.feed;

import ua.zentix.almighty.policy.PolicyNumbers;

import java.util.ArrayDeque;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Stream;

/**
 * Which player messages are addressed to the game master, decided by the server (the logic of the Claude
 * channel's {@code router.mjs}, now for every harness): {@code /gm} always; chat that names the GM (a word equal to a
 * name, or to a long name with one typo), chat in an open conversation (for the owner's {@code [defaults] conversation_seconds}, 180, after the
 * player addressed the GM or got a reply), and chat from a player alone on the server. Also the per-player message
 * limit ({@code feed.gm_messages} per hour), enforced before an event is minted, so floods never reach the agent.
 * Server thread only.
 */
public final class Addressing {
    /** How long a conversation stays open (the owner's default, read live). */
    public static long conversationMs() {
        return PolicyNumbers.live(PolicyNumbers.Key.CONVERSATION_SECONDS) * 1000;
    }
    static final long HOUR_MS = 3_600_000;

    public enum Via { GM, NAME, CONVERSATION, ALONE }

    /** The words that call the game master, by agent (any agent's names address the GM; the rules route the line). */
    private record Book(List<String> names, List<String> typoNames) {}

    private volatile Map<String, Book> book;
    private final LongSupplier clockMillis;
    private final Map<UUID, Long> talked = new HashMap<>();
    /** Lines a player meant for the game master. */
    public final Hourly asked = new Hourly();
    /** Lines that reach it unasked (a solo player's chat, an open conversation), under a larger limit. */
    public final Hourly implicit = new Hourly();
    private static final Pattern WORD = Pattern.compile("\\p{L}+");

    public Addressing(Collection<String> names, Collection<String> typoNames, LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
        this.book = Map.of("", book(names, typoNames));
    }

    /** Words per agent ({@code GmConfig.addressBook}: agent → {names, typo names}), replacing the last ones. */
    public void book(Map<String, List<List<String>>> byAgent) {
        Map<String, Book> out = new LinkedHashMap<>();
        byAgent.forEach((agent, w) -> out.put(agent, book(w.get(0), w.get(1))));
        this.book = out;
    }

    private static Book book(Collection<String> names, Collection<String> typoNames) {
        // Blank names (a new list entry in a config editor) would match nothing or throw: dropped.
        List<String> typo = typoNames.stream().map(Addressing::fold).filter(n -> !n.isBlank()).toList();
        return new Book(Stream.concat(names.stream().map(Addressing::fold).filter(n -> !n.isBlank()), typo.stream()).toList(), typo);
    }

    /** Whether a chat line calls the game master by name (any agent's words in the book: a word, or a long one with one typo). */
    public boolean called(String text) {
        Map<String, Book> b = book;
        for (Book words : b.values()) if (addressed(text, words.names(), words.typoNames())) return true;
        return false;
    }

    /** How a chat line reaches the GM, or null if it does not. */
    public Via chat(UUID player, String text, boolean alone) {
        if (called(text)) return Via.NAME;
        Long since = talked.get(player);
        if (since != null && clockMillis.getAsLong() - since < conversationMs()) return Via.CONVERSATION;
        return alone ? Via.ALONE : null;
    }

    /** The player addressed the GM: their conversation (re)opens. */
    public void opened(UUID player) {
        talked.put(player, clockMillis.getAsLong());
    }

    /** The GM replied to these players: their conversations (re)open. */
    public void replied(Collection<UUID> players) {
        long now = clockMillis.getAsLong();
        for (UUID p : players) talked.put(p, now);
    }

    public void forget(UUID player) {
        talked.remove(player);
    }

    /** Forget counters with nothing in the last hour (they cannot affect a limit any more). */
    public void prune() {
        long now = clockMillis.getAsLong();
        asked.prune(now);
        implicit.prune(now);
        long window = conversationMs();
        talked.values().removeIf(t -> now - t >= window);
    }

    int tracked() {
        return asked.times.size() + implicit.times.size();
    }

    /** How many messages a player sent in the last hour. */
    public final class Hourly {
        private final Map<UUID, Deque<Long>> times = new HashMap<>();

        /** Count one message; false if the player is over {@code perHour} in the last hour (nothing is counted). */
        public boolean allow(UUID player, int perHour) {
            long now = clockMillis.getAsLong();
            Deque<Long> mine = times.computeIfAbsent(player, p -> new ArrayDeque<>());
            while (!mine.isEmpty() && now - mine.peekFirst() >= HOUR_MS) mine.pollFirst();
            if (mine.size() >= perHour) return false;
            mine.addLast(now);
            return true;
        }

        /** How long until {@link #allow} would let this player's next message through (ms); 0 if it would now. */
        public long retryIn(UUID player, int perHour) {
            Deque<Long> mine = times.get(player);
            if (mine == null || mine.isEmpty() || mine.size() < perHour) return 0;
            // The oldest messages leave the window one by one: the one that frees a place is size - perHour from the front.
            return mine.stream().skip(mine.size() - perHour).findFirst().map(t -> Math.max(0, t + HOUR_MS - clockMillis.getAsLong())).orElse(0L);
        }

        private void prune(long now) {
            times.values().removeIf(d -> d.isEmpty() || now - d.peekLast() >= HOUR_MS);
        }
    }

    /** Normalized word: lowercase, ё → е, repeated letters folded ("Клооод" → "клод"). */
    static String fold(String word) {
        return word.toLowerCase(Locale.ROOT).replace('ё', 'е').replaceAll("(\\p{L})\\1+", "$1");
    }

    /** Damerau-Levenshtein distance at most 1. */
    static boolean near(String a, String b) {
        if (a.equals(b)) return true;
        if (Math.abs(a.length() - b.length()) > 1) return false;
        int i = 0;
        while (i < a.length() && i < b.length() && a.charAt(i) == b.charAt(i)) i++;
        if (a.length() > b.length()) return a.substring(i + 1).equals(b.substring(i));
        if (a.length() < b.length()) return a.substring(i).equals(b.substring(i + 1));
        return a.substring(i + 1).equals(b.substring(i + 1))
                || (i + 1 < a.length() && a.charAt(i) == b.charAt(i + 1) && a.charAt(i + 1) == b.charAt(i)
                && a.substring(i + 2).equals(b.substring(i + 2)));
    }

    static boolean addressed(String text, List<String> names, List<String> typoNames) {
        Matcher m = WORD.matcher(text);
        while (m.find()) {
            String w = fold(m.group());
            if (names.contains(w)) return true;
            for (String n : typoNames) if (!w.isEmpty() && w.charAt(0) == n.charAt(0) && near(w, n)) return true;
        }
        return false;
    }
}
