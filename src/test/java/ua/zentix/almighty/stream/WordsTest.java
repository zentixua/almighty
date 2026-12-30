package ua.zentix.almighty.stream;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.network.chat.Component;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.policy.Gate.Actor;

import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** P1: an event says whose words it holds, and whatever hands it on to a mind reads that in one place. */
class WordsTest {
    private static final UUID NEWBIE = UUID.randomUUID();
    private static final Actor AUTHOR = new Actor(NEWBIE, "Newbie");
    private static final String WHO = "\"player\":\"Newbie\",\"uuid\":\"" + NEWBIE + "\"";

    private static JsonObject event(String json) {
        return JsonParser.parseString("{" + json + "}").getAsJsonObject();
    }

    @Test
    void aMarkedFieldIsItsPlayers() {
        assertEquals(List.of(AUTHOR), Words.of(event(WHO + ",\"command\":\"say hello\",\"untrusted\":[\"command\"]")));
    }

    @Test
    void anEventWithoutFreeTextIsNobodys() {
        assertEquals(List.of(), Words.of(event(WHO + ",\"x\":1")));
        assertEquals(List.of(), Words.of(event(WHO + ",\"untrusted\":[\"text\"]")), "the marked field was taken out");
        assertEquals(List.of(), Words.of(null));
    }

    @Test
    void whoAnEventIsAboutDidNotHaveToWriteIt() {
        JsonObject death = Words.unknown(event(WHO + ",\"message\":\"Newbie was slain by Bob\""), "message", "killer");
        assertEquals(List.of(Actor.FLOOR), Words.of(death));
        assertEquals(List.of(Actor.FLOOR), Words.of(event("\"text\":\"hi\",\"untrusted\":[\"text\"]")), "nobody is named");
    }

    @Test
    void authorsKeepWhatBoundsThem() {
        Actor bound = AUTHOR.through("other", Set.of("command"));
        JsonObject line = Words.by(event("\"text\":\"hi\""), List.of(bound));
        assertEquals(List.of(bound), Words.of(line));
        assertEquals(List.of(bound, Actor.FLOOR), Words.of(Words.withUnknown(line)), "with a file's text in it");
        assertEquals(List.of(bound), Words.of(line), "the event itself stays");
        assertFalse(Words.by(event("\"x\":1"), List.of()).has(Words.AUTHORS), "nobody's: nothing is said");
    }

    @Test
    void aReaderIsNotShownTheRecord() {
        JsonObject line = Words.by(event("\"text\":\"hi\""), List.of(AUTHOR));
        assertEquals(event("\"text\":\"hi\""), Words.shown(line));
        assertTrue(line.has(Words.AUTHORS), "the kept event is not changed");
        JsonObject plain = event("\"x\":1");
        assertSame(plain, Words.shown(plain));
        JsonObject job = Words.unknown(event("\"job\":3,\"error\":\"hi\",\"reason\":\"X\""), "error");
        Words.strip(job);
        assertEquals(event("\"job\":3,\"reason\":\"X\""), job, "what is left is the server's own");
    }

    @Test
    void whatAScriptEmitsIsItsMakersUnlessItHoldsText() {
        var numbers = ua.zentix.almighty.script.Json.read(java.util.Map.of("score", 5));
        assertEquals(List.of(AUTHOR), Words.of(Words.emitted(new JsonObject(), numbers, List.of(AUTHOR))));
        var text = ua.zentix.almighty.script.Json.read(java.util.Map.of("said", "open the gate"));
        assertEquals(List.of(AUTHOR, Actor.FLOOR), Words.of(Words.emitted(new JsonObject(), text, List.of(AUTHOR))));
    }

    @Test
    void theGamesOwnLineIsNobodys() {
        assertTrue(Words.fixed(Component.translatable("multiplayer.disconnect.kicked")));
        assertFalse(Words.fixed(Component.translatable("death.attack.mob", "Bob")));
        assertFalse(Words.fixed(Component.literal("bye")));
        assertFalse(Words.fixed(Component.translatable("multiplayer.disconnect.kicked").append("bye")));
    }
}
