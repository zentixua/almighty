package ua.zentix.almighty.mcp;

import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileTree;

import java.util.HashSet;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ThreadLocalRandom;
import java.util.function.LongSupplier;
import java.util.stream.Collectors;

/**
 * The whole of an answer that a model got only a part of ({@link ResultBudget}), kept for a while as a file it reads on
 * with the tool it reads every file with: {@code file {action: "read", path: "answers/<id>.json", offset}}. So no tool has
 * a paging of its own, and a call with effects is never made again for the rest of what it said. In memory alone: an
 * answer is no document, and a restart ends what it tells of.
 *
 * <p>It is read by whoever got it, and only while they act for the people it was made for, or for some of them: it was
 * decided by their rights, and a mind that serves somebody else next may do less. Thread-safe.
 */
public final class Answers {
    static final long KEEP_MS = 15 * 60_000;
    /** Characters kept for one agent or mind, its oldest answers going first; a longer answer is not kept. */
    static final int MAX_OWN = 4_000_000;
    /** Characters kept for all of them together. */
    static final int MAX_ALL = 16_000_000;

    private final LongSupplier clockMillis;
    private final Map<String, Kept> byPath = new LinkedHashMap<>();

    private record Kept(String principal, Set<String> actedFor, String names, String json, long until) {}

    public Answers(LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
    }

    /** Keeps {@code json}, the whole answer to a call of {@code by}; the path it is read at, or null when it is too long to keep. */
    synchronized String keep(Caller by, String json) {
        if (json.length() > MAX_OWN) return null;
        long now = clockMillis.getAsLong();
        byPath.values().removeIf(k -> k.until <= now);
        drop(by.principal(), MAX_OWN - json.length());
        drop(null, MAX_ALL - json.length());
        String path;
        do path = FileTree.ANSWERS + String.format(Locale.ROOT, "%08x", ThreadLocalRandom.current().nextInt()) + ".json";
        while (byPath.containsKey(path));
        byPath.put(path, new Kept(by.principal(), actedFor(by), names(by), json, now + KEEP_MS));
        return path;
    }

    /** Lets the oldest go, of {@code principal} or (null) of all, until they have at most {@code room} characters. */
    private void drop(String principal, int room) {
        long has = byPath.values().stream().filter(k -> principal == null || k.principal.equals(principal)).mapToLong(k -> k.json.length()).sum();
        for (Iterator<Kept> i = byPath.values().iterator(); has > room && i.hasNext(); ) {
            Kept k = i.next();
            if (principal != null && !k.principal.equals(principal)) continue;
            has -= k.json.length();
            i.remove();
        }
    }

    /** The answer at {@code path} for a call of {@code by}; 404 when it is gone or not theirs, 403 when it was made for somebody else. */
    public synchronized String read(Caller by, String path) throws RpcException {
        Kept k = byPath.get(path);
        if (k == null || k.until <= clockMillis.getAsLong() || !k.principal.equals(by.principal())) {
            throw RpcException.notFound("No " + path + ": a cut answer is kept " + KEEP_MS / 60_000 + " minutes, for whoever got it; make the call again if it only reads");
        }
        Set<String> now = actedFor(by);
        if (now.isEmpty() ? !k.actedFor.isEmpty() : !k.actedFor.containsAll(now)) {
            throw new RpcException(403, "policy", path + " answers a call made for " + k.names + ", with their rights, and this one acts for others too or instead:"
                    + " read it with for naming one of them, or make the call anew");
        }
        return k.json;
    }

    /** Whose rights decide a call of {@code by}: everyone it acts for, each with what bounds them; empty: the agent's own. */
    private static Set<String> actedFor(Caller by) {
        Set<String> out = new HashSet<>();
        if (by.acts() != null) for (var a : by.acts()) out.add(a.person() + " " + a.via() + " " + new TreeSet<>(a.drop()));
        else if (by.requester() != null) out.add(by.requester().toString());
        return out;
    }

    private static String names(Caller by) {
        if (by.acts() == null || by.acts().isEmpty()) return by.requester() == null ? "nobody" : "the player who asked";
        return by.acts().stream().map(a -> a.name() == null ? "nobody" : a.name()).distinct().collect(Collectors.joining(", "));
    }
}
