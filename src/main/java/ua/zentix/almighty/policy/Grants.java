package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.scope.ScopePaths;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;
import java.util.stream.Stream;

/**
 * Consent as rights (gm-sessions WP8; JUDGMENT X4, X12): a person lets a mind, or every mind of a scope, do to them
 * what they may do to themselves ({@code self.*} effect kinds), so a game acts on its participants between their
 * lines. A grant is a file of the world's tree, {@code rights/grants/<name>.json}, written by the person granting
 * (their own click on a button, never a mind's reading of their words: {@code FileAccess.Who#own}); deleting it, its
 * {@code until} passing or the person's {@code /gm leave} ends it at once, because the gate reads this index at every
 * decision ({@code EffectDecisions}).
 *
 * <p>A grant's text as stored (the server writes {@code grantor}, {@code grantor_id} and an absolute {@code until};
 * the writer gives the rest): {@code {grantor, grantor_id, grantee, kinds, zone?, until}}. {@code grantee} is a scope
 * path ({@code mind:alex/bb}); a mind's name is its own tree ({@code judge} is {@code mind:judge}), so the minds it
 * opens act under it too. {@code zone}: a zone of the policy by name, or a box {@code {dim, from, to}}; the grant
 * holds while the person stands inside it. What it allows is never beyond what the grantor may do to themselves nor
 * beyond the acting mind's own rights: the gate decides the act as the grantor's own kind on the mind's allowance and
 * checks the grantor holds that kind too.
 *
 * <p>Why our own: no library or vanilla mechanism keeps per-person consent for named game masters; the storage is the
 * existing file tree and its store.
 */
public final class Grants {
    /** The grants' folder in the world's file tree. */
    public static final String DIR = "rights/grants/";
    /** The effect kinds a person may grant: what they may do to themselves. */
    public static final Set<String> KINDS;
    /**
     * The grant kind that lets the grantee's claiming rules take the grantor's lines ({@code rule.add} with {@code claim}
     * on {@code player/<grantor>}) while the grant lives, without {@code observe.lines}: a person's join is their
     * consent to the game hearing them. It moves no right over the world: it says where the person's own words go.
     * Not an effect kind, so the gate never re-reads an effect as it; a zone does not bound it.
     */
    public static final String LINES = "lines";
    /** Every kind a grant may carry: {@link #KINDS} and {@link #LINES}. */
    public static final Set<String> GRANTABLE;
    /** A grant's life when the writer gives none: an hour (the join default, PLAN decision 6). */
    public static final long DEFAULT_MINUTES = 60;
    /** A grant's life, at most: 30 days (a season); the person renews it, or leaves earlier. */
    public static final long MAX_MS = 30L * 24 * 3600_000;

    static {
        Set<String> k = new LinkedHashSet<>();
        for (var kind : ua.zentix.almighty.policy.effect.Kinds.ALL) if (kind.id().startsWith("self.")) k.add(kind.id());
        KINDS = Set.copyOf(k);
        Set<String> all = new LinkedHashSet<>(k);
        all.add(LINES);
        GRANTABLE = java.util.Collections.unmodifiableSet(all);
    }

    /** A box in a dimension, inclusive. */
    public record Box(String dim, int[] from, int[] to) {
        public boolean contains(String dimension, int x, int y, int z) {
            if (!dim.equals(dimension)) return false;
            int[] p = {x, y, z};
            for (int a = 0; a < 3; a++) {
                if (p[a] < Math.min(from[a], to[a]) || p[a] > Math.max(from[a], to[a])) return false;
            }
            return true;
        }
    }

    /** Where a person stands now (null: not online). */
    public record At(String dim, int x, int y, int z) {}

    /** One grant as stored. {@code zone}: a zone's name, or null; {@code box}: its own box, or null; neither: anywhere. */
    public record Grant(String path, UUID grantorId, String grantor, String grantee, Set<String> kinds, String zone, Box box, long until, long since) {
        public boolean live(long now) {
            return until > now;
        }

