package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;

/**
 * Effect kinds of commands as data (feedback F4, design 2.3): {@code data/<namespace>/almighty/effects/<name>.json},
 * {@code {"commands": {"<dotted literal path>": "<kind>" | {"self"|"others"|"entities"|"none": "<kind>"}
 * | {"kind": "<kind>", "size": "<argument name>", "reach": <blocks>, "undoable": "<value>"}},
 * "undoable": {"<kind>": "journal|partial|none"}}}: {@code size} names the numeric argument
 * that is an explosion's size (a mod strike's yield), summed against the profile's {@code explosive_size} limit (F9);
 * {@code reach} is how far from the places the command names it can change blocks (a mod's strike): the box it holds for
 * its request ({@code world/Holds}) is widened by it (none when absent; at most {@link #MAX_REACH}); {@code "caps": {"<argument>": <max>}} (in either
 * form) bounds a numeric argument, summed over the forks, past which the command is refused below the owner as a content
 * limit (G101: a particle count that freezes every client that sees it); {@code "as_others": "<kind>"} is the kind when
 * an {@code execute} makes another player run it (G109: speaking or spending as them); {@code "box": ["<corner>",
 * "<corner>"]} names the two coordinate arguments of the box the command writes, counted per fork for the tick's volume
 * bound ({@code CommandVolume}) and charged as blocks (with what each placed block carries), and copied by the journal
 * before and after it runs ({@code audit/CommandRecord}); a third element names the destination corner of a copy
 * ({@code clone}); {@code "at": "<coordinate argument>"} names where it spawns entities ({@code summon}), which the
 * journal tags for undo. An argument named differently on another game version is given as alternatives,
 * {@code "target|targetPos"}. Vanilla's
 * table ships as {@code data/minecraft/almighty/effects/vanilla.json}; a mod or datapack adds its own file (Incoming's
 * strikes as {@code world.explosive}) or overrides one by the same path in a higher pack, as notes are overridden.
 * Files apply in id order, so a later file's path replaces an earlier one's. The longest path prefix decides
 * ({@code data.get.entity} → {@code data.get}); a command no entry names is {@code mods}.
 *
 * <p>{@code undoable} (E3.8, ADR-2) says what an undo of the command's change can bring back: {@code journal} (all of
 * it, while nothing changed since), {@code partial} (some of it: say what is left), {@code none} (nothing). The
 * top-level object gives each kind's default (later files override per kind; a kind no file names is {@code none});
 * an entry overrides it with {@code "undoable"}: one value, or by target ({@code {"self": "none", "entities":
 * "journal"}}) beside the kinds by target. Every kind some entry or default marks {@code journal} is backed by a GameTest
 * that performs it and reverts it ({@code GmUndoKindGameTests.everyJournalKindHasATest}); {@code read} changes nothing.
 *
 * <p>Conflicts are settled from kinds (E8.6, ADR-12), so a mod's or datapack's command joins by its table alone:
 * {@code "lane": {"<kind>": true}} names the kinds whose commands change a setting the whole server shares (the global
 * lane, {@code world/GlobalLane}); {@code "holds": {"<kind>": true}} the kinds whose commands hold the box they act in
 * for their request ({@code world/Holds}). An entry overrides its kind's: {@code "lane": false} keeps it out (scores and
 * teams are many settings, not one), {@code "lane": <n>} puts it in with its first {@code n} parsed nodes (literals or
 * arguments, as typed) naming the setting ({@code gamerule <rule>}; else the root); {@code "holds": true|false}.
 * {@code "claims": {"<kind>": true}} names the kinds that change what is at a place (summon, kill or rewrite entities,
 * explode, take, harm): claims guard the entities their commands target and where they summon or set off (G95).
 *
 * <p>{@code "consent": false} (gm-sessions WP8) keeps an entry's act on another player out of what a person's grant
 * covers ({@code policy/Grants}): a grant lets a game do to someone what they may do to themselves, but never what
 * undo cannot give back to them however it is named (kill, damage, a lethal attribute); default true.
 *
 * <p>Prior art: datapack JSON read through the resource manager, as tags and the mod's notes are; Brigadier's literal
 * path written dotted as FTB Ranks and Vanilla Permissions name command nodes.
 */
