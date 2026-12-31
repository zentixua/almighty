package ua.zentix.almighty.policy.effect;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.ContentLimits;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Role;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Rights by effect, the whole table: every kind × every role × the friends and public templates as
 * shipped, against the design written out here. A change to a template or to {@link Decide} that moves one cell fails
 * with the cell named.
 */
class DecideTest {
    static final List<String> GUEST = List.of("read", "chat.reply");

    /** Cumulative per role (owner: every kind). */
    static final Map<String, List<List<String>>> TABLE = Map.of(
            "creative-friends", List.of(GUEST,
                    List.of("chat.all", "blocks", "self.move", "self.state", "self.creative", "self.items", "spawn", "world.shared",
                            "world.explosive", "others.give", "others.move", "others.prank", "others.take"),
                    List.of("world.rules", "others.harm"),
                    List.of("others.observe", "server.admin")),
            "survival-friends", List.of(GUEST,
                    List.of("chat.all", "blocks", "self.move", "self.state", "self.items", "spawn", "world.shared", "others.give",
                            "others.move", "others.prank"),
                    List.of("self.creative", "world.explosive", "world.rules", "others.take"),
                    List.of("others.observe", "others.harm", "server.admin")),
            "public", List.of(GUEST,
                    List.of("blocks", "self.state"),
                    List.of("chat.all", "self.move", "self.items", "spawn", "world.shared"),
                    List.of("self.creative", "world.explosive", "world.rules", "others.give", "others.move", "others.prank",
                            "others.take", "others.harm", "others.observe", "server.admin")));
    static final Map<String, int[]> MAX_LEVEL = Map.of(
            "creative-friends", new int[]{0, 2, 2, 3, 4},
            "survival-friends", new int[]{0, 2, 2, 3, 4},
            "public", new int[]{0, 0, 2, 3, 4});

    static Profiles.Profile template(String name) throws IOException, Profiles.Invalid {
        try (InputStream in = DecideTest.class.getResourceAsStream("/data/almighty/almighty/profiles/" + name + ".toml")) {
            return Profiles.parse(name, "mod:almighty", new String(in.readAllBytes(), StandardCharsets.UTF_8));
        }
    }

