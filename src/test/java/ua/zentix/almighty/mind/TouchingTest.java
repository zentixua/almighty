package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * gm-sessions WP4 (the base instruction's envelope: "in: scope …, claim …"): each line handed to a mind carries what
 * touches its person, the receiving mind's own scope left out, bounded in entries and characters.
 */
class TouchingTest {
    @Test
    void scopesAndClaims() {
        JsonArray t = Touching.of(List.of(new Touching.Claim("raid-join", "raid-host", 50)),
                List.of(new Touching.ScopeAt("mind:raid-host/raid", true), new Touching.ScopeAt("mind:companion-alex", false),
                        new Touching.ScopeAt("mind:raid-host/raid", true)), "companion-alex");
        assertEquals(2, t.size(), "the reader's own root and a repeat are left out: " + t);
        assertEquals("{\"kind\":\"scope\",\"path\":\"mind:raid-host/raid\",\"mind\":\"raid-host\",\"state\":\"paused\"}", t.get(0).toString());
        assertEquals("{\"kind\":\"claim\",\"rule\":\"raid-join\",\"mind\":\"raid-host\",\"priority\":50}", t.get(1).toString());
        assertTrue(Touching.of(List.of(), List.of(), "x").isEmpty(), "nothing touches: empty (omitted)");
    }

    /** A person sees games, not fragments: what lies below a listed scope goes with it, a bare mind gives way to its game. */
    @Test
    void aGameIsNamedOnce() {
        JsonArray t = Touching.of(List.of(), List.of(new Touching.ScopeAt("mind:war", false), new Touching.ScopeAt("mind:war/game", false),
                new Touching.ScopeAt("mind:war/game/round1", false), new Touching.ScopeAt("mind:war/game/round2", true),
                new Touching.ScopeAt("mind:war/game", false), new Touching.ScopeAt("mind:helper", false), new Touching.ScopeAt("mind:me", false),
                new Touching.ScopeAt("mind:me/house", false)), "me");
        List<String> paths = new ArrayList<>();
        t.forEach(e -> paths.add(e.getAsJsonObject().get("path").getAsString() + " " + e.getAsJsonObject().get("state").getAsString()));
        assertEquals(List.of("mind:war/game live", "mind:war/game/round2 paused", "mind:helper live", "mind:me/house live"), paths);
    }

    @Test
    void bounded() {
        List<Touching.ScopeAt> many = new ArrayList<>();
        for (int i = 0; i < 20; i++) many.add(new Touching.ScopeAt("mind:m" + i + "/" + "x".repeat(200), false));
        JsonArray t = Touching.of(List.of(new Touching.Claim("c", null, 1)), many, "y");
        assertEquals(Touching.MAX + 1, t.size());
        assertEquals(15, t.get(Touching.MAX).getAsJsonObject().get("more").getAsInt(), "14 scopes and the claim past the cap are counted");
        assertTrue(t.get(0).getAsJsonObject().get("path").getAsString().length() <= Touching.MAX_CHARS);
    }
}
