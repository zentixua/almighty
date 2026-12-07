package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Rights by effect, one pure function (feedback F4, F5; design 3.1): the layers in order, each named in
 * the trace, the first that stops the call deciding it:
 * <ol>
 * <li><b>content limits</b>: what no one below the owner gets ({@link ua.zentix.almighty.policy.ContentLimits});</li>
 * <li><b>allowance</b>: every kind of the call's effects is one the requester's role holds in the profile (the owner
 * holds all; {@code mods} is never refused here: it runs at the player's own level, layer 3);</li>
 * <li><b>command level</b>: the lowest level at which the command parses is within the power the call runs at, the
 * role's {@code max_level} (never below the player's own op level) capped by the agent's ceiling; an unclassified mod
 * command runs only at the player's own op level (design 2.5);</li>
 * <li><b>owner limits</b>: the profile's cumulative limits (F9; passes until then);</li>
 * <li><b>undo cannot restore</b> (principle 5, E3.9, ADR-2): below the owner, an effect undo cannot bring back that lands on
 * another player or the world ({@link Effect#unrestorable()}) asks an owner first, unless the profile lifts that row
 * ({@code owner_decides_unrestorable = false}: minigames); never the owner's own request (the owner asking is the
 * permission);</li>
 * <li><b>run</b>, at that level.</li>
 * </ol>
 * Owners and anyone acting within their rights are never asked anything else.
 */
public final class Decide {
    private Decide() {}

    public enum Outcome {
        RUN, REFUSE, ASK_OWNER;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * What the call runs with: the profile, the requester's role (capped by the ceiling), the kinds it holds there
     * (effect kinds, and the content kinds a row lifts; {@code owner}: all), that role's {@code max_level}, the player's own op level, the agent ceiling's level, the
     * lowest level at which the command parses (0: any), and whether what undo cannot restore asks an owner first.
     */
    public record Allowance(String profile, String role, boolean owner, Set<String> kinds, int maxLevel, int opLevel, int ceilingLevel,
                            int levelNeeded, boolean ownerDecidesUnrestorable) {

        /** The level a classified command runs at: the role's power (or the player's own, if higher), under the ceiling. */
        public int power() {
            return Math.min(Math.max(maxLevel, opLevel), ceilingLevel);
        }

        /** The level an unclassified mod command runs at: what the player could type themself (design 2.5). */
        public int ownPower() {
            return Math.min(opLevel, ceilingLevel);
        }
    }

    /** The decision and how it was reached: one line per layer, the deciding one named. */
    public record Decision(Outcome outcome, String layer, String reason, Set<String> missing, int level, List<String> trace) {
        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("outcome", outcome.id());
            o.addProperty("layer", layer);
            if (reason != null) o.addProperty("reason", reason);
            if (!missing.isEmpty()) {
                JsonArray m = new JsonArray();
                missing.forEach(m::add);
                o.add("missing", m);
            }
            o.addProperty("level", level);
            JsonArray t = new JsonArray();
            trace.forEach(t::add);
            o.add("trace", t);
            return o;
        }
    }

    /** A command as written in a refusal: one slash, at most 80 characters. */
    static String slash(String command) {
        String c = command.strip();
        while (c.startsWith("/")) c = c.substring(1);
        if (c.length() <= 80) return "/" + c;
        int end = Character.isHighSurrogate(c.charAt(78)) ? 78 : 79;
        return "/" + c.substring(0, end) + "…";
    }

    /** At most three commands, then how many more. */
    static String named(List<String> commands) {
        if (commands.size() <= 3) return String.join(", ", commands);
        return String.join(", ", commands.subList(0, 3)) + " and " + (commands.size() - 3) + " more";
    }

    public static final String CONTENT = "content limits";
    public static final String ALLOWANCE = "allowance";
    public static final String LEVEL = "command level";
    public static final String LIMITS = "owner limits";
    public static final String UNRESTORABLE = "undo cannot restore";
    public static final String RUN = "run";

    public static Decision decide(List<Effect> effects, Allowance a) {
        return decide(effects, a, null);
    }

    /**
     * {@code levels}: each effect's command's own lowest level ({@link Effects#levelsNeeded}, aligned with
     * {@code effects}; null: unknown), so a refusal of a call of several commands names the ones refused (06.12 session
     * B4: ten scoreboard reads were refused whole for one mod command in their batch, and the refusal named none).
     */
    public static Decision decide(List<Effect> effects, Allowance a, List<Integer> levels) {
        List<String> trace = new ArrayList<>();
        trace.add("profile " + a.profile() + ", role " + a.role() + (a.owner() ? " (owner: every kind)" : ""));
        for (Effect e : effects) {
            if (a.owner()) break;
            // A content kind the effect names refuses unless the subject holds it (a row lifts it, E2.6); then a hard bound.
            String why = null;
            for (var c : e.content().entrySet()) if (why == null && !a.kinds().contains(c.getKey())) why = c.getValue();
            if (why == null) why = e.refusal();
            if (why != null) {
                trace.add(CONTENT + ": refused: " + why);
                return new Decision(Outcome.REFUSE, CONTENT, why, Set.of(), 0, trace);
            }
        }
        trace.add(CONTENT + ": pass");
        Set<String> missing = new LinkedHashSet<>();
        boolean mods = false;
        for (Effect e : effects) {
            if (!e.parsed()) continue;
            for (String k : e.kinds()) {
                if (k.equals(Effect.MODS)) mods = true;
                else if (!a.owner() && !a.kinds().contains(k)) missing.add(k);
            }
        }
        if (!missing.isEmpty()) {
            String why = a.role() + " may not " + String.join(", ", missing) + " in profile " + a.profile();
            if (effects.size() > 1) {
                List<String> which = new ArrayList<>();
                for (Effect e : effects) {
                    if (!e.parsed()) continue;
                    for (String k : e.kinds()) if (missing.contains(k)) {
                        which.add(slash(e.command()));
                        break;
                    }
                }
                why += ": " + named(which) + "; nothing in this call ran, the other commands would be allowed alone";
            }
            trace.add(ALLOWANCE + ": refused: " + why);
            return new Decision(Outcome.REFUSE, ALLOWANCE, why, Set.copyOf(missing), 0, trace);
        }
        trace.add(ALLOWANCE + ": pass");
        // An unclassified mod command runs at what the player could type themself, the owner included (F5).
        int level = mods ? a.ownPower() : a.power();
        if (a.levelNeeded() > level) {
            String why = "needs permission level " + a.levelNeeded() + ", the call runs at " + level
                    + (mods ? " (an unclassified mod command runs at the player's own level)" : "");
            if (effects.size() > 1 && levels != null && levels.size() == effects.size()) {
                List<String> over = new ArrayList<>(), modLines = new ArrayList<>();
                boolean classifiedOver = false;
                for (int i = 0; i < effects.size(); i++) {
                    Effect e = effects.get(i);
                    boolean mod = e.parsed() && e.kinds().contains(Effect.MODS);
                    if (mod) modLines.add(slash(e.command()));
                    if (levels.get(i) > level) {
                        over.add(slash(e.command()));
                        // Splitting the mod command off helps only a command the call's own power would run.
                        if (!mod && levels.get(i) <= a.power()) classifiedOver = true;
                    }
                }
                if (!over.isEmpty()) why += ": " + named(over);
                // A mod command lowers the whole call to the player's own level: commands that would run alone are refused with it.
                if (mods && classifiedOver && a.power() > level) {
                    why += "; " + named(modLines) + " runs at the player's own level and takes the whole call with it: send it in a call of its own";
                }
            }
            trace.add(LEVEL + ": refused: " + why);
            return new Decision(Outcome.REFUSE, LEVEL, why, Set.of(), level, trace);
        }
        trace.add(LEVEL + ": runs at " + level + (mods ? " (mod command: the player's own level)" : ""));
        trace.add(LIMITS + ": pass");
        Effect unrestorable = null;
        if (!a.owner()) for (Effect e : effects) if (e.unrestorable()) {
            unrestorable = e;
            break;
        }
        if (unrestorable != null && a.ownerDecidesUnrestorable()) {
            String why = Effect.words(unrestorable.kind()) + " that undo cannot bring back: an owner decides first";
            trace.add(UNRESTORABLE + ": asks an owner (" + unrestorable.command() + ")");
            return new Decision(Outcome.ASK_OWNER, UNRESTORABLE, why, Set.of(), level, trace);
        }
        trace.add(UNRESTORABLE + ": " + (a.owner() ? "the owner's own request" : unrestorable != null ? "the profile lifts it" : "none"));
        trace.add(RUN);
        return new Decision(Outcome.RUN, RUN, null, Set.of(), level, trace);
    }
}
