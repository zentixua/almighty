package ua.zentix.almighty.policy;

import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.Kinds;

import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

/**
 * What a call takes of all an owner may put an amount on ({@link Charges}): {@code amounts}, the items, blocks and
 * entities; {@code explosions} and {@code size}, a mod strike's yield; and {@code times}, how often it does each effect kind.
 */
public record Taken(ContentLimits.Amounts amounts, long explosions, double size, Map<String, Long> times) {
    public static final Taken NONE = new Taken(ContentLimits.Amounts.NONE, 0, 0, Map.of());

    /**
     * The effect kinds an amount may be put on: all but {@code blocks}, whose amount is the blocks themselves, and those that
     * only look or answer, speaking to everyone aside.
     */
    public static final Set<String> COUNTED = Kinds.IDS.stream().filter(k -> !k.equals("blocks") && (!Kinds.is(k, Kinds.Trait.READS) || k.equals("chat.all")))
            .collect(Collectors.toUnmodifiableSet());

    /** What {@code effects} take together. */
    public static Taken of(Collection<Effect> effects) {
        ContentLimits.Amounts amounts = ContentLimits.Amounts.NONE;
        long explosions = 0;
        double size = 0;
        Map<String, Long> times = new HashMap<>();
        for (Effect e : effects) {
            amounts = amounts.plus(e.amounts());
            explosions += e.explosions();
            size += e.size();
            // Each run of it, or each player it acts on where they are more ("tp @a" is as many moves as "execute as @a run tp @s");
            // words are said once, however many hear them.
            long runs = Math.max(1, e.forks()), each = Math.max(runs, e.others().size());
            for (String k : e.kinds()) if (k != null && COUNTED.contains(k)) times.merge(k, k.equals("world.explosive") ? e.explosions() : k.equals("chat.all") ? runs : each, Long::sum);
        }
        return new Taken(amounts, explosions, size, times);
    }

    /** {@code kind} done once, with what it takes besides. */
    public static Taken once(String kind, ContentLimits.Amounts amounts, long explosions) {
        return new Taken(amounts, explosions, 0, kind != null && COUNTED.contains(kind) ? Map.of(kind, 1L) : Map.of());
    }

    /** Both together. */
    public Taken plus(Taken more) {
        Map<String, Long> all = new HashMap<>(times);
        more.times.forEach((k, n) -> all.merge(k, n, Long::sum));
        return new Taken(amounts.plus(more.amounts), explosions + more.explosions, size + more.size, all);
    }

    public Taken with(ContentLimits.Amounts a) {
        return new Taken(a, explosions, size, times);
    }

    /** Counter to amount, by the names of the table's rows. */
    Map<String, Long> counters() {
        Map<String, Long> out = new HashMap<>(times);
        out.putAll(Map.of("give.items", amounts.items(), "build.blocks", amounts.blocks(), "blocks", amounts.blocks(),
                "summons", amounts.summons(), "explosives", explosions, "explosive_size", (long) Math.ceil(size)));
        return out;
    }

    /** Why {@code key} names nothing an amount can be put on, or null: for the two files an owner writes one in. */
    static String notCounted(String key) {
        if (COUNTED.contains(key)) return null;
        String family = key + ".";
        List<String> meant = COUNTED.stream().filter(k -> k.startsWith(family)).sorted().toList();
        // TOML reads others.move = 5 as a table others with move in it.
        if (!meant.isEmpty()) return "an effect kind is written in quotes: \"" + meant.getFirst() + "\" = <number>";
        return key.equals("blocks") ? "blocks: the amount of blocks is build_blocks" : "unknown key " + key + " (or an effect kind in quotes: "
                + COUNTED.stream().sorted().collect(Collectors.joining(", ")) + ")";
    }
}
