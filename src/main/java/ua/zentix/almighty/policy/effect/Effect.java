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
 */
public record Effect(String command, boolean parsed, List<String> path, String matched, String kind, java.util.Set<String> also,
                     EffectTable.Target target, Map<UUID, String> others, boolean unknownTargets, String dim, List<int[]> places,
                     ContentLimits.Amounts amounts, long explosives, int forks, String refusal) {
    public static final String READ = "read";
    /** A command no effect table names: never run above what the player could type themselves (design 2.5). */
    public static final String MODS = "mods";
    /** Deleting or regenerating a world or dimension (map tools a table classifies so): the owner is asked once. */
    public static final String RESET = "world.reset";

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
        StringBuilder b = new StringBuilder("/").append(command.startsWith("/") ? command.substring(1) : command).append(" → ");
        if (!parsed) return b.append("does not parse (the game refuses it)").toString();
        b.append(String.join(" + ", kinds()));
        if (!others.isEmpty()) b.append(" (").append(String.join(", ", others.values())).append(')');
        else if (target != EffectTable.Target.NONE) b.append(" (").append(target.id()).append(')');
        if (unknownTargets) b.append(", targets unknown");
        if (forks > 1) b.append(", runs ").append(forks).append(" times");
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
        if (refusal != null) o.addProperty("refusal", refusal);
        return o;
    }
}
