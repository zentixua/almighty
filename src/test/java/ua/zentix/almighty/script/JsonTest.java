package ua.zentix.almighty.script;

import com.google.gson.JsonElement;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Game 08.12: {@link Json#exact} (a script's call arguments, a bot program) keeps every character, element and key;
 * {@link Json#from} (what the GM reads) stays bounded. A cycle is refused, never turned into text.
 */
class JsonTest {
    @Test
    void callArgumentsAreNeverClipped() {
        String text = "x".repeat(Json.MAX_TEXT * 5);
        List<Object> ops = new ArrayList<>();
        for (int i = 0; i < Json.MAX_ITEMS * 3; i++) ops.add(Map.of("op", "set", "i", i));
        Map<String, Object> palette = new LinkedHashMap<>();
        for (int i = 0; i < Json.MAX_ITEMS + 10; i++) palette.put("k" + i, i);
        JsonElement e = Json.exact(Map.of("text", text, "ops", ops, "palette", palette));
        assertEquals(text, e.getAsJsonObject().get("text").getAsString());
        assertEquals(Json.MAX_ITEMS * 3, e.getAsJsonObject().getAsJsonArray("ops").size());
        assertEquals(Json.MAX_ITEMS * 3 - 1, e.getAsJsonObject().getAsJsonArray("ops").get(Json.MAX_ITEMS * 3 - 1).getAsJsonObject().get("i").getAsInt());
        assertEquals(Json.MAX_ITEMS + 10, e.getAsJsonObject().getAsJsonObject("palette").size());
        int[] array = new int[Json.MAX_ITEMS + 1];
        assertEquals(Json.MAX_ITEMS + 1, Json.exact(array).getAsJsonArray().size());
    }

    @Test
    void whatTheGmReadsStaysBounded() {
        String text = "x".repeat(Json.MAX_TEXT * 5);
        JsonElement e = Json.from(Map.of("text", text, "list", new ArrayList<>(java.util.Collections.nCopies(Json.MAX_ITEMS * 2, 1))));
        assertTrue(e.getAsJsonObject().get("text").getAsString().endsWith("(" + text.length() + " characters)"));
        assertEquals(Json.MAX_ITEMS + 1, e.getAsJsonObject().getAsJsonArray("list").size(), "the items shown and a count of the rest");
    }

    @Test
    void aCycleIsRefusedNotStringified() {
        List<Object> loop = new ArrayList<>();
        loop.add(loop);
        IllegalArgumentException x = assertThrows(IllegalArgumentException.class, () -> Json.exact(loop));
        assertTrue(x.getMessage().contains("deeper than"), x.getMessage());
    }

    /** An endless or huge value is refused once past its size, quickly, never walked to the end (server thread). */
    @Test
    void aValuePastItsSizeIsRefused() {
        Iterable<Integer> endless = () -> new java.util.Iterator<>() {
            int i;
            public boolean hasNext() { return true; }
            public Integer next() { return i++; }
        };
        long start = System.nanoTime();
        IllegalArgumentException e = assertThrows(IllegalArgumentException.class, () -> Json.exact(endless, Json.ON_MAIN_SIZE));
        assertTrue(e.getMessage().contains("larger than"), e.getMessage());
        assertTrue(System.nanoTime() - start < 2_000_000_000L, "refused without walking on");
        assertThrows(IllegalArgumentException.class, () -> Json.exact("x".repeat((int) Json.ON_MAIN_SIZE + 1), Json.ON_MAIN_SIZE));
        assertEquals(Json.MAX_TEXT * 5, Json.exact("x".repeat(Json.MAX_TEXT * 5), Json.ON_MAIN_SIZE).getAsString().length(), "within its size: whole");
    }

    /** An event says which of its properties hold free text (anybody's words); ids, places and numbers are none. */
    @Test
    void anEventMarksItsFreeText() {
        var e = Json.fields(new Said("open the gate"));
        assertEquals("[\"lines\",\"text\"]", e.get("untrusted").toString());
        assertEquals(List.of(ua.zentix.almighty.policy.Gate.Actor.FLOOR), ua.zentix.almighty.stream.Words.of(e));
        assertTrue(!Json.fields(new Said(null)).has("untrusted"), "nothing said");
    }

    /** A condition pays for the properties it names alone: no other getter of the event is called. */
    @Test
    void onlyWhatIsAskedOfAnEventIsRead() {
        Counted e = new Counted(new java.util.concurrent.atomic.AtomicInteger());
        assertEquals("{\"near\":1}", Json.fields(e, "near"::equals).toString());
        assertEquals(0, e.costly().get());
        assertEquals("{\"far\":2,\"near\":1}", Json.fields(e).toString());
        assertEquals(1, e.costly().get());
    }

    public record Counted(java.util.concurrent.atomic.AtomicInteger costly) {
        public int getNear() {
            return 1;
        }

        public int getFar() {
            costly.incrementAndGet();
            return 2;
        }
    }

    public record Said(String text) {
        public String getText() {
            return text;
        }

        public List<String> getLines() {
            return text == null ? List.of() : List.of(text);
        }

        public net.minecraft.core.BlockPos getPos() {
            return new net.minecraft.core.BlockPos(1, 2, 3);
        }

        public Object getSource() {
            return new Object();
        }

        public Thread.State getState() {
            return Thread.State.NEW;
        }
    }
}