        /**
         * Whether the mind at the root of its grantee is still the one it was written for ({@code since}: when that mind
         * was opened; {@code opened}: the live mind's, null when none): a mind closed and opened again under the name is
         * another mind. A grantee rooted in an agent, or a grant written with no mind to tie it to, has no generation.
         */
        public boolean sameMind(Function<String, Long> opened) {
            if (since == 0) return true;
            String root = ScopePaths.root(grantee);
            return root.startsWith("mind:") && java.util.Objects.equals(opened.apply(root.substring(5)), since);
        }

        /** Whether it lets someone acting in {@code acting} (scope paths) do {@code kind} to its grantor. */
        public boolean reaches(String kind, Collection<String> acting) {
            if (!kinds.contains(kind)) return false;
            for (String a : acting) if (ScopePaths.within(a, grantee)) return true;
            return false;
        }

        /** Whether the grantor standing {@code at} is inside its zone ({@code zones}: the policy's, by name). */
        public boolean holdsAt(At at, Function<String, Policy.Zone> zones) {
            if (zone == null && box == null) return true;
            if (at == null) return false;
            if (box != null) return box.contains(at.dim(), at.x(), at.y(), at.z());
            Policy.Zone z = zones.apply(zone);
            // A zone the owner removed holds nobody: the grant fails closed.
            return z != null && z.holds(at.dim(), new int[] {at.x(), at.y(), at.z()}, new int[] {at.x(), at.y(), at.z()});
        }

        /** In plain words for the grantor's receipt: "change their own state, move themself in zone arena". */
        public String words() {
            List<String> w = new ArrayList<>();
            for (String k : kinds) w.add(k.equals(LINES) ? "take their lines to the game master" : ua.zentix.almighty.policy.effect.Effect.words(k));
            String where = zone != null ? " in zone " + zone : box != null ? " in " + box.dim() + " " + xyz(box.from()) + " .. " + xyz(box.to()) : "";
            return String.join(", ", w) + where;
        }

        private static String xyz(int[] p) {
            return p[0] + " " + p[1] + " " + p[2];
        }
    }

    /** A written grant: its text as stored and the names its file's readers and writers are made of. */
    public record Written(String text, String grantor, String grantee) {}

    /**
     * Told when a person leaves a game or a mind ({@code /gm leave}, or their grant's file removed): WP4 drops their claims.
     * One leave may tell it more than once (the command for each target, then each removed file for its grantee), so a
     * listener is idempotent.
     */
    public interface Leave {
        void left(UUID person, String name, String target);
    }

    private final Path dir;
    private volatile java.util.function.LongSupplier clock;
    private final Object lock = new Object();
    private volatile Map<String, Grant> byPath = Map.of();
    private volatile boolean stale = true;
    private final List<Leave> leaves = new CopyOnWriteArrayList<>();

    /** {@code dir}: the world's tree folder ({@code FileTree.dir()}); its {@code rights/grants/} holds the grants. */
    public Grants(Path tree, java.util.function.LongSupplier clock) {
        this.dir = tree.resolve(DIR);
        this.clock = clock;
    }

    /** The clock grants end by (GameTest moves it past an end; null: the system's). */
    public void clock(java.util.function.LongSupplier c) {
        this.clock = c == null ? System::currentTimeMillis : c;
    }

    /** Whether {@code path} (a tree path) is a grant's file. */
    public static boolean isGrant(String path) {
        return path != null && path.startsWith(DIR) && path.length() > DIR.length();
    }

    public void onLeave(Leave l) {
        leaves.add(l);
    }

    /** Tell every {@link Leave} listener that {@code person} left {@code target} (a scope path). */
    public void left(UUID person, String name, String target) {
        for (Leave l : leaves) {
            try {
                l.left(person, name, target);
            } catch (RuntimeException e) {
                org.slf4j.LoggerFactory.getLogger(Grants.class).warn("Almighty grants: a leave listener failed: {}", e.toString());
            }
        }
    }