public final class EffectTable {
    public static final String DIR = "almighty/effects";
    /** Every kind a table may name: the profiles' vocabulary and the map reset ({@link Kinds}). */
    public static final Set<String> KINDS = Kinds.IDS;

    /** Whom a command's targets are, most significant last. */
    public enum Target {
        NONE, ENTITIES, SELF, OTHERS;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** What an undo of a command's change can bring back (E3.8), weakest first. */
    public enum Undoable {
        NONE, PARTIAL, JOURNAL;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        static Undoable of(JsonElement v) {
            if (v != null && v.isJsonPrimitive()) {
                for (Undoable u : values()) if (u.id().equals(v.getAsString())) return u;
            }
            throw new IllegalArgumentException("undoable: journal, partial or none");
        }

        /** The weaker of two: what a call of several commands can promise. */
        public static Undoable min(Undoable a, Undoable b) {
            return a == null ? b : b == null ? a : a.ordinal() <= b.ordinal() ? a : b;
        }
    }

    /** The largest reach a table may name (blocks): a held box of about 64 by 64 chunks. */
    public static final int MAX_REACH = 512;

    /**
     * One path's kind: the same for any target, or by target; {@code undoable} by target overrides the kind's default
     * (empty: the default).
     */
    public record Entry(String kind, Map<Target, String> byTarget, String size, int reach, Map<Target, Undoable> undoable, Integer lane,
                        Boolean holds, Map<String, Double> caps, String asOthers, List<String> box, String at, boolean consent) {
        public Entry(String kind, Map<Target, String> byTarget) {
            this(kind, byTarget, null, 0, Map.of(), null, null, Map.of(), null, null, null, true);
        }

        /** The box and spawn place an earlier file named, where this entry names none (an override keeps them). */
        Entry keeping(Entry earlier) {
            return new Entry(kind, byTarget, size, reach, undoable, lane, holds, caps, asOthers, box != null ? box : earlier.box,
                    at != null ? at : earlier.at, consent);
        }

        /**
         * The argument of {@code names} (a {@code box} element or {@code at}: alternatives by {@code |}, as an argument is
         * named on another game version) that {@code arguments} holds; null if none.
         */
        public static String argument(String names, java.util.Set<String> arguments) {
            for (String n : names.split("\\|")) if (arguments.contains(n)) return n;
            return null;
        }

        /** The entry's own undoable for a target; null: the kind's default. */
        public Undoable undoable(Target t) {
            return undoable.get(t);
        }

        public String kind(Target t) {
            if (kind != null) return kind;
            String k = byTarget.get(t);
            if (k != null) return k;
            // A target the entry does not name: the nearest one that is at least as strong.
            for (int i = t.ordinal() + 1; i < Target.values().length; i++) {
                k = byTarget.get(Target.values()[i]);
                if (k != null) return k;
            }
            for (int i = t.ordinal() - 1; i >= 0; i--) {
                k = byTarget.get(Target.values()[i]);
                if (k != null) return k;
            }
            return Effect.MODS;
        }
    }

    /** A path found in the table: the prefix that matched and its entry. */
    public record Match(String prefix, Entry entry) {}

    public static final EffectTable EMPTY = new EffectTable(Map.of(), Map.of());

    private final Map<String, Entry> paths;
    private final Map<String, Undoable> kindUndoable;
    private final Map<String, Boolean> kindLane;
    private final Map<String, Boolean> kindHolds;
    private final Map<String, Boolean> kindClaims;
    /** Paths the game's own table names, whatever file overrides them. */
    private final java.util.Set<String> vanilla;

    EffectTable(Map<String, Entry> paths, Map<String, Undoable> kindUndoable) {
        this(paths, kindUndoable, Map.of(), Map.of(), Map.of(), java.util.Set.of());
    }

