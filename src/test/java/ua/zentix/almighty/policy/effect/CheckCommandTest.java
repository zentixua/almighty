package ua.zentix.almighty.policy.effect;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.ContentLimits;

import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * {@code /almighty check} and the shadow log show the decision by effect layer by layer (feedback F4); the trace names
 * the layer that decided.
 */
class CheckCommandTest {
    static final Set<String> MEMBER = Set.of("read", "chat.reply", "chat.all", "blocks", "self.move", "self.state", "self.items",
            "spawn", "world.shared", "others.give", "others.move", "others.prank");

    static Effect effect(String command, String kind, EffectTable.Target target, String refusal) {
        return new Effect(command, true, List.of(command.split(" ")[0]), kind.equals(Effect.MODS) ? null : command.split(" ")[0], kind,
                java.util.Set.of(), target, target == EffectTable.Target.OTHERS ? Map.of(UUID.randomUUID(), "Bob") : Map.of(), false, "minecraft:overworld",
                List.of(), ContentLimits.Amounts.NONE, 0, 1, refusal);
    }

    static Decide.Allowance member(int levelNeeded) {
        return new Decide.Allowance("survival-friends", "member", false, MEMBER, 2, 0, 3, levelNeeded, true);
    }

    @Test
    void traceNamesDecidingLayer() {
        Decide.Decision run = Decide.decide(List.of(effect("tp @s 0 100 0", "self.move", EffectTable.Target.SELF, null)), member(2));
        assertEquals(Decide.Outcome.RUN, run.outcome());
        assertEquals(Decide.RUN, run.layer());
        assertEquals(2, run.level(), "a member's request runs at the role's level 2");
        assertTrue(run.trace().contains(Decide.ALLOWANCE + ": pass"), run.trace().toString());

        Decide.Decision content = Decide.decide(List.of(effect("setblock ~ ~ ~ spawner", "blocks", EffectTable.Target.NONE, "never_build")), member(2));
        assertEquals(Decide.CONTENT, content.layer());
        assertEquals(Decide.Outcome.REFUSE, content.outcome());

        Decide.Decision harm = Decide.decide(List.of(effect("kill Bob", "others.harm", EffectTable.Target.OTHERS, null)), member(2));
        assertEquals(Decide.ALLOWANCE, harm.layer());
        assertEquals(Set.of("others.harm"), harm.missing());
        assertTrue(harm.trace().get(harm.trace().size() - 1).startsWith(Decide.ALLOWANCE + ": refused"), harm.trace().toString());

        Decide.Decision op = Decide.decide(List.of(effect("whitelist add Bob", "server.admin", EffectTable.Target.OTHERS, null)),
                new Decide.Allowance("survival-friends", "owner", true, Set.of(), 4, 4, 4, 3, true));
        assertEquals(Decide.Outcome.RUN, op.outcome(), "the owner holds every kind");
        assertEquals(4, op.level());
    }

