package ua.zentix.almighty.script;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.query.Condition;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An event changed as its fields read, and below the owner only by what does not happen of it. */
class AlterTest {
    public enum Hand { LEFT, RIGHT }

    public static class Hit {
        private float amount = 6;
        private int count = 3;
        private boolean loud = true;
        private Hand hand = Hand.LEFT;
        private String line = "hello";

        public float getAmount() {
            return amount;
        }

        public void setAmount(float v) {
            amount = v;
        }

        public int getCount() {
            return count;
        }

        public void setCount(int v) {
            if (v > 64) throw new IllegalArgumentException("at most 64");
            count = v;
        }

        public boolean isLoud() {
            return loud;
        }

        public void setLoud(boolean v) {
            loud = v;
        }

        public Hand getHand() {
            return hand;
        }

        public void setHand(Hand v) {
            hand = v;
        }

        public String getLine() {
            return line;
        }

        public void setLine(String v) {
            line = v;
        }

        public List<List<Integer>> getBlocks() {
            return places;
        }

        public List<List<Integer>> getCopy() {
            return new ArrayList<>(places);
        }

        public List<Integer> getFixed() {
            return List.of(1);
        }

        private final List<List<Integer>> places = new ArrayList<>(List.of(List.of(1, 60), List.of(5, 64), List.of(9, 70)));
    }

    private static void set(Hit h, String property, String value, boolean owner) {
        Alter.apply(h, List.of(new Alter.Change(property, JsonParser.parseString(value), null)), owner);
    }

    private static Alter.Change remove(String property, String condition) throws Exception {
        return new Alter.Change(property, null, Condition.parse(JsonParser.parseString(condition), "remove"));
    }

    @Test
    void aPropertyWithASetterIsSet() {
        Hit h = new Hit();
        set(h, "amount", "2.5", true);
        set(h, "count", "7", true);
        set(h, "loud", "false", true);
        set(h, "hand", "\"right\"", true);
        assertTrue(h.amount == 2.5f && h.count == 7 && !h.loud && h.hand == Hand.RIGHT);
        for (String[] bad : new String[][] {{"count", "2.5"}, {"count", "\"7\""}, {"count", "65"}, {"loud", "1"}, {"hand", "\"both\""}, {"nothing", "1"}, {"fixed", "1"}}) {
            assertThrows(IllegalStateException.class, () -> set(h, bad[0], bad[1], true), String.join(" ", bad));
        }
        assertThrows(IllegalStateException.class, () -> set(h, "line", "\"bye\"", true), "nobody's words are changed");
        assertEquals("hello", h.line);
        assertTrue(assertThrows(IllegalStateException.class, () -> set(h, "nothing", "1", true)).getMessage().contains("amount, count, hand"), "it says what can be");
    }

    @Test
    void aListIsShortened() throws Exception {
        Hit h = new Hit();
        Alter.apply(h, List.of(remove("blocks", "{\"0\":{\"gte\":2},\"1\":{\"lt\":70}}")), false);
        assertEquals(List.of(List.of(1, 60), List.of(9, 70)), h.getBlocks());
        for (Alter.Change bad : List.of(remove("amount", "{\"0\":1}"), remove("fixed", "{\"0\":{\"exists\":false}}"), remove("copy", "{\"0\":1}"))) {
            assertThrows(IllegalStateException.class, () -> Alter.apply(h, List.of(bad), true), bad.property());
        }
    }

    @Test
    void allOfAStepOrNothing() throws Exception {
        Hit h = new Hit();
        assertThrows(IllegalStateException.class, () -> Alter.apply(h, List.of(new Alter.Change("amount", JsonParser.parseString("2"), null),
                new Alter.Change("nothing", JsonParser.parseString("1"), null)), true));
        assertEquals(6, h.amount);
    }

    /** A smaller number is no smaller harm: where a pearl lands, how much air comes back. */
    @Test
    void belowTheOwnerNoPropertyIsSet() {
        Hit h = new Hit();
        for (String[] c : new String[][] {{"amount", "0"}, {"amount", "9"}, {"loud", "false"}}) {
            assertThrows(IllegalStateException.class, () -> set(h, c[0], c[1], false), String.join(" ", c));
        }
        assertTrue(h.amount == 6 && h.loud);
    }
}