    EffectTable(Map<String, Entry> paths, Map<String, Undoable> kindUndoable, Map<String, Boolean> kindLane, Map<String, Boolean> kindHolds,
                Map<String, Boolean> kindClaims, java.util.Set<String> vanilla) {
        this.paths = Map.copyOf(paths);
        this.kindUndoable = Map.copyOf(kindUndoable);
        this.kindLane = Map.copyOf(kindLane);
        this.kindHolds = Map.copyOf(kindHolds);
        this.kindClaims = Map.copyOf(kindClaims);
        this.vanilla = java.util.Set.copyOf(vanilla);
    }

    /** Whether {@code m} is a command of the game's own ({@code data/minecraft/almighty/effects}), whose arguments are known to say all it acts on. */
    public boolean vanilla(Match m) {
        return vanilla.contains(m.prefix());
    }

    /**
     * Whether claims guard what a command of one of {@code kinds} acts on beyond blocks (G95: the entities it targets,
     * where it summons or sets off): the kinds that change what is at a place, the tables' top-level {@code claims}.
     */
    public boolean claimed(java.util.Collection<String> kinds) {
        for (String k : kinds) if (kindClaims.getOrDefault(k, false)) return true;
        return false;
    }

    /** How a command (its literal path, after {@code execute … run}) takes part in settling conflicts (E8.6). */
    public record Conflicts(int laneDepth, boolean holds, int reach) {
        static final Conflicts NONE = new Conflicts(0, false, 0);
    }

    /**
     * Whether the command at {@code path} changes a shared setting ({@code laneDepth}: how many of its first nodes name
     * the setting, 0 if it is none) and whether it holds the box it acts in. Read
     * for the kind the entry gives a command without targets: settings and blocks have none. A command no table names
     * ({@code mods}) does neither: its own table classifies it.
     */
    public Conflicts conflicts(List<String> path) {
        Match m = lookup(path);
        if (m == null) return Conflicts.NONE;
        Entry e = m.entry();
        String kind = e.kind(Target.NONE);
        int depth = e.lane() != null ? e.lane() : kindLane.getOrDefault(kind, false) ? 1 : 0;
        boolean holds = e.holds() != null ? e.holds() : kindHolds.getOrDefault(kind, false);
        return new Conflicts(depth, holds, e.reach());
    }

    /** A kind's default undoable; {@code none} when no file names it (never promise what is not tested). */
    public Undoable undoable(String kind) {
        return kindUndoable.getOrDefault(kind, Undoable.NONE);
    }

    /**
     * What an undo brings back of a command whose path matched {@code m} (null: unclassified), for its target, read as
     * {@code kind} (the reader may raise a kind: a harmful effect, a summoned explosive): the entry's own value, else
     * the kind's default.
     */
    public Undoable undoable(Match m, Target t, String kind) {
        Undoable own = m == null ? null : m.entry().undoable(t);
        return own != null ? own : undoable(kind);
    }

    /**
     * Every kind some entry or default marks {@code journal} (each needs a GameTest that performs and reverts it), and
     * where: {@code kind → [path or "default"]}.
     */
    public Map<String, java.util.SortedSet<String>> journalKinds() {
        Map<String, java.util.SortedSet<String>> out = new TreeMap<>();
        kindUndoable.forEach((k, u) -> {
            if (u == Undoable.JOURNAL) out.computeIfAbsent(k, x -> new java.util.TreeSet<>()).add("default");
        });
        paths.forEach((p, e) -> {
            for (Target t : Target.values()) {
                String k = e.kind(t);
                Undoable own = e.undoable(t);
                if ((own != null ? own : undoable(k)) == Undoable.JOURNAL && (e.kind != null || e.byTarget.containsKey(t))) {
                    out.computeIfAbsent(k, x -> new java.util.TreeSet<>()).add(p);
                }
            }
        });
        return out;
    }

    public int size() {
        return paths.size();
    }

