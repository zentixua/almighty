package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.policy.ContentLimits;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * What one command does, read from vanilla's parse by the server (feedback F4, design 2.1-2.3), never from the agent's
 * words: the literal {@code path} of the command that runs, its {@code kind} (the effect table's entry for that path
 * and whom it targets), the targets ({@code target}: none, entities, the requester's own, or other players' with their
 * names), where it acts, what it takes from the quotas, explosives, how many times an {@code execute} runs it, and the
 * content limit that refuses it ({@code refusal}, null if none).
 *
 * @param parsed   false when the command does not parse even at level 4: vanilla refuses it when it runs
 * @param matched  the table path that decided the kind; null for an unclassified (mod) command
 * @param undoable what an undo of its change can bring back (E3.8, the table's {@code journal|partial|none}); null when
 *                 not read from a table
 * @param mayHitPlayers whether a selector in it (its execute's too) may match players, whoever is online now, @s included
 *                 (G121: a pack's line runs later, for whoever is there and as whoever calls it)
 * @param targetPlaces where the non-player entities it acts on stand (G95: the claims they are in); never a place of
 *                 the command itself, so zones' boxes and area caps leave them out
 * @param spreads  whether what it sets off changes the world on later ticks by itself (an explosive it summons or
 *                 places; fire or a fluid it places): that lands on the world, whoever runs it
 * @param content  the content kinds it names ({@code RightsTable.CONTENT}), each with the line that says what: the
 *                 decision's first layer refuses one the subject does not hold (one decision path, E2.6)
 * @param visit    whether its other players are only named as where it lands, what it faces or rides, or a source
 *                 (tp @s Bob): it is about them ({@code target} others) but changes nothing of theirs
 * @param args     its arguments in plain words by vanilla's names ({@link Arg}): what a question, a receipt and the
 *                 memory's log say of it, never what decides it
 * @param unusual  the blocks out of the ordinary it writes, by name ({@link Unusual}): told in words as {@code args} are
 */
public record Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                     EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                     ContentLimits.Amounts amounts, long explosives, int forks, String refusal, double size, long liveSummons,
                     String undoable, List<At> targetPlaces, boolean mayHitPlayers, boolean spreads, Map<String, String> content,
                     boolean visit, Map<String, Arg> args, Unusual unusual) {
    /**
     * The blocks a write puts down that whoever is asked about it reads by name, however many ordinary ones stand
     * beside them: {@code blocks} that burn, flow, explode or are never built for others
     * ({@link EffectReader#unusual}), and {@code filled}, those that come with contents (a chest's items, a command
     * block's command, a spawner's mob). Ids without {@code minecraft:}.
     */
    public record Unusual(java.util.SortedSet<String> blocks, java.util.SortedSet<String> filled) {
        public static final Unusual NONE = new Unusual(java.util.Collections.emptySortedSet(), java.util.Collections.emptySortedSet());

        public boolean none() {
            return blocks.isEmpty() && filled.isEmpty();
        }
    }

    /**
     * One argument of the command that runs, as vanilla parsed it, for the plain words of a question or receipt
     * ({@code policy/Facts}): a selector or player name as whom it matched ({@link #who}), a position as the block it
     * resolves to ({@link #place}), anything else as the parse's own span of the text (an item, a count, a function).
     * An {@code execute}'s parts are keyed {@code execute.as} and {@code execute.at} (whom), {@code execute.on} (the
     * relation) and {@code execute.other} (any other condition or move).
     */
    public record Arg(String text, boolean place, Who who) {
        public static Arg text(String text) {
            return new Arg(text, false, null);
        }

        public static Arg place(int x, int y, int z) {
            return new Arg(x + " " + y + " " + z, true, null);
        }
    }

    /**
     * Whom a selector or player name matched when it was read: the requester (or what is theirs), other players (or what
     * is theirs, a named mob) by name where the command named them ({@code players}), counted where a selector matched
     * them ({@code others}: a requester is never told who stands where), and how many other entities.
     */
    public record Who(boolean self, List<String> players, int others, int entities) {
        public Who plus(Who o) {
            java.util.LinkedHashSet<String> names = new java.util.LinkedHashSet<>(players);
            names.addAll(o.players);
            return new Who(self || o.self, List.copyOf(names), others + o.others, entities + o.entities);
        }
    }

    /** Without unusual blocks (tests, simple callers): it writes none. */
    public Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                  EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                  ContentLimits.Amounts amounts, long explosives, int forks, String refusal, double size, long liveSummons,
                  String undoable, List<At> targetPlaces, boolean mayHitPlayers, boolean spreads, Map<String, String> content,
                  boolean visit, Map<String, Arg> args) {
        this(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks, refusal,
                size, liveSummons, undoable, targetPlaces, mayHitPlayers, spreads, content, visit, args, Unusual.NONE);
    }

    /** Without its arguments' words (tests, simple callers). */
    public Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                  EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                  ContentLimits.Amounts amounts, long explosives, int forks, String refusal, double size, long liveSummons,
                  String undoable, List<At> targetPlaces, boolean mayHitPlayers, boolean spreads, Map<String, String> content,
                  boolean visit) {
        this(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks, refusal,
                size, liveSummons, undoable, targetPlaces, mayHitPlayers, spreads, content, visit, Map.of());
    }

    /** Not a visit (tests, simple callers): what it names of others it changes. */
    public Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                  EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                  ContentLimits.Amounts amounts, long explosives, int forks, String refusal, double size, long liveSummons,
                  String undoable, List<At> targetPlaces, boolean mayHitPlayers, boolean spreads, Map<String, String> content) {
        this(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks, refusal,
                size, liveSummons, undoable, targetPlaces, mayHitPlayers, spreads, content, false);
    }

    /** Without whether it spreads or content kinds (tests, simple callers): it does not, none. */
    public Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                  EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                  ContentLimits.Amounts amounts, long explosives, int forks, String refusal, double size, long liveSummons,
                  String undoable, List<At> targetPlaces, boolean mayHitPlayers) {
        this(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks, refusal,
                size, liveSummons, undoable, targetPlaces, mayHitPlayers, false, Map.of());
    }

    /** Without whether a selector may match players (tests, simple callers): it may. */
    public Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                  EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                  ContentLimits.Amounts amounts, long explosives, int forks, String refusal, double size, long liveSummons,
                  String undoable, List<At> targetPlaces) {
        this(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks, refusal,
                size, liveSummons, undoable, targetPlaces, true);
    }

    /** A place in a dimension: where a targeted entity stands. */
    public record At(String dim, int x, int y, int z) {}

    public Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                  EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                  ContentLimits.Amounts amounts, long explosives, int forks, String refusal, double size, long liveSummons,
                  String undoable) {
        this(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks, refusal,
                size, liveSummons, undoable, List.of());
    }

    /** Without a size, live mobs (F9's fields) or undoable: what tests and simple callers build. */
    public Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                  EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                  ContentLimits.Amounts amounts, long explosives, int forks, String refusal) {
        this(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks, refusal,
                0, amounts.summons(), null);
    }

    /**
     * G126: as read, but with what an undo of it brings back set: a rule's or pack's change never records players (their
     * snapshot is taken only around a bridge call), so what it does to another player is none.
     */
    public Effect withUndoable(String u) {
        return new Effect(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks,
                refusal, size, liveSummons, u, targetPlaces, mayHitPlayers, spreads, content, visit, args, unusual);
    }

    /**
     * As read, but each selector told by its own text, not by whom it matched: for a command that runs after others which
     * may change that. {@code @s} stays whoever runs it.
     */
    public Effect asWritten() {
        Map<String, Arg> written = new java.util.LinkedHashMap<>(args);
        written.replaceAll((k, a) -> a.who() == null || !a.text().startsWith("@") || a.text().equals("@s") ? a
                : new Arg(a.text(), false, new Who(false, List.of(a.text()), 0, 0)));
        return new Effect(command, parsed, path, matched, kind, also, target, others, unknownTargets, dim, places, amounts, explosives, forks,
                refusal, size, liveSummons, undoable, targetPlaces, mayHitPlayers, spreads, content, visit, written, unusual);
    }

    /**
     * WP8: as read, but decided as {@code selfKind} on its targets' own behalf: every other player it acts on granted
     * that kind to the caller ({@code policy/Grants}), so it is what they may do to themselves (target self).
     */
    public Effect withConsent(String selfKind) {
        return new Effect(command, parsed, path, matched, selfKind, also, EffectTable.Target.SELF, others, unknownTargets, dim, places, amounts,
                explosives, forks, refusal, size, liveSummons, undoable, targetPlaces, mayHitPlayers, spreads, content, visit, args, unusual);
    }

    /**
     * Explosions this command makes (F9's limit {@code explosives}): summoned explosives (each fork's), or, for a
     * command its table calls {@code world.explosive} without summoning one (a mod's strike), one per fork.
     */
    public long explosions() {
        if (explosives > 0) return explosives;
        return kinds().contains("world.explosive") ? Math.max(1, forks) : 0;
    }

    public static final String READ = "read";
    /** A command no effect table names: never run above what the player could type themselves (design 2.5). */
    public static final String MODS = "mods";
    /** Deleting or regenerating a world or dimension (map tools a table classifies so); undo cannot bring it back. */
    public static final String RESET = "world.reset";
    /** Stopping the server through the restart wrapper ({@code stop}, E6.1): the owner's by default, liftable by a row. */
    public static final String RESTART = "server.restart";
    /** Making someone a vanilla operator (G100): level 4 for good, beyond any role; the owner's by default. */
    public static final String OP = "server.op";
    /**
     * The rights table's key for principle 5's default row (E3.9, ADR-2): an effect undo cannot restore
     * ({@link #unrestorable()}) asks the owner first, unless the profile lifts it.
     */
    public static final String UNRESTORABLE = "undoable.none";

    /**
     * Principle 5 (E3.9, ADR-2): what an undo of its change cannot bring back ({@code undoable = none}) and lands on
     * another player or the world itself: targets another player (or what they own; not a {@link #visit}, which
     * changes nothing of theirs), or a world kind (blocks, {@code world.*}, server administration, code) with no entity
     * target, or what spreads on its own ({@link #spreads}: a blast, fire, a fluid, a falling block reach past the
     * requester's own things). Not the requester's own things, not other entities (a killed or moved mob is the GM's own
     * play with the world's mobs), not chat.
     */
    public boolean unrestorable() {
        if (!parsed || !"none".equals(undoable) || kind == null) return false;
        // Words said to a player are no harm undo must repair (G57): a message, a title or a sound to another player, or
        // a rule's nightly omen to everyone, runs within the speaker's rights at once.
        if (kind.startsWith("chat.")) return false;
        if (target == EffectTable.Target.OTHERS && !visit || spreads) return true;
        if (target != EffectTable.Target.NONE) return false;
        return kind.equals("blocks") || kind.startsWith("world.") || kind.equals("server.admin") || kind.equals("code");
    }

    /**
     * The rights-table rows that are no effect kind, in plain words; each kind's own are in {@link Kinds}. What a refusal
     * says is missing.
     */
    private static final Map<String, String> ROW_WORDS = Map.of(
            "bots.disguise", "bots that look like players",
            "others.claims", "build in other players' claims", "speak.clicks", "chat buttons that act as whoever clicks",
            UNRESTORABLE, "what undo cannot restore, without the owner's word",
            "observe.players", "see where other players are and what they see",
            "undo.any", "undo what was made for other players and remove their rules");

    /** A kind or row in plain words: what a refusal says is missing (the name itself when it has none). */
    public static String words(String kind) {
        Kinds.Kind k = Kinds.get(kind);
        return k != null ? k.words() : ROW_WORDS.getOrDefault(kind, kind);
    }

    /** Every kind the command has: its own and those of what its execute does on the way ({@code execute summon}). */
    public java.util.Set<String> kinds() {
        java.util.Set<String> k = new java.util.LinkedHashSet<>();
        k.add(kind);
        k.addAll(also);
        return k;
    }

    /** The path written dotted, as the table names it. */
    public String dotted() {
        return String.join(".", path);
    }

    /** One plain line: {@code /tp Bob ~ ~ ~ → others.move (Bob)}. */
    public String plain() {
        StringBuilder b = new StringBuilder("/").append(ua.zentix.almighty.policy.CommandWalk.unslash(command)).append(" → ");
        if (!parsed) return b.append("does not parse (the game refuses it)").toString();
        b.append(String.join(" + ", kinds()));
        if (!others.isEmpty()) b.append(" (").append(String.join(", ", others.values())).append(')');
        else if (target != EffectTable.Target.NONE) b.append(" (").append(target.id()).append(')');
        if (unknownTargets) b.append(", targets unknown");
        if (forks > 1) b.append(", runs ").append(forks).append(" times");
        if (undoable != null) b.append(", undo: ").append(undoable);
        if (!content.isEmpty()) b.append("; content: ").append(String.join(", ", content.keySet()));
        if (refusal != null) b.append("; refused: ").append(refusal);
        return b.toString();
    }

    public JsonObject json() {
        JsonObject o = new JsonObject();
        o.addProperty("command", command);
        o.addProperty("parsed", parsed);
        o.addProperty("path", dotted());
        if (matched != null) o.addProperty("matched", matched);
        o.addProperty("kind", kind);
        if (!also.isEmpty()) {
            JsonArray a = new JsonArray();
            also.forEach(a::add);
            o.add("also", a);
        }
        o.addProperty("target", target.id());
        if (!others.isEmpty()) {
            JsonArray a = new JsonArray();
            others.values().forEach(a::add);
            o.add("others", a);
        }
        if (unknownTargets) o.addProperty("unknown_targets", true);
        if (dim != null) o.addProperty("dimension", dim);
        if (!places.isEmpty()) {
            JsonArray a = new JsonArray();
            for (int[] p : places) {
                JsonArray one = new JsonArray();
                for (int c : p) one.add(c);
                a.add(one);
            }
            o.add("places", a);
        }
        if (!amounts.none()) {
            JsonObject q = new JsonObject();
            q.addProperty("items", amounts.items());
            q.addProperty("blocks", amounts.blocks());
            q.addProperty("summons", amounts.summons());
            o.add("takes", q);
        }
        if (explosives > 0) o.addProperty("explosives", explosives);
        if (forks != 1) o.addProperty("forks", forks);
        if (undoable != null) o.addProperty("undoable", undoable);
        if (spreads) o.addProperty("spreads", true);
        if (refusal != null) o.addProperty("refusal", refusal);
        if (!content.isEmpty()) {
            JsonObject c = new JsonObject();
            content.forEach(c::addProperty);
            o.add("content", c);
        }
        return o;
    }
}
