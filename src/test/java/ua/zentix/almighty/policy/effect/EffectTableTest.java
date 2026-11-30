package ua.zentix.almighty.policy.effect;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** The effect tables as data (feedback F4): longest prefix, target-dependent kinds, later files override, named mistakes. */
class EffectTableTest {
    @Test
    void longestPrefixAndDatapackOverride() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("minecraft:almighty/effects/vanilla.json", """
                {"commands": {"data": "world.rules", "data.get": "read", "teleport": {"self": "self.move", "others": "others.move"}}}""");
        // A later file (a datapack's, or a mod's) replaces one path and adds another.
        files.put("zz:almighty/effects/house.json", """
                {"commands": {"data.get": "world.rules", "incoming.nuke": "world.explosive"}}""");
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(files, errors);
        assertTrue(errors.isEmpty(), errors.toString());
        assertEquals("data.get", t.lookup(List.of("data", "get", "entity")).prefix());
        assertEquals("world.rules", t.lookup(List.of("data", "get", "entity")).entry().kind(EffectTable.Target.SELF), "the later file wins");
        assertEquals("data", t.lookup(List.of("data", "merge", "entity")).prefix(), "the shorter prefix when the longer is absent");
        assertEquals("world.explosive", t.lookup(List.of("incoming", "nuke", "at")).entry().kind(EffectTable.Target.NONE));
        assertNull(t.lookup(List.of("create", "schematic")), "an unclassified command");
        EffectTable.Entry tp = t.lookup(List.of("teleport")).entry();
        assertEquals("self.move", tp.kind(EffectTable.Target.SELF));
        assertEquals("others.move", tp.kind(EffectTable.Target.OTHERS));
        // A target the entry does not name takes the nearest stronger one: entities → self → others.
        assertEquals("self.move", tp.kind(EffectTable.Target.ENTITIES));
        assertEquals("self.move", tp.kind(EffectTable.Target.NONE));
    }

    /** F9: a mod's strike names its size argument, summed against the profile's explosive_size. */
    @Test
    void sizeArgumentNamed() {
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(Map.of("incoming:almighty/effects/strikes.json", """
                {"commands": {"incoming.nuke": {"kind": "world.explosive", "size": "yield"}, "incoming.bad": {"kind": "world.explosive", "power": "x"}}}
                """), errors);
        EffectTable.Match m = t.lookup(List.of("incoming", "nuke"));
        assertEquals("world.explosive", m.entry().kind(EffectTable.Target.NONE));
        assertEquals("yield", m.entry().size());
        assertTrue(errors.size() == 1 && errors.get(0).contains("unknown key power"), errors.toString());
    }

    @Test
    void mistakesAreNamedAndSkipped() {
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(Map.of("x:almighty/effects/bad.json", """
                {"commands": {"tp": "teleport_others", "give": {"friends": "others.give"}, "say": "chat.all"}}"""), errors);
        assertEquals(2, errors.size(), errors.toString());
        assertTrue(errors.get(0).contains("unknown") && errors.get(1).contains("unknown"), errors.toString());
        assertEquals(1, t.size(), "the good entry stays");
        EffectTable.parse(Map.of("y:almighty/effects/broken.json", "{not json"), errors);
        assertEquals(3, errors.size());
    }

    /** The shipped vanilla table parses whole, and every kind it names is in the profiles' vocabulary. */
    @Test
    void shippedVanillaTableParses() throws IOException {
        String text;
        try (InputStream in = EffectTableTest.class.getResourceAsStream("/data/minecraft/almighty/effects/vanilla.json")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(Map.of("minecraft:almighty/effects/vanilla.json", text), errors);
        assertTrue(errors.isEmpty(), errors.toString());
        assertTrue(t.size() > 100, "vanilla paths: " + t.size());
        assertEquals("read", t.lookup(List.of("data", "get", "block")).entry().kind(EffectTable.Target.NONE));
        assertEquals("others.harm", t.lookup(List.of("kill")).entry().kind(EffectTable.Target.OTHERS));
        assertEquals("self.creative", t.lookup(List.of("gamemode", "creative")).entry().kind(EffectTable.Target.SELF));
        assertEquals("server.admin", t.lookup(List.of("op")).entry().kind(EffectTable.Target.OTHERS));
    }

    /** A strike's reach (F8b) is read from the table, bounded, and absent by default. */
    @org.junit.jupiter.api.Test
    void reachReadAndBounded() {
        java.util.List<String> errors = new java.util.ArrayList<>();
        EffectTable t = EffectTable.parse(java.util.Map.of("a.json", "{\"commands\": {\"m.nuke\": {\"kind\": \"world.explosive\", \"reach\": 256},"
                + " \"m.salvo\": \"world.explosive\", \"m.bad\": {\"kind\": \"world.explosive\", \"reach\": 100000}}}"), errors);
        org.junit.jupiter.api.Assertions.assertEquals(256, t.lookup(java.util.List.of("m", "nuke", "now")).entry().reach());
        org.junit.jupiter.api.Assertions.assertEquals(0, t.lookup(java.util.List.of("m", "salvo")).entry().reach());
        org.junit.jupiter.api.Assertions.assertNull(t.lookup(java.util.List.of("m", "bad")));
        org.junit.jupiter.api.Assertions.assertTrue(errors.stream().anyMatch(e -> e.contains("reach")), errors.toString());
    }
}