    /** A grant's file changed in a way the tree did not announce (a journal undo): read the folder again before the next decision. */
    public void stale() {
        stale = true;
    }

    /** Read every grant's file again now (after a write, undo or purge of one). */
    public void reload() {
        synchronized (lock) {
            Map<String, Grant> next = new LinkedHashMap<>();
            // rights/grants/<grantor>/<name>.json: one folder per grantor (history folders end .history and are skipped).
            try (Stream<Path> folders = Files.isDirectory(dir) ? Files.list(dir) : Stream.empty()) {
                for (Path folder : (Iterable<Path>) folders::iterator) {
                    String person = folder.getFileName().toString();
                    if (!Files.isDirectory(folder) || person.endsWith(".history")) continue;
                    try (Stream<Path> s = Files.list(folder)) {
                        for (Path f : (Iterable<Path>) s::iterator) {
                            String name = f.getFileName().toString();
                            if (!Files.isRegularFile(f) || !name.endsWith(".json")) continue;
                            Grant g = parse(DIR + person + "/" + name, Files.readString(f, StandardCharsets.UTF_8));
                            // Filed under someone else's folder (a hand edit): not theirs to give.
                            if (g != null && g.grantor().toLowerCase(Locale.ROOT).equals(person)) next.put(g.path(), g);
                        }
                    }
                }
            } catch (IOException | java.io.UncheckedIOException e) {
                org.slf4j.LoggerFactory.getLogger(Grants.class).warn("Almighty grants: {} not read: {}", dir, e.toString());
            }
            byPath = Map.copyOf(next);
            stale = false;
        }
    }

    private Map<String, Grant> index() {
        if (stale) reload();
        return byPath;
    }

    /** Every grant on file (live or expired), by path. */
    public Map<String, Grant> all() {
        return index();
    }

    /** The grant at {@code path}, or null. */
    public Grant at(String path) {
        return index().get(path);
    }

    /** The grant at {@code path} as last read, without reading the files again (null when none was). */
    public Grant cached(String path) {
        return byPath.get(path);
    }

    /** The live grants of {@code person}. */
    public List<Grant> of(UUID person) {
        long now = clock.getAsLong();
        List<Grant> out = new ArrayList<>();
        for (Grant g : index().values()) if (g.grantorId().equals(person) && g.live(now)) out.add(g);
        return out;
    }

    /**
     * Whether {@code person} lets a caller acting in {@code acting} do {@code kind} to them now: a live grant of theirs
     * reaches it and they stand inside its zone ({@code at}: where they are, null when offline).
     */
    public boolean consents(UUID person, String kind, Collection<String> acting, At at, Function<String, Policy.Zone> zones,
                            Function<String, Long> opened) {
        long now = clock.getAsLong();
        for (Grant g : index().values()) {
            if (g.grantorId().equals(person) && g.live(now) && g.reaches(kind, acting) && g.holdsAt(at, zones) && g.sameMind(opened)) return true;
        }
        return false;
    }

    /** Whether anyone has granted anything to a caller acting in {@code acting} (cheap: no effect needs reading again otherwise). */
    public boolean anyFor(Collection<String> acting) {
        long now = clock.getAsLong();
        for (Grant g : index().values()) {
            if (!g.live(now)) continue;
            for (String a : acting) if (ScopePaths.within(a, g.grantee())) return true;
        }
        return false;
    }

    /**
     * Whether {@code person} (a player's name) lets a caller acting in {@code acting} take their lines now: a live
     * {@link #LINES} grant of theirs reaches it, to the mind it was written for ({@code opened}).
     */
    public boolean lines(String person, Collection<String> acting, Function<String, Long> opened) {
        if (person == null || acting.isEmpty()) return false;
        long now = clock.getAsLong();
        for (Grant g : index().values()) {
            if (g.grantor().equalsIgnoreCase(person) && g.live(now) && g.reaches(LINES, acting) && g.sameMind(opened)) return true;
        }
        return false;
    }