    /**
     * How the journal records a command (undo reverts only what the GM's own operations recorded, at the operation,
     * {@code audit/CommandRecord}): {@code NOTHING} for reads and chat; {@code BOX} copies the box its entry names before
     * and after it runs; {@code AT} tags the entities new where it spawns them; {@code ITEMS} diffs the slots of the
     * players it targets; {@code SETTINGS} is recorded by the global lane ({@code world/Globals}); {@code PARTIAL}: undo
     * does not bring it back (its table says none or partial), so its change is partial; {@code UNRECORDED}: the table
     * says journal yet names no way to record it (a mod's entry without a box), so its change is partial too.
     */
    public enum Recorded { NOTHING, BOX, AT, ITEMS, SETTINGS, PARTIAL, UNRECORDED }

    /** Kinds whose commands change nothing undo could bring back: reads, looks and chat ({@link Kinds.Trait#READS}). */
    public static boolean readLike(String kind) {
        return Kinds.is(kind, Kinds.Trait.READS);
    }

    /** How the journal records the command whose path matched {@code m} (null: unclassified, a mod's). */
    public Recorded recorded(Match m) {
        if (m == null) return undoable(Effect.MODS) == Undoable.JOURNAL ? Recorded.UNRECORDED : Recorded.PARTIAL;
        Entry e = m.entry();
        Undoable weakest = null;
        boolean settings = true;
        for (Target t : Target.values()) {
            String k = e.kind(t);
            if (readLike(k)) continue;
            weakest = Undoable.min(weakest, undoable(m, t, k));
            if (!k.equals("world.shared") && !k.equals("world.rules")) settings = false;
        }
        if (weakest == null) return Recorded.NOTHING;
        Undoable here = undoable(m, Target.NONE, e.kind(Target.NONE));
        if (e.box() != null) return here == Undoable.NONE ? Recorded.PARTIAL : Recorded.BOX;
        if (e.at() != null) return here == Undoable.NONE ? Recorded.PARTIAL : Recorded.AT;
        for (Target t : List.of(Target.SELF, Target.OTHERS)) {
            if (Kinds.is(e.kind(t), Kinds.Trait.ITEMS) && undoable(m, t, e.kind(t)) == Undoable.JOURNAL) return Recorded.ITEMS;
        }
        if (weakest != Undoable.JOURNAL) return Recorded.PARTIAL;
        return settings ? Recorded.SETTINGS : Recorded.UNRECORDED;
    }

    /** Every path whose entry says journal for some target: what the journal must record ({@link #recorded}). */
    public java.util.Set<String> paths() {
        return paths.keySet();
    }

    /** The longest prefix of {@code path} (dotted literals) the table names; null if none. */
    public Match lookup(List<String> path) {
        for (int n = path.size(); n > 0; n--) {
            String p = String.join(".", path.subList(0, n));
            Entry e = paths.get(p);
            if (e != null) return new Match(p, e);
        }
        return null;
    }

