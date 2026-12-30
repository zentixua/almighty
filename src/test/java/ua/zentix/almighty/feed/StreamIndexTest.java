package ua.zentix.almighty.feed;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.stream.Streams;

import java.nio.file.Path;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;

/** What is known of players from the streams without searching them: who joined ({@link Joined}), what waits for whom ({@link Kept}). */
class StreamIndexTest {
    private final UUID ann = UUID.randomUUID(), other = UUID.randomUUID();

    private static Streams open(Path dir) {
        return new Streams(dir, () -> new Streams.Retention(100, Long.MAX_VALUE), () -> 1_000);
    }

    private static JsonObject of(UUID id, String player, String type) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        o.addProperty("player", player);
        o.addProperty("uuid", id.toString());
        return o;
    }

    private static JsonObject line(UUID id, String text, boolean kept) {
        JsonObject o = of(id, "Ann", "line");
        o.addProperty("text", text);
        if (kept) o.addProperty("kept", true);
        return o;
    }

    private static List<String> texts(List<JsonObject> lines) {
        return lines.stream().map(e -> e.get("text").getAsString()).toList();
    }

    @Test
    void whoJoinedIsKnownByNameAndIdAlsoAfterARestart(@TempDir Path dir) {
        Streams s = open(dir);
        Joined live = new Joined(s);
        s.append("game/join", Streams.Source.player("Ann"), of(ann, "Ann", "join"));
        s.append("game/join", Streams.Source.player("ann"), of(other, "ann", "join"));
        s.append("game/leave", Streams.Source.player("Bob"), of(UUID.randomUUID(), "Bob", "leave"));
        s.stop();
        Streams again = open(dir);
        for (Joined j : List.of(live, new Joined(again))) {
            assertEquals("Ann", Mc.name(j.byId(ann)));
            assertEquals(other, Mc.id(j.byName("ANN")), "the last to join under the name");
            assertEquals(Set.of(ann), j.under("Ann"), "letter for letter");
            assertEquals(Set.of(), j.under("ANN"));
            assertNull(j.byName("Bob"), "a join, no other event");
        }
        again.stop();
    }

    @Test
    void whatWaitsIsShownOnceToWhomItWaitsFor(@TempDir Path dir) {
        Streams s = open(dir);
        Kept k = new Kept(s);
        s.append("to/Ann", Streams.Source.SERVER, line(ann, "seen", false));
        s.append("to/Ann", Streams.Source.SERVER, line(ann, "one", true));
        s.append("to/Ann", Streams.Source.SERVER, line(other, "another Ann's", true));
        s.append("to/" + ann, Streams.Source.SERVER, line(ann, "two", true));
        s.stop();
        Streams again = open(dir);
        Kept restarted = new Kept(again);
        assertEquals(List.of("one", "two"), texts(k.take(ann)));
        assertEquals(List.of(), k.take(ann), "once");
        assertEquals(List.of("one", "two"), texts(restarted.take(ann)), "a restart forgets nothing");
        again.append("to/Ann", Streams.Source.SERVER, of(ann, "Ann", "shown_at_join"));
        again.append("to/Ann", Streams.Source.SERVER, line(ann, "three", true));
        again.stop();
        Streams third = open(dir);
        Kept last = new Kept(third);
        assertEquals(List.of("three"), texts(last.take(ann)), "since the join that showed the others");
        assertEquals(List.of("another Ann's"), texts(last.take(other)));
        third.stop();
    }
}