    /**
     * The scope paths a caller acts in, for grants: the scope its call or rule runs in ({@code here}), and for a mind its
     * own tree and the scope it was opened in ({@code openedIn}: a live mind's, null when none), so a game's minds act
     * for that game.
     */
    public static List<String> acting(String mind, String here, Function<String, String> openedIn) {
        List<String> out = new ArrayList<>(3);
        if (here != null) out.add(here);
        if (mind != null) {
            out.add("mind:" + mind);
            String in = openedIn.apply(mind);
            if (in != null) out.add(in);
        }
        return out;
    }

    /**
     * Whether a grant's text (as written or as stored) gives {@link #LINES} alone: such a grant only says where the
     * person's own lines go, so their own request may write it, not only their click ({@code FileAccess#mayWriteGrant}).
     */
    public static boolean linesOnly(String text) {
        if (text == null || text.isBlank()) return false;
        try {
            JsonArray k = JsonParser.parseString(text).getAsJsonObject().getAsJsonArray("kinds");
            return k != null && k.size() == 1 && LINES.equals(k.get(0).getAsString());
        } catch (RuntimeException e) {
            return false;
        }
    }

    /**
     * A refusal to take {@code person}'s lines names them first among who can allow it ({@code grant_from}) and says how:
     * their join, a {@link #LINES} grant to {@code grantee}.
     */
    public static RpcException linesFrom(RpcException e, String person, String grantee) {
        e.detail("grant_from", array(person));
        JsonArray merged = array(person);
        if (e.details() != null && e.details().get("who_can_allow") instanceof JsonArray w) {
            for (JsonElement x : w) if (!x.getAsString().equalsIgnoreCase(person)) merged.add(x);
        }
        e.detail("who_can_allow", merged);
        String plain = e.details() != null && e.details().get("plain") instanceof JsonPrimitive p ? p.getAsString() + " " : "";
        e.detail("plain", plain + person + " can allow it by joining: their grant of \"" + LINES + "\" to " + grantee
                + " (" + DIR + "<name>.json), written by their click on a join button or on their own request to the mind serving them.");
        return e;
    }

    /**
     * The paths of {@code person}'s grants a leave of {@code target} ends: every grant whose grantee is {@code target}
     * or lies below it, or that reaches a caller acting in {@code target} (leaving a mind ends grants to the scope it
     * plays in, as far as that mind is concerned: the grant is the person's consent to that game). {@code target} null:
     * all of them.
     */
    public List<String> leaving(UUID person, String target) {
        List<String> out = new ArrayList<>();
        for (Grant g : index().values()) {
            if (!g.grantorId().equals(person)) continue;
            if (target == null || ScopePaths.within(g.grantee(), target) || ScopePaths.within(target, g.grantee())) out.add(g.path());
        }
        return out;
    }

    // ---- The text ------------------------------------------------------------------------------------------------

    /** A grant's stored text read back; null when it is not one (removed, damaged, or not written by the server's rules). */
    public static Grant parse(String path, String text) {
        if (text == null || text.isBlank()) return null;
        try {
            JsonObject o = JsonParser.parseString(text).getAsJsonObject();
            UUID id = UUID.fromString(o.get("grantor_id").getAsString());
            String grantor = o.get("grantor").getAsString();
            String grantee = o.get("grantee").getAsString();
            Set<String> kinds = new LinkedHashSet<>();
            for (JsonElement k : o.getAsJsonArray("kinds")) if (GRANTABLE.contains(k.getAsString())) kinds.add(k.getAsString());
            long until = Instant.parse(o.get("until").getAsString()).toEpochMilli();
            String zone = null;
            Box box = null;
            if (o.get("zone") instanceof JsonPrimitive z) zone = z.getAsString();
            else if (o.get("zone") instanceof JsonObject b) box = box(b);
            return new Grant(path, id, grantor, grantee, Set.copyOf(kinds), zone, box, until, o.get("grantee_since") instanceof JsonPrimitive s && s.isNumber() ? s.getAsLong() : 0);
        } catch (RuntimeException | RpcException e) {
            return null;
        }
    }