    static Effect effect(String kind) {
        return new Effect("x", true, List.of("x"), kind.equals(Effect.MODS) ? null : "x", kind, Set.of(), EffectTable.Target.NONE, Map.of(), false,
                "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE, 0, 1, null);
    }

    @Test
    void everyKindByEveryRoleInTheTemplates() throws Exception {
        List<String> wrong = new ArrayList<>();
        int cells = 0;
        for (var t : TABLE.entrySet()) {
            Profiles.Profile p = template(t.getKey());
            Set<String> held = new LinkedHashSet<>();
            for (Role role : Role.values()) {
                if (role.ordinal() < t.getValue().size()) held.addAll(t.getValue().get(role.ordinal()));
                for (String kind : EffectTable.KINDS) {
                    cells++;
                    Decide.Decision d = Decide.decide(List.of(effect(kind)), Allowances.of(p, role, 0, Role.OWNER, 0));
                    Decide.Outcome expected;
                    if (kind.equals(Effect.MODS) || role == Role.OWNER || held.contains(kind)) expected = Decide.Outcome.RUN;
                    else expected = Decide.Outcome.REFUSE;
                    if (d.outcome() != expected) wrong.add(t.getKey() + " " + role.id() + " " + kind + ": " + d.outcome() + " (" + d.reason() + ")");
                    if (expected == Decide.Outcome.REFUSE && d.outcome() == Decide.Outcome.REFUSE && !d.missing().contains(kind)) {
                        wrong.add(t.getKey() + " " + role.id() + " " + kind + ": refusal does not name the kind");
                    }
                }
                int level = Allowances.of(p, role, 0, Role.OWNER, 0).power();
                if (level != MAX_LEVEL.get(t.getKey())[role.ordinal()]) wrong.add(t.getKey() + " " + role.id() + " runs at " + level);
            }
        }
        assertTrue(wrong.isEmpty(), wrong.size() + " of " + cells + " cells wrong: " + String.join("\n", wrong));
        assertEquals(3 * 5 * EffectTable.KINDS.size(), cells);
    }

    /** The agent ceiling caps the power; a player's own op level is never lowered by their role. */
    @Test
    void powerIsTheRoleUnderTheCeilingNeverBelowOwnLevel() throws Exception {
        Profiles.Profile p = template("survival-friends");
        assertEquals(2, Allowances.of(p, Role.MEMBER, 0, Role.ADMIN, 0).power());
        assertEquals(3, Allowances.of(p, Role.MEMBER, 3, Role.ADMIN, 0).power(), "an op member keeps level 3");
        assertEquals(3, Allowances.of(p, Role.MEMBER, 4, Role.ADMIN, 0).power(), "the ceiling caps the op level");
        // A member's request needing level 3 (a gamerule they hold the kind for elsewhere) is refused with the number.
        Decide.Decision d = Decide.decide(List.of(effect("self.state")), Allowances.of(p, Role.MEMBER, 0, Role.ADMIN, 3));
        assertEquals(Decide.LEVEL, d.layer());
        // An unclassified mod command never runs above the player's own level, whatever the role.
        Decide.Decision mod = Decide.decide(List.of(effect(Effect.MODS)), Allowances.of(p, Role.ADMIN, 0, Role.OWNER, 2));
        assertEquals(Decide.Outcome.REFUSE, mod.outcome());
        assertEquals(0, mod.level());
    }

    /** A call with several commands is refused as a whole when one of them is beyond the role. */
    @Test
    void oneForbiddenCommandRefusesTheCall() throws Exception {
        Profiles.Profile p = template("survival-friends");
        Decide.Decision d = Decide.decide(List.of(effect("self.items"), effect("others.harm")), Allowances.of(p, Role.MEMBER, 0, Role.OWNER, 0));
        assertEquals(Decide.Outcome.REFUSE, d.outcome());
        assertEquals(Set.of("others.harm"), d.missing());
    }

    static Effect effect(String kind, String command) {
        return new Effect(command, true, List.of(command.split(" ")[0]), kind.equals(Effect.MODS) ? null : "x", kind, Set.of(), EffectTable.Target.NONE, Map.of(), false,
                "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE, 0, 1, null);
    }

    /**
     * A refusal of a call of several commands names the refused ones; a mod command that takes a batch to the
     * player's own level is named with the way out (its own call), so it does not hide the commands that would run.
     */
    @Test
    void aBatchRefusalNamesTheRefusedCommands() throws Exception {
        Profiles.Profile p = template("survival-friends");
        Decide.Decision kinds = Decide.decide(List.of(effect("self.items", "give @s apple"), effect("others.harm", "kill Bob")),
                Allowances.of(p, Role.MEMBER, 0, Role.OWNER, 0));
        assertTrue(kinds.reason().contains("/kill Bob") && !kinds.reason().contains("/give"), kinds.reason());
        List<Effect> batch = List.of(effect("self.state", "scoreboard players get #a war"), effect("self.state", "scoreboard players get #b war"),
                effect(Effect.MODS, "incoming status"));
        Decide.Decision level = Decide.decide(batch, Allowances.of(p, Role.MEMBER, 0, Role.OWNER, 2), List.of(2, 2, 2));
        assertEquals(Decide.LEVEL, level.layer());
        assertTrue(level.reason().contains("/scoreboard players get #a war") && level.reason().contains("/incoming status runs at the player's own level")
                && level.reason().contains("a call of its own"), level.reason());
        // A command beyond the member's own power is not helped by splitting: no such advice.
        Decide.Decision beyond = Decide.decide(List.of(effect("self.state", "gamerule x true"), effect(Effect.MODS, "incoming status")),
                Allowances.of(p, Role.MEMBER, 0, Role.OWNER, 3), List.of(3, 2));
        assertTrue(beyond.reason().contains("/gamerule x true") && !beyond.reason().contains("a call of its own"), beyond.reason());
        // Without the mod command the reads run at the member's level 2.
        assertEquals(Decide.Outcome.RUN, Decide.decide(batch.subList(0, 2), Allowances.of(p, Role.MEMBER, 0, Role.OWNER, 2), List.of(2, 2)).outcome());
        // One command: the reason is as before, naming no command.
        assertFalse(Decide.decide(List.of(effect("self.state", "gamerule x")), Allowances.of(p, Role.MEMBER, 0, Role.ADMIN, 3), List.of(3)).reason().contains("/"));
    }

    /**
     * Principle 5: a block write the requester runs lands on their own things, unless what it sets off spreads on its
     * own (a blast, fire, a fluid, a falling block): then it lands on the world and, not undoable, asks the owner.
     */
    @Test
    void whatSpreadsLandsOnTheWorld() {
        java.util.function.BiFunction<String, Boolean, Effect> write = (undo, spreads) -> new Effect("setblock", true, List.of("setblock"), "setblock",
                "blocks", Set.of(), EffectTable.Target.SELF, Map.of(), false, "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE,
                0, 1, null, 0, 0, undo, List.of(), true, spreads, Map.of());
        assertEquals(false, write.apply("journal", false).unrestorable(), "stone on their own place");
        assertEquals(false, write.apply("none", false).unrestorable(), "their own things, though not undoable");
        assertEquals(true, write.apply("none", true).unrestorable(), "lava poured: its flow is the world's");
    }

    /**
     * Principle 5 after the WorldEdit-style undo: moving another player is not undoable and asks the owner; going to
     * them (tp @s Bob: a visit, Bob only named as the destination) changes nothing of theirs and does not.
     */
    @Test
    void aVisitDoesNotLandOnTheOneVisited() {
        java.util.function.Function<Boolean, Effect> tp = visit -> new Effect("tp", true, List.of("teleport"), "teleport", "others.move", Set.of(),
                EffectTable.Target.OTHERS, Map.of(java.util.UUID.randomUUID(), "Bob"), false, "minecraft:overworld", List.of(),
                ContentLimits.Amounts.NONE, 0, 1, null, 0, 0, "none", List.of(), true, false, Map.of(), visit, Map.of(), Effect.Unusual.NONE, false);
        assertEquals(true, tp.apply(false).unrestorable(), "Bob moved: the owner decides");
        assertEquals(false, tp.apply(true).unrestorable(), "a visit to Bob: within the kind");
    }

    /** What comes back to another player in part asks when it is a move, a mode or a hurt; a mod's command about them is played below the owner. */
    @Test
    void notEveryPartUndoneAsks() {
        java.util.function.BiFunction<String, String, Effect> on = (kind, undo) -> new Effect("x Bob", true, List.of("x"), kind.equals(Effect.MODS) ? null : "x", kind, Set.of(),
                EffectTable.Target.OTHERS, Map.of(java.util.UUID.randomUUID(), "Bob"), false, "minecraft:overworld", List.of(),
                ContentLimits.Amounts.NONE, 0, 1, null, 0, 0, undo, List.of(), true, false, Map.of(), false, Map.of(), Effect.Unusual.NONE, false);
        for (String kind : List.of("others.move", "others.harm", "others.prank")) assertEquals(true, on.apply(kind, "partial").unrestorable(), kind);
        for (String kind : List.of(Effect.MODS, "others.take", "world.rules")) assertEquals(false, on.apply(kind, "partial").unrestorable(), kind);
        assertEquals(true, on.apply("others.give", "none").unrestorable(), "an effect given to Bob");
    }
}