    /**
     * Tables from JSON texts, applied in the map's order (later paths replace earlier ones); a file that cannot be
     * read is named in {@code errors} and skipped, a bad entry likewise.
     */
    public static EffectTable parse(Map<String, String> files, List<String> errors) {
        Map<String, Entry> out = new LinkedHashMap<>();
        java.util.Set<String> vanilla = new java.util.HashSet<>();
        Map<String, Undoable> kinds = new LinkedHashMap<>();
        Map<String, Boolean> lane = new LinkedHashMap<>(), holds = new LinkedHashMap<>(), claims = new LinkedHashMap<>();
        files.forEach((name, text) -> {
            JsonObject root;
            try {
                JsonElement e = JsonParser.parseString(text);
                if (!e.isJsonObject()) throw new IllegalArgumentException("not a JSON object");
                root = e.getAsJsonObject();
            } catch (RuntimeException e) {
                errors.add(name + ": " + e.getMessage());
                return;
            }
            if (root.has("undoable")) {
                if (root.get("undoable") instanceof JsonObject u) {
                    for (Map.Entry<String, JsonElement> k : u.entrySet()) {
                        try {
                            kinds.put(kind(k.getKey()), Undoable.of(k.getValue()));
                        } catch (IllegalArgumentException e) {
                            errors.add(name + ": undoable: " + k.getKey() + ": " + e.getMessage());
                        }
                    }
                } else {
                    errors.add(name + ": undoable: an object of kinds");
                }
            }
            kindFlags(root, "lane", name, lane, errors);
            kindFlags(root, "holds", name, holds, errors);
            kindFlags(root, "claims", name, claims, errors);
            if (!(root.get("commands") instanceof JsonObject commands)) {
                if (!root.has("undoable") && !root.has("lane") && !root.has("holds") && !root.has("claims")) errors.add(name + ": no \"commands\" object");
                return;
            }
            for (Map.Entry<String, JsonElement> c : commands.entrySet()) {
                String path = c.getKey().toLowerCase(Locale.ROOT);
                try {
                    Entry entry = entry(c.getValue()), earlier = out.get(path);
                    // The box and the spawn place are what the command writes, not a judgement: an override that leaves
                    // them out keeps them (the volume bound, the quota and the journal's recording stay on).
                    if (earlier != null) entry = entry.keeping(earlier);
                    out.put(path, entry);
                    if (name.startsWith("minecraft:")) vanilla.add(path);
                } catch (IllegalArgumentException e) {
                    errors.add(name + ": " + path + ": " + e.getMessage());
                }
            }
        });
        return new EffectTable(out, kinds, lane, holds, claims, vanilla);
    }

    /** A top-level {@code {"<kind>": true|false}} object (lane, holds, claims): later files override per kind. */
    private static void kindFlags(JsonObject root, String key, String name, Map<String, Boolean> into, List<String> errors) {
        if (!root.has(key)) return;
        if (!(root.get(key) instanceof JsonObject o)) {
            errors.add(name + ": " + key + ": an object of kinds");
            return;
        }
        for (Map.Entry<String, JsonElement> k : o.entrySet()) {
            try {
                if (!(k.getValue() instanceof com.google.gson.JsonPrimitive b) || !b.isBoolean()) throw new IllegalArgumentException("true or false");
                into.put(kind(k.getKey()), b.getAsBoolean());
            } catch (IllegalArgumentException e) {
                errors.add(name + ": " + key + ": " + k.getKey() + ": " + e.getMessage());
            }
        }
    }

    /** An entry's {@code lane}: false (never), or how many literals name the setting (1 to 8). */
    private static Integer lane(JsonElement v) {
        if (v instanceof com.google.gson.JsonPrimitive p) {
            if (p.isBoolean() && !p.getAsBoolean()) return 0;
            if (p.isNumber() && p.getAsInt() >= 1 && p.getAsInt() <= 8 && p.getAsDouble() == p.getAsInt()) return p.getAsInt();
        }
        throw new IllegalArgumentException("lane: false, or how many literals name the setting (1 to 8)");
    }

    private static Boolean holds(JsonElement v) {
        if (v instanceof com.google.gson.JsonPrimitive p && p.isBoolean()) return p.getAsBoolean();
        throw new IllegalArgumentException("holds: true or false");
    }

    private static Map<Target, Undoable> undoable(JsonElement v) {
        Map<Target, Undoable> out = new java.util.EnumMap<>(Target.class);
        if (v.isJsonObject()) {
            for (Map.Entry<String, JsonElement> t : v.getAsJsonObject().entrySet()) out.put(target(t.getKey()), Undoable.of(t.getValue()));
            if (out.isEmpty()) throw new IllegalArgumentException("undoable: a value or values by target");
        } else {
            Undoable u = Undoable.of(v);
            for (Target t : Target.values()) out.put(t, u);
        }
        return out;
    }