    /**
     * The text a grant's file stores, from what its writer gave: {@code grantee} (a mind's name or a scope path),
     * {@code kinds} (self kinds), {@code zone} (a zone's name or {@code {dim, from, to}}), {@code until} (an ISO time)
     * or {@code minutes} (default {@value #DEFAULT_MINUTES}); the server adds the grantor ({@code grantorName},
     * {@code grantorId}: whoever writes it, never the text's word), an absolute {@code until} and, for a grantee in a
     * mind's tree, {@code grantee_since}: when that mind was opened ({@code opened}: a live mind's opening time, null
     * when none), so a mind closed and opened again under the name is not consented to (400 when no such mind is
     * open). 400 for anything else.
     */
    public static Written normalize(String given, String grantorName, UUID grantorId, long now, Function<String, Long> opened) throws RpcException {
        JsonObject in;
        try {
            in = JsonParser.parseString(given).getAsJsonObject();
        } catch (RuntimeException e) {
            throw bad("its text is a JSON object");
        }
        for (String k : in.keySet()) {
            if (!Set.of("grantee", "kinds", "zone", "until", "minutes", "grantor", "grantor_id", "grantee_since").contains(k)) {
                throw bad("unknown field " + k + " (grantee, kinds, zone, until or minutes)");
            }
        }
        if (in.has("grantor") && !text(in.get("grantor")).equalsIgnoreCase(grantorName)
                || in.has("grantor_id") && !text(in.get("grantor_id")).equalsIgnoreCase(grantorId.toString())) {
            throw new RpcException(403, "policy", "A grant is written by the person who grants it: its grantor is whoever writes it ("
                    + grantorName + "), never a name in the text").detail("who_can_allow", array(grantorName));
        }
        if (!(in.get("grantee") instanceof JsonPrimitive g) || !g.isString()) throw bad("grantee: a mind's name (judge) or a scope path (mind:alex/bb)");
        String grantee = grantee(g.getAsString());
        if (!(in.get("kinds") instanceof JsonArray ks) || ks.isEmpty()) throw bad("kinds: what the grantee may do to the grantor, of " + String.join(", ", GRANTABLE));
        Set<String> kinds = new LinkedHashSet<>();
        for (JsonElement k : ks) {
            String id = k.isJsonPrimitive() ? k.getAsString() : "";
            if (!GRANTABLE.contains(id)) throw bad("kinds: \"" + id + "\" is not a kind a person grants (" + String.join(", ", KINDS)
                    + ": what they may do to themselves; " + LINES + ": their lines go to the grantee)");
            kinds.add(id);
        }
        long until;
        if (in.has("until") && in.has("minutes")) throw bad("until or minutes, not both");
        if (in.get("until") instanceof JsonPrimitive u) {
            try {
                until = OffsetDateTime.parse(u.getAsString()).toInstant().toEpochMilli();
            } catch (DateTimeParseException e) {
                try {
                    until = Instant.parse(u.getAsString()).toEpochMilli();
                } catch (DateTimeParseException e2) {
                    throw bad("until: an ISO time with its offset (2026-12-05T23:00:00Z)");
                }
            }
        } else if (in.get("minutes") instanceof JsonPrimitive m && m.isNumber()) {
            double minutes = m.getAsDouble();
            if (!(minutes > 0)) throw bad("minutes: more than 0");
            until = now + (long) Math.min(minutes * 60_000, MAX_MS);
        } else if (in.has("until") || in.has("minutes")) {
            throw bad("until: an ISO time; minutes: a number");
        } else {
            until = now + DEFAULT_MINUTES * 60_000;
        }
        if (until <= now) throw bad("until: a time still to come");
        if (until - now > MAX_MS) throw bad("until: at most 30 days ahead (the person renews it, or leaves earlier)");
        JsonObject out = new JsonObject();
        out.addProperty("grantor", grantorName);
        out.addProperty("grantor_id", grantorId.toString());
        out.addProperty("grantee", grantee);
        String root = ScopePaths.root(grantee);
        if (root.startsWith("mind:")) {
            Long since = opened.apply(root.substring(5));
            if (since == null) throw bad("grantee: no mind " + root.substring(5) + " is open (a grant is to a mind now running)");
            out.addProperty("grantee_since", since);
        }
        JsonArray k = new JsonArray();
        kinds.forEach(k::add);
        out.add("kinds", k);
        if (in.get("zone") instanceof JsonPrimitive z && z.isString()) {
            String name = z.getAsString().strip();
            if (!name.matches("[A-Za-z0-9_-]{1,64}")) throw bad("zone: a zone's name, or {dim, from: [x, y, z], to: [x, y, z]}");
            out.addProperty("zone", name);
        } else if (in.get("zone") instanceof JsonObject b) {
            Box box = box(b);
            JsonObject o = new JsonObject();
            o.addProperty("dim", box.dim());
            o.add("from", ints(box.from()));
            o.add("to", ints(box.to()));
            out.add("zone", o);
        } else if (in.has("zone") && !in.get("zone").isJsonNull()) {
            throw bad("zone: a zone's name, or {dim, from: [x, y, z], to: [x, y, z]}");
        }
        out.addProperty("until", Instant.ofEpochMilli(until).toString());
        // Pretty, so a person or owner reading the file reads it as written.
        return new Written(new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(out), grantorName, grantee);
    }

