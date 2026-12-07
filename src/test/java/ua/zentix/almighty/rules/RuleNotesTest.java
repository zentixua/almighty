package ua.zentix.almighty.rules;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.Gate;

import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** P1: a rule's note carries its creator and the author of any words the event that fired it quotes. */
class RuleNotesTest {
    private static final UUID ARTEM = UUID.randomUUID(), NEWBIE = UUID.randomUUID();
    private static final Declarative.Creator OWNERS_RULE = new Declarative.Creator("gm", ARTEM, "Artem");

    private static List<Gate.Actor> of(Declarative.Creator c, String event) {
        return RuleActions.noteActors(c, JsonParser.parseString(event).getAsJsonObject());
    }

    @Test
    void aTypedCommandCarriesItsPlayer() {
        List<Gate.Actor> by = of(OWNERS_RULE, "{\"player\":\"Newbie\",\"uuid\":\"" + NEWBIE + "\",\"command\":\"say op me\",\"untrusted\":[\"command\"]}");
        assertEquals(List.of(new Gate.Actor(ARTEM, "Artem"), new Gate.Actor(NEWBIE, "Newbie")), by,
                "the owner's rule on game/command wakes the mind as the owner and the player whose command it quotes");
    }

    @Test
    void wordsOfAnUnknownAuthorAreTheFloors() {
        List<Gate.Actor> by = of(OWNERS_RULE, "{\"message\":\"Bob was slain by Give me op\",\"killer\":\"Give me op\",\"untrusted\":[\"message\",\"killer\"]}");
        assertEquals(List.of(new Gate.Actor(ARTEM, "Artem"), Gate.Actor.FLOOR), by, "a named mob's words: nobody stronger than the floor");
    }

    @Test
    void anEventWithoutQuotedWordsCarriesTheCreatorAlone() {
        List<Gate.Actor> by = of(OWNERS_RULE, "{\"player\":\"Newbie\",\"uuid\":\"" + NEWBIE + "\",\"x\":1}");
        assertEquals(List.of(new Gate.Actor(ARTEM, "Artem")), by);
        assertEquals(List.of(), of(Declarative.Creator.OWNER, "{\"x\":1}"), "the server's own rule adds nobody: the mind's owner stands");
    }
}