    private static Target target(String key) {
        try {
            return Target.valueOf(key.toUpperCase(Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("unknown target " + key + " (self, others, entities, none)");
        }
    }

    private static Entry entry(JsonElement v) {
        if (v.isJsonPrimitive()) return new Entry(kind(v.getAsString()), Map.of());
        if (!v.isJsonObject()) throw new IllegalArgumentException("a kind or an object of kinds by target");
        if (v.getAsJsonObject().has("kind")) {
            JsonObject o = v.getAsJsonObject();
            for (String k : o.keySet()) {
                if (!Set.of("kind", "size", "reach", "undoable", "lane", "holds", "caps", "as_others", "box", "at", "consent").contains(k)) {
                    throw new IllegalArgumentException("unknown key " + k + " (kind, size, reach, undoable, lane, holds, caps, as_others, box, at, consent)");
                }
            }
            if (!o.get("kind").isJsonPrimitive()) throw new IllegalArgumentException("kind: a kind");
            String size = null;
            if (o.has("size")) {
                if (!o.get("size").isJsonPrimitive()) throw new IllegalArgumentException("size: an argument name");
                size = o.get("size").getAsString();
            }
            int reach = 0;
            if (o.has("reach")) {
                if (!(o.get("reach") instanceof com.google.gson.JsonPrimitive r) || !r.isNumber() || r.getAsInt() < 1 || r.getAsInt() > MAX_REACH) {
                    throw new IllegalArgumentException("reach: blocks, 1 to " + MAX_REACH);
                }
                reach = o.get("reach").getAsInt();
            }
            return new Entry(kind(o.get("kind").getAsString()), Map.of(), size, reach, o.has("undoable") ? undoable(o.get("undoable")) : Map.of(),
                    o.has("lane") ? lane(o.get("lane")) : null, o.has("holds") ? holds(o.get("holds")) : null,
                    o.has("caps") ? caps(o.get("caps")) : Map.of(), o.has("as_others") ? asOthers(o.get("as_others")) : null,
                    o.has("box") ? box(o.get("box")) : null, o.has("at") ? at(o.get("at")) : null, !o.has("consent") || consent(o.get("consent")));
        }
        Map<Target, String> by = new java.util.EnumMap<>(Target.class);
        Map<Target, Undoable> undo = Map.of();
        Integer lane = null;
        Boolean holds = null;
        Map<String, Double> caps = Map.of();
        String asOthers = null;
        List<String> box = null;
        String at = null;
        boolean consent = true;
        for (Map.Entry<String, JsonElement> t : v.getAsJsonObject().entrySet()) {
            if (t.getKey().equals("consent")) {
                consent = consent(t.getValue());
                continue;
            }
            if (t.getKey().equals("box")) {
                box = box(t.getValue());
                continue;
            }
            if (t.getKey().equals("at")) {
                at = at(t.getValue());
                continue;
            }
            if (t.getKey().equals("as_others")) {
                asOthers = asOthers(t.getValue());
                continue;
            }
            if (t.getKey().equals("caps")) {
                caps = caps(t.getValue());
                continue;
            }
            if (t.getKey().equals("undoable")) {
                undo = undoable(t.getValue());
                continue;
            }
            if (t.getKey().equals("lane")) {
                lane = lane(t.getValue());
                continue;
            }
            if (t.getKey().equals("holds")) {
                holds = holds(t.getValue());
                continue;
            }
            Target target = target(t.getKey());
            if (!t.getValue().isJsonPrimitive()) throw new IllegalArgumentException(t.getKey() + ": a kind");
            by.put(target, kind(t.getValue().getAsString()));
        }
        if (by.isEmpty()) throw new IllegalArgumentException("no kinds");
        return new Entry(null, by, null, 0, undo, lane, holds, caps, asOthers, box, at, consent);
    }

    private static boolean consent(JsonElement v) {
        if (!(v instanceof com.google.gson.JsonPrimitive p) || !p.isBoolean()) throw new IllegalArgumentException("consent: true or false");
        return p.getAsBoolean();
    }

    /**
     * {@code ["<corner>", "<corner>"]}: the two coordinate arguments of the box a command writes; a third names the
     * destination corner of a copy of that box ({@code clone}), which the journal records too.
     */
    private static List<String> box(JsonElement v) {
        if (!(v instanceof com.google.gson.JsonArray a) || a.size() < 2 || a.size() > 3) {
            throw new IllegalArgumentException("box: [\"<corner argument>\", \"<corner argument>\"] or with a third, the destination corner");
        }
        List<String> out = new java.util.ArrayList<>();
        for (JsonElement e : a) out.add(argumentNames("box", e));
        return List.copyOf(out);
    }

    /** {@code "<coordinate argument>"}: where a command spawns entities ({@code summon}'s {@code pos}). */
    private static String at(JsonElement v) {
        return argumentNames("at", v);
    }

    /** An argument name, or alternatives by {@code |} (one game version's name and another's). */
    private static String argumentNames(String key, JsonElement v) {
        if (!(v instanceof com.google.gson.JsonPrimitive p) || !p.isString() || p.getAsString().isBlank()
                || java.util.Arrays.stream(p.getAsString().split("\\|", -1)).anyMatch(String::isBlank)) {
            throw new IllegalArgumentException(key + ": a coordinate argument's name, or names by |");
        }
        return p.getAsString();
    }

    private static String asOthers(JsonElement v) {
        if (!v.isJsonPrimitive()) throw new IllegalArgumentException("as_others: a kind");
        return kind(v.getAsString());
    }

    private static Map<String, Double> caps(JsonElement v) {
        if (!(v instanceof JsonObject o) || o.isEmpty()) throw new IllegalArgumentException("caps: {\"<argument>\": <max>}");
        Map<String, Double> out = new java.util.LinkedHashMap<>();
        for (Map.Entry<String, JsonElement> c : o.entrySet()) {
            if (!(c.getValue() instanceof com.google.gson.JsonPrimitive n) || !n.isNumber() || n.getAsDouble() < 0) {
                throw new IllegalArgumentException("caps." + c.getKey() + ": a number, 0 or more");
            }
            out.put(c.getKey(), n.getAsDouble());
        }
        return Map.copyOf(out);
    }

    private static String kind(String k) {
        if (!KINDS.contains(k)) throw new IllegalArgumentException("unknown kind " + k);
        return k;
    }

    /**
     * The data tables, then the owner's own files {@code config/almighty/effects/*.json} (in name order), which win:
     * an owner classifies a mod's commands without a datapack ("Incoming strikes are explosive").
     */
    public static EffectTable fromDataAndOwner(ResourceManager resources, java.nio.file.Path ownerDir, List<String> errors) {
        Map<String, String> texts = dataTexts(resources, errors);
        for (java.nio.file.Path f : ownerFiles(ownerDir)) {
            try {
                texts.put("config:" + f.getFileName(), java.nio.file.Files.readString(f, java.nio.charset.StandardCharsets.UTF_8));
            } catch (IOException e) {
                errors.add("config/almighty/effects/" + f.getFileName() + ": " + e.getMessage());
            }
        }
        return parse(texts, errors);
    }

    /** The owner's effect files, by name; none when the folder is absent or unreadable. */
    public static List<java.nio.file.Path> ownerFiles(java.nio.file.Path dir) {
        if (dir == null || !java.nio.file.Files.isDirectory(dir)) return List.of();
        try (var s = java.nio.file.Files.list(dir)) {
            return s.filter(f -> f.getFileName().toString().endsWith(".json") && java.nio.file.Files.isRegularFile(f)).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static Map<String, String> dataTexts(ResourceManager resources, List<String> errors) {
        Map<ResourceLocation, Resource> found = new TreeMap<>(resources.listResources(DIR, f -> f.getPath().endsWith(".json")));
        Map<String, String> texts = new LinkedHashMap<>();
        found.forEach((id, r) -> {
            try (BufferedReader reader = r.openAsReader()) {
                texts.put(id.toString(), reader.lines().collect(java.util.stream.Collectors.joining("\n")));
            } catch (IOException e) {
                errors.add(id + ": " + e.getMessage());
            }
        });
        return texts;
    }
}
