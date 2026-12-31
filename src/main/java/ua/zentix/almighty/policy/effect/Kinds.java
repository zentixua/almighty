package ua.zentix.almighty.policy.effect;

import java.util.EnumSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * The effect kinds, the whole vocabulary of what a request does, in one place: each kind's id, its plain
 * words in a refusal ({@link Effect#words}) and in the owner's setup summary ({@code Setup}), and what the code does
 * with it ({@link Trait}).
 *
 * <p>Why Java and not the effect tables: the vocabulary is closed (a table naming another kind is an error, and the
 * code branches on these ids), and each trait names a mechanism of the mod rather than a classification: what the
 * journal records for a kind ({@link Trait#READS}, {@link Trait#PLAYERS}) and the safety floor a click can never lift
 * ({@link Trait#NEVER_GRANTED}, whatever a profile or a datapack says). What a table may tune per kind (its undo default,
 * the global lane, holds, claims) is read from the tables ({@link EffectTable}).
 */
public final class Kinds {
    /** What the code does with a kind. */
    public enum Trait {
        /** Changes nothing undo could bring back (reads, looks and chat): the journal records nothing for it. */
        READS,
        /** Acts on players: the journal diffs what it keeps of those it targets, where its table says some of it comes back. */
        PLAYERS,
        /**
         * Never given to a role by a click, whatever a profile says (agent-safety 2.8): harm to others, the world's rules,
         * server administration, code, unclassified mod commands, a map reset, stopping the server, making an operator.
         * The owner lifts it in their copy of the profile.
         */
        NEVER_GRANTED,
        /** A table may name it, no profile role holds it (the map reset). */
        TABLE_ONLY
    }

    /** One kind: its id, its words in a refusal, its words in a setup summary (null: the id) and its traits. */
    public record Kind(String id, String words, String plain, Set<Trait> traits) {
        public boolean is(Trait t) {
            return traits.contains(t);
        }
    }

    /** Every kind, in the order the profiles' vocabulary lists them. */
    public static final List<Kind> ALL = List.of(
            kind(Effect.READ, "look at the world", "look things up", Trait.READS),
            kind("chat.reply", "reply to the requester", "get replies", Trait.READS),
            kind("chat.all", "speak to everyone", "have the GM speak to everyone", Trait.READS),
            kind("blocks", "change blocks", "build and change blocks"),
            kind("self.move", "move themself", "teleport themselves", Trait.PLAYERS),
            kind("self.state", "change their own state", "get effects, XP, healing", Trait.PLAYERS),
            kind("self.creative", "creative or spectator mode for themself", "switch themselves to creative", Trait.PLAYERS),
            kind("self.items", "items for themself", "get items", Trait.PLAYERS),
            kind("spawn", "summon or change mobs", "summon mobs"),
            kind("world.shared", "time and weather", "change time and weather"),
            kind("world.explosive", "explosions", "use explosives and fire"),
            kind("others.give", "gifts to other players", "give to others", Trait.PLAYERS),
            kind("others.move", "move other players", "teleport others", Trait.PLAYERS),
            kind("others.prank", "pranks on other players", "prank others", Trait.PLAYERS),
            kind("others.take", "take other players' things", "take others' items", Trait.PLAYERS),
            kind("others.harm", "hurt or kill other players", "hurt or kill others", Trait.PLAYERS, Trait.NEVER_GRANTED),
            kind("others.observe", "look at other players' places and things", "look into others' places and inventories", Trait.READS),
            kind("world.rules", "game rules and world settings", "change game rules", Trait.NEVER_GRANTED),
            kind("server.admin", "server administration", "op, ban, kick, whitelist", Trait.NEVER_GRANTED),
            kind("code", "code in the server", "run code", Trait.NEVER_GRANTED),
            kind(Effect.MODS, "a mod's command", "run unknown mod commands", Trait.NEVER_GRANTED),
            // Stopping the server; no template gives it (the owner's by default), an owner's copy may lift it.
            kind(Effect.RESTART, "stop or restart the server", null, Trait.NEVER_GRANTED),
            // Making someone a vanilla operator gives rights beyond every role and outlives the ladder; no
            // template gives it, an owner's copy may lift it.
            kind(Effect.OP, "make someone a server operator", null, Trait.NEVER_GRANTED),
            kind(Effect.RESET, "a map reset", null, Trait.NEVER_GRANTED, Trait.TABLE_ONLY));

    private static final Map<String, Kind> BY_ID;

    static {
        Map<String, Kind> m = new LinkedHashMap<>();
        for (Kind k : ALL) m.put(k.id(), k);
        BY_ID = Map.copyOf(m);
    }

    /** The kinds a profile's role may hold, in order ({@code Profiles.KINDS}). */
    public static final List<String> PROFILE = ALL.stream().filter(k -> !k.is(Trait.TABLE_ONLY)).map(Kind::id).toList();
    /** Every kind a table may name. */
    public static final Set<String> IDS = Set.copyOf(BY_ID.keySet());

    /**
     * The kinds a mind's opener may take from it ({@code drop}): what an effect does to the world and to people. Words and looks go by their
     * nodes ({@code speak.all}, {@code observe.world}), since most of them are no command.
     */
    public static final Set<String> DROPPABLE = ALL.stream().filter(k -> !k.is(Trait.READS)).map(Kind::id).collect(Collectors.toUnmodifiableSet());

    private Kinds() {}

    private static Kind kind(String id, String words, String plain, Trait... traits) {
        Set<Trait> t = EnumSet.noneOf(Trait.class);
        t.addAll(List.of(traits));
        return new Kind(id, words, plain, java.util.Collections.unmodifiableSet(t));
    }

    /** The kind named {@code id}; null if none. */
    public static Kind get(String id) {
        return id == null ? null : BY_ID.get(id);
    }

    /** Whether {@code id} is a kind with trait {@code t}. */
    public static boolean is(String id, Trait t) {
        Kind k = get(id);
        return k != null && k.is(t);
    }
}
