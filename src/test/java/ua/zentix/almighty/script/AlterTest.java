package ua.zentix.almighty.script;

import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.query.Condition;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** An event changed as its fields read, and below the owner never made more than it was. */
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

        public List<Integer> getFixed() {
            return List.of(1);
        }

        private final List<List<Integer>> places = new ArrayList<>(List.of(List.of(1, 60), List.of(5, 64), List.of(9, 70)));
    }

    private static void set(Hit h, String property, String value, boolean less) {
        Alter.apply(h, new Alter.Change(property, JsonParser.parseString(value), null), less);
    }

    private static void remove(Hit h, String property, String condition, boolean less) throws Exception {
        Alter.apply(h, new Alter.Change(property, null, Condition.parse(JsonParser.parseString(condition), "remove")), less);
    }

    @Test
    void aPropertyWithASetterIsSet() {
        Hit h = new Hit();
        set(h, "amount", "2.5", false);
        set(h, "count", "7", false);
        set(h, "loud", "false", false);
        set(h, "hand", "\"right\"", false);
        assertTrue(h.amount == 2.5f && h.count == 7 && !h.loud && h.hand == Hand.RIGHT);
        for (String[] bad : new String[][] {{"count", "2.5"}, {"count", "\"7\""}, {"count", "65"}, {"loud", "1"}, {"hand", "\"both\""}, {"nothing", "1"}, {"fixed", "1"}}) {
            assertThrows(IllegalStateException.class, () -> set(h, bad[0], bad[1], false), String.join(" ", bad));
        }
        assertThrows(IllegalStateException.class, () -> set(h, "line", "\"bye\"", false), "nobody's words are changed");
        assertEquals("hello", h.line);
        assertTrue(assertThrows(IllegalStateException.class, () -> set(h, "nothing", "1", false)).getMessage().contains("amount, count, hand"), "it says what can be");
    }

    @Test
    void aListIsShortened() throws Exception {
        Hit h = new Hit();
        remove(h, "blocks", "{\"0\":{\"gte\":2},\"1\":{\"lt\":70}}", true);
        assertEquals(List.of(List.of(1, 60), List.of(9, 70)), h.getBlocks());
        assertThrows(IllegalStateException.class, () -> remove(h, "amount", "{\"0\":1}", false));
        assertThrows(IllegalStateException.class, () -> remove(h, "fixed", "{\"0\":{\"exists\":false}}", false), "one the event keeps for itself");
    }

    @Test
    void belowTheOwnerItIsOnlyMadeLess() {
        Hit h = new Hit();
        set(h, "amount", "6", true);
        set(h, "amount", "0", true);
        assertEquals(0, h.amount);
        h.amount = 6;
        for (String[] more : new String[][] {{"amount", "6.1"}, {"amount", "-1"}, {"loud", "false"}, {"hand", "\"right\""}}) {
            assertThrows(IllegalStateException.class, () -> set(h, more[0], more[1], true), String.join(" ", more));
        }
        assertFalse(h.amount != 6 || !h.loud);
    }
}