    /** A grantee as people read and type it: a mind's name for its tree ({@code judge}), else the scope path. */
    public static String shortName(String grantee) {
        return grantee.startsWith("mind:") && grantee.indexOf('/') < 0 ? grantee.substring(5) : grantee;
    }

    /** A grantee as stored: a scope path; a mind's bare name is its tree ({@code mind:<name>}). */
    public static String grantee(String given) throws RpcException {
        String g = given == null ? "" : given.strip();
        if (g.contains(":")) {
            try {
                return ScopePaths.resolve("mind:x", g);
            } catch (RpcException e) {
                throw bad("grantee: a mind's name (judge) or a scope path (mind:alex/bb)");
            }
        }
        String low = g.toLowerCase(Locale.ROOT);
        if (!ua.zentix.almighty.mind.Minds.NAME.matcher(low).matches()) throw bad("grantee: a mind's name (judge) or a scope path (mind:alex/bb)");
        return "mind:" + low;
    }

    private static Box box(JsonObject b) throws RpcException {
        try {
            String dim = b.has("dim") ? b.get("dim").getAsString() : "minecraft:overworld";
            if (!dim.contains(":")) dim = "minecraft:" + dim;
            return new Box(dim.toLowerCase(Locale.ROOT), xyz(b.getAsJsonArray("from")), xyz(b.getAsJsonArray("to")));
        } catch (RuntimeException e) {
            throw bad("zone: {dim, from: [x, y, z], to: [x, y, z]}");
        }
    }

    private static int[] xyz(JsonArray a) {
        if (a.size() != 3) throw new IllegalArgumentException("three numbers");
        return new int[] {a.get(0).getAsInt(), a.get(1).getAsInt(), a.get(2).getAsInt()};
    }

    private static JsonArray ints(int[] p) {
        JsonArray a = new JsonArray();
        for (int v : p) a.add(v);
        return a;
    }

    private static JsonArray array(String s) {
        JsonArray a = new JsonArray();
        a.add(s);
        return a;
    }

    private static String text(JsonElement e) {
        return e instanceof JsonPrimitive p && p.isString() ? p.getAsString() : "";
    }

    private static RpcException bad(String why) {
        return RpcException.badRequest("A grant (" + DIR + "<name>.json): " + why);
    }
}
