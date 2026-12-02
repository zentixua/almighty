package ua.zentix.almighty.policy.effect;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/**
 * Rights by effect, one pure function (feedback F4 shadow, F5 switch; design 3.1): the layers in order, each named in
 * the trace, the first that stops the call deciding it:
 * <ol>
 * <li><b>content limits</b>: what no one below the owner gets ({@link ua.zentix.almighty.policy.ContentLimits});</li>
 * <li><b>allowance</b>: every kind of the call's effects is one the requester's role holds in the profile (the owner
 * holds all; {@code mods} is never refused here: it runs at the player's own level, layer 3);</li>
 * <li><b>command level</b>: the lowest level at which the command parses is within the power the call runs at, the
 * role's {@code max_level} (never below the player's own op level) capped by the agent's ceiling; an unclassified mod
 * command runs only at the player's own op level (design 2.5);</li>
 * <li><b>owner limits</b>: the profile's cumulative limits (F9; passes until then);</li>
 * <li><b>map reset</b>: a {@code world.reset} effect asks an owner once (the owner too, for their own request: a
 * garbled voice line must not wipe a map), unless the profile turned the question off;</li>
 * <li><b>run</b>, at that level.</li>
 * </ol>
 * Owners and anyone acting within their rights are never asked anything else.
 */
public final class Decide {
    private Decide() {}

    public enum Outcome {
        RUN, REFUSE, ASK_RESET;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /**
     * What the call runs with: the profile, the requester's role (capped by the ceiling), the kinds it holds there
     * ({@code owner}: all), that role's {@code max_level}, the player's own op level, the agent ceiling's level, the
     * lowest level at which the command parses (0: any), and whether a reset asks.
     */
    public record Allowance(String profile, String role, boolean owner, Set<String> kinds, int maxLevel, int opLevel, int ceilingLevel,
                            int levelNeeded, boolean resetQuestion, boolean modsAtRoleLevel) {
        /** A mod command at the player's own level (every template but one that says otherwise, {@code Profiles.Compat}). */
        public Allowance(String profile, String role, boolean owner, Set<String> kinds, int maxLevel, int opLevel, int ceilingLevel,
                         int levelNeeded, boolean resetQuestion) {
            this(profile, role, owner, kinds, maxLevel, opLevel, ceilingLevel, levelNeeded, resetQuestion, false);
        }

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

    public static final String CONTENT = "content limits";
    public static final String ALLOWANCE = "allowance";
    public static final String LEVEL = "command level";
    public static final String LIMITS = "owner limits";
    public static final String RESET = "map reset";
    public static final String RUN = "run";

    public static Decision decide(List<Effect> effects, Allowance a) {
        List<String> trace = new ArrayList<>();
        trace.add("profile " + a.profile() + ", role " + a.role() + (a.owner() ? " (owner: every kind)" : ""));
        for (Effect e : effects) {
            if (e.refusal() != null && !a.owner()) {
                trace.add(CONTENT + ": refused: " + e.refusal());
                return new Decision(Outcome.REFUSE, CONTENT, e.refusal(), Set.of(), 0, trace);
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
            trace.add(ALLOWANCE + ": refused: " + why);
            return new Decision(Outcome.REFUSE, ALLOWANCE, why, Set.copyOf(missing), 0, trace);
        }
        trace.add(ALLOWANCE + ": pass");
        // Where the template runs mod commands at the role's level (legacy: policy.toml v1 ran every command at the role's
        // level, Profiles.Compat) a role holding "mods" runs them at its role's power; elsewhere, the owner included, at
        // what the player could type themself (F5).
        boolean roleMods = a.kinds().contains(Effect.MODS) && a.modsAtRoleLevel();
        int level = mods && !roleMods ? a.ownPower() : a.power();
        if (a.levelNeeded() > level) {
            String why = "needs permission level " + a.levelNeeded() + ", the call runs at " + level
                    + (mods ? " (an unclassified mod command runs at the player's own level)" : "");
            trace.add(LEVEL + ": refused: " + why);
            return new Decision(Outcome.REFUSE, LEVEL, why, Set.of(), level, trace);
        }
        trace.add(LEVEL + ": runs at " + level + (mods ? " (mod command: the player's own level)" : ""));
        trace.add(LIMITS + ": pass");
        boolean reset = false;
        for (Effect e : effects) if (e.kinds().contains(Effect.RESET)) reset = true;
        if (reset && a.resetQuestion()) {
            trace.add(RESET + ": asks an owner once");
            return new Decision(Outcome.ASK_RESET, RESET, "a map reset: an owner is asked once", Set.of(), level, trace);
        }
        trace.add(RESET + ": " + (reset ? "the profile asks no question" : "none"));
        trace.add(RUN);
        return new Decision(Outcome.RUN, RUN, null, Set.of(), level, trace);
    }
}