    /**
     * One decision path (E2.6): a content kind the effect names refuses below the owner unless the allowance holds it
     * (a row lifts it), naming the line that found it; the owner holds every kind.
     */
    @Test
    void contentKindsDecidedByTheAllowance() {
        Effect spawner = new Effect("setblock ~ ~ ~ spawner", true, List.of("setblock"), "setblock", "blocks", Set.of(), EffectTable.Target.NONE,
                Map.of(), false, "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE, 0, 1, null, 0, 0, "journal", List.of(), false, false,
                Map.of("blocks.never_build", "block spawner is never built for others"));
        Decide.Decision refused = Decide.decide(List.of(spawner), member(2));
        assertEquals(Decide.CONTENT, refused.layer());
        assertEquals("block spawner is never built for others", refused.reason());
        Set<String> lifted = new java.util.HashSet<>(MEMBER);
        lifted.add("blocks.never_build");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(spawner),
                new Decide.Allowance("survival-friends", "member", false, lifted, 2, 0, 3, 2, true)).outcome(), "a row lifts it");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(spawner),
                new Decide.Allowance("survival-friends", "owner", true, Set.of(), 4, 4, 4, 2, true)).outcome(), "the owner");
    }

    /** An unclassified mod command runs only at the player's own level, never the role's (design 2.5). */
    @Test
    void modCommandNotRaised() {
        Decide.Decision mod = Decide.decide(List.of(effect("incoming nuke at 0 0", Effect.MODS, EffectTable.Target.NONE, null)), member(2));
        assertEquals(Decide.LEVEL, mod.layer());
        assertEquals(0, mod.level(), "the player's own op level");
        Decide.Decision typed = Decide.decide(List.of(effect("incoming status", Effect.MODS, EffectTable.Target.NONE, null)), member(0));
        assertEquals(Decide.Outcome.RUN, typed.outcome(), "a mod command anyone may type runs");
    }

    static Effect undoable(String command, String kind, EffectTable.Target target, String undoable) {
        Effect e = effect(command, kind, target, null);
        return new Effect(e.command(), true, e.path(), e.matched(), kind, e.also(), target, e.others(), false, e.dim(), e.places(),
                e.amounts(), 0, 1, null, 0, 0, undoable);
    }

    /**
     * Principle 5 (E3.9, ADR-2): what undo cannot restore on another player or the world asks an owner first, below the
     * owner only; what undo restores, what lands on other entities (a cow) or on the requester runs; a profile lifts it.
     */
    @Test
    void whatUndoCannotRestoreAsksTheOwner() {
        Effect spawnpoint = undoable("spawnpoint Bob", "others.move", EffectTable.Target.OTHERS, "none");
        Decide.Decision d = Decide.decide(List.of(spawnpoint), member(0));
        assertEquals(Decide.Outcome.ASK_OWNER, d.outcome());
        assertEquals(Decide.UNRESTORABLE, d.layer());
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(spawnpoint),
                new Decide.Allowance("survival-friends", "owner", true, Set.of(), 4, 4, 4, 0, true)).outcome(), "never the owner's own request");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(spawnpoint),
                new Decide.Allowance("minigames", "member", false, MEMBER, 2, 0, 3, 0, false)).outcome(), "a profile lifts it");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(undoable("kill @e[type=cow]", "spawn", EffectTable.Target.ENTITIES, "none")),
                member(0)).outcome(), "a cow killed is not brought back, and the world's mobs are no one's: it runs");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(undoable("time set night", "world.shared", EffectTable.Target.NONE, "journal")),
                member(0)).outcome(), "time is journaled");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(undoable("spawnpoint", "self.move", EffectTable.Target.SELF, "none")),
                member(0)).outcome(), "the requester's own");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(undoable("say hi", "chat.all", EffectTable.Target.NONE, "none")),
                member(0)).outcome(), "chat is not the world");
        // G57: chat to another player or to everyone is no harm to repair, never an owner's question.
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(undoable("msg Bob I'll be late", "chat.all", EffectTable.Target.OTHERS, "none")),
                member(0)).outcome(), "a message to another player");
        assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(undoable("title @a title {\"text\":\"The moon bleeds\"}", "chat.all", EffectTable.Target.OTHERS, "none")),
                member(0)).outcome(), "a nightly omen to everyone");
        assertEquals(Decide.Outcome.ASK_OWNER, Decide.decide(List.of(undoable("fillbiome 0 0 0 9 9 9 desert", "blocks", EffectTable.Target.NONE, "none")),
                member(0)).outcome(), "the world itself");
    }

    /** An effect as the reader leaves a command that sets off what spreads on its own: undoable none, spreads. */
    static Effect spreading(String command, String kind, Set<String> also, long explosives) {
        return new Effect(command, true, List.of(command.split(" ")[0]), command.split(" ")[0], kind, also, EffectTable.Target.NONE,
                Map.of(), false, "minecraft:overworld", List.of(), ContentLimits.Amounts.NONE, explosives, 1, null, 0, 0, "none",
                List.of(), false, true, Map.of());
    }

    /**
     * VISION P5 ("consequences that spread on their own are not undone. An action whose result undo cannot restore needs
     * the owner's yes by default"): a blast, fire, lava and water flow are not undoable, and below the owner each asks
     * the owner (layer {@link Decide#UNRESTORABLE}) for a role that holds its kind; the owner's own request runs, and a
     * profile that lifts {@code undoable.none} runs it. A killed or moved mob of the world's is not covered: it runs
     * unasked by design ({@link Effect#unrestorable()}), see {@link #whatUndoCannotRestoreAsksTheOwner}.
     */
    @Test
    void spreadingEffectsAskTheOwner() {
        Set<String> builder = new java.util.HashSet<>(MEMBER);
        builder.add("world.explosive");
        Decide.Allowance member = new Decide.Allowance("survival-friends", "builder", false, builder, 2, 0, 3, 0, true);
        Decide.Allowance owner = new Decide.Allowance("survival-friends", "owner", true, Set.of(), 4, 4, 4, 0, true);
        Decide.Allowance lifted = new Decide.Allowance("minigames", "builder", false, builder, 2, 0, 3, 0, false);
        for (Effect e : List.of(spreading("summon minecraft:tnt ~ ~ ~", "spawn", Set.of("world.explosive"), 1),
                spreading("setblock ~ ~ ~ minecraft:fire", "blocks", Set.of(), 0),
                spreading("setblock ~ ~ ~ minecraft:lava", "blocks", Set.of(), 0),
                spreading("fill ~ ~ ~ ~2 ~ ~2 minecraft:water", "blocks", Set.of(), 0))) {
            assertTrue(e.unrestorable(), e.command() + " cannot be restored");
            Decide.Decision d = Decide.decide(List.of(e), member);
            assertEquals(Decide.Outcome.ASK_OWNER, d.outcome(), e.command() + ": " + d.trace());
            assertEquals(Decide.UNRESTORABLE, d.layer(), e.command());
            assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(e), owner).outcome(), e.command() + ": the owner asking is the permission");
            assertEquals(Decide.Outcome.RUN, Decide.decide(List.of(e), lifted).outcome(), e.command() + ": a profile lifts the row");
        }
        // A member without the kind is refused by the allowance first (survival-friends: explosions are a builder's).
        Decide.Decision tnt = Decide.decide(List.of(spreading("summon minecraft:tnt ~ ~ ~", "spawn", Set.of("world.explosive"), 1)), member(0));
        assertEquals(Decide.ALLOWANCE, tnt.layer());
        assertEquals(Set.of("world.explosive"), tnt.missing());
    }

    @Test
    void levelAboveTheRoleIsRefusedWithTheNumber() {
        Decide.Decision d = Decide.decide(List.of(effect("gamerule keepInventory true", "self.state", EffectTable.Target.NONE, null)), member(3));
        assertEquals(Decide.LEVEL, d.layer());
        assertTrue(d.reason().contains("3"), d.reason());
    }
}
