package ua.zentix.almighty.policy.effect;

import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.Profiles;
import ua.zentix.almighty.policy.Roles;

import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;

/**
 * The kinds' one source ({@link Kinds}): the profiles' vocabulary, the tables' kinds, the refusal words, the setup words
 * and the traits the journal and grants read all come from it, and say what they said before it was one list.
 */
class KindsTest {
    private static Set<String> with(Kinds.Trait t) {
        return Kinds.ALL.stream().filter(k -> k.is(t)).map(Kinds.Kind::id).collect(Collectors.toSet());
    }

    @Test
    void vocabularyInOrder() {
        assertEquals(List.of("read", "chat.reply", "chat.all", "blocks", "self.move", "self.state", "self.creative", "self.items", "spawn",
                "world.shared", "world.explosive", "others.give", "others.move", "others.prank", "others.take", "others.harm", "others.observe",
                "world.rules", "server.admin", "code", "mods", "server.restart", "server.op"), Profiles.KINDS);
        assertEquals(Set.copyOf(Kinds.ALL.stream().map(Kinds.Kind::id).toList()), EffectTable.KINDS);
        assertEquals(Profiles.KINDS.size() + 1, EffectTable.KINDS.size(), "the tables add the map reset");
    }

    @Test
    void traits() {
        assertEquals(Set.of("read", "chat.reply", "chat.all", "others.observe"), with(Kinds.Trait.READS));
        assertEquals(Set.of("self.move", "self.state", "self.creative", "self.items", "others.give", "others.move", "others.prank", "others.take",
                "others.harm"), with(Kinds.Trait.PLAYERS));
        assertEquals(Set.of("others.harm", "world.rules", "server.admin", "code", "mods", "world.reset", "server.restart", "server.op"),
                Roles.NEVER_GRANTED);
    }

    /** Every kind has refusal words; rows that are no kind keep theirs; an unknown name is itself. */
    @Test
    void words() {
        for (Kinds.Kind k : Kinds.ALL) assertNotNull(k.words(), k.id());
        assertEquals("hurt or kill other players", Effect.words("others.harm"));
        assertEquals("a map reset", Effect.words(Effect.RESET));
        assertEquals("bots that look like players", Effect.words("bots.disguise"));
        assertEquals("nonsense", Effect.words("nonsense"));
    }
}
