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

    /**
     * E8.6 (ADR-12): conflicts from data. An entry's {@code global} puts its command in the lane; the top-level
     * {@code holds} names the kinds that hold their places, the union of every file (a mod's file adds its kind); the
     * shipped vanilla table holds blocks and explosives and marks the shared settings global.
     */
    @Test
    void globalAndHoldsAreData() throws Exception {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.json", "{\"holds\": [\"blocks\"], \"commands\": {\"m.season\": {\"kind\": \"world.shared\", \"global\": true}, \"m.paint\": \"blocks\"}}");
        files.put("b.json", "{\"holds\": [\"spawn\", \"nope\"], \"commands\": {\"m.bad\": {\"kind\": \"spawn\", \"global\": 1}}}");
        java.util.List<String> errors = new java.util.ArrayList<>();
        EffectTable t = EffectTable.parse(files, errors);
        org.junit.jupiter.api.Assertions.assertTrue(t.lookup(java.util.List.of("m", "season")).entry().global());
        org.junit.jupiter.api.Assertions.assertFalse(t.lookup(java.util.List.of("m", "paint")).entry().global());
        org.junit.jupiter.api.Assertions.assertTrue(t.holds("blocks") && t.holds("spawn") && !t.holds("self.move"), "the union of the files");
        org.junit.jupiter.api.Assertions.assertTrue(errors.stream().anyMatch(e -> e.contains("nope")) && errors.stream().anyMatch(e -> e.contains("global")), errors.toString());
        String vanilla;
        try (var in = EffectTableTest.class.getResourceAsStream("/data/minecraft/almighty/effects/vanilla.json")) {
            vanilla = new String(in.readAllBytes(), java.nio.charset.StandardCharsets.UTF_8);
        }
        EffectTable v = EffectTable.parse(Map.of("vanilla.json", vanilla), errors);
        org.junit.jupiter.api.Assertions.assertTrue(v.holds("blocks") && v.holds("world.explosive") && !v.holds("spawn"));
        for (String g : java.util.List.of("time", "weather", "gamerule", "difficulty", "worldborder", "defaultgamemode", "setworldspawn", "tick")) {
            org.junit.jupiter.api.Assertions.assertTrue(v.lookup(java.util.List.of(g)).entry().global(), g);
        }
        org.junit.jupiter.api.Assertions.assertFalse(v.lookup(java.util.List.of("time", "query")).entry().global(), "a query is no setting");
    }

    /**
     * E3.8 (ADR-2): undoable is data. A kind's default comes from the top-level object (a later file overrides it per
     * kind; an unnamed kind is none), an entry overrides it as one value or by target, and a kind the reader raises
     * (a harmful effect) keeps the entry's own value.
     */
    @Test
    void undoableDefaultsAndOverrides() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("minecraft:almighty/effects/vanilla.json", """
                {"undoable": {"blocks": "journal", "spawn": "partial", "self.state": "journal"},
                 "commands": {"fill": "blocks", "fillbiome": {"kind": "blocks", "undoable": "none"},
                  "kill": {"self": "self.state", "entities": "spawn", "undoable": {"self": "none", "entities": "partial"}},
                  "effect.give": {"self": "self.state", "others": "others.give", "undoable": {"self": "journal", "others": "journal"}}}}""");
        files.put("mod:almighty/effects/mod.json", """
                {"undoable": {"spawn": "journal"}, "commands": {"mod.zap": "spawn"}}""");
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(files, errors);
        assertTrue(errors.isEmpty(), errors.toString());
        assertEquals(EffectTable.Undoable.JOURNAL, t.undoable("blocks"));
        assertEquals(EffectTable.Undoable.JOURNAL, t.undoable("spawn"), "a later file overrides the kind's default");
        assertEquals(EffectTable.Undoable.NONE, t.undoable("world.rules"), "a kind no file names promises nothing");
        EffectTable.Match fill = t.lookup(List.of("fill")), biome = t.lookup(List.of("fillbiome")), kill = t.lookup(List.of("kill"));
        assertEquals(EffectTable.Undoable.JOURNAL, t.undoable(fill, EffectTable.Target.NONE, "blocks"));
        assertEquals(EffectTable.Undoable.NONE, t.undoable(biome, EffectTable.Target.NONE, "blocks"), "the entry's own value");
        assertEquals(EffectTable.Undoable.NONE, t.undoable(kill, EffectTable.Target.SELF, "self.state"));
        assertEquals(EffectTable.Undoable.PARTIAL, t.undoable(kill, EffectTable.Target.ENTITIES, "spawn"));
        assertEquals(EffectTable.Undoable.JOURNAL, t.undoable(t.lookup(List.of("effect", "give")), EffectTable.Target.OTHERS, "others.harm"),
                "a raised kind keeps the entry's value");
        assertEquals(EffectTable.Undoable.NONE, t.undoable(null, EffectTable.Target.NONE, "mods"), "unclassified: the kind's default");
        // Every kind some entry or default marks journal, with where: each needs a GameTest.
        Map<String, java.util.SortedSet<String>> journal = t.journalKinds();
        assertEquals(java.util.Set.of("blocks", "spawn", "self.state", "others.give"), journal.keySet(), journal.toString());
        assertEquals(java.util.Set.of("default", "fill"), journal.get("blocks"));
        assertEquals(java.util.Set.of("effect.give"), journal.get("others.give"));
    }

    @Test
    void undoableMistakesAreNamed() {
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(Map.of("x.json", """
                {"undoable": {"blocks": "maybe", "nonsense": "journal"},
                 "commands": {"a": {"kind": "blocks", "undoable": "yes"}, "b": {"self": "self.state", "undoable": {"friends": "none"}}, "c": "blocks"}}"""), errors);
        assertEquals(4, errors.size(), errors.toString());
        assertEquals(1, t.size(), "the good entry stays");
        assertEquals(EffectTable.Undoable.NONE, t.undoable("blocks"), "a bad default is not taken");
        assertEquals(EffectTable.Undoable.PARTIAL, EffectTable.Undoable.min(EffectTable.Undoable.JOURNAL, EffectTable.Undoable.PARTIAL));
    }

    /** The shipped table's values: what the journal records is journal, what it cannot is none or partial. */
    @Test
    void shippedUndoable() throws IOException {
        String text;
        try (InputStream in = EffectTableTest.class.getResourceAsStream("/data/minecraft/almighty/effects/vanilla.json")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(Map.of("minecraft:almighty/effects/vanilla.json", text), errors);
        assertTrue(errors.isEmpty(), errors.toString());
        for (String kind : EffectTable.KINDS) assertTrue(text.contains("\"" + kind + "\": \""), "every kind has a default: " + kind);
        EffectTable.Target self = EffectTable.Target.SELF, others = EffectTable.Target.OTHERS, ent = EffectTable.Target.ENTITIES, none = EffectTable.Target.NONE;
        assertEquals("journal", u(t, self, "setblock"));
        assertEquals("none", u(t, none, "fillbiome"));
        assertEquals("journal", u(t, none, "summon"));
        assertEquals("partial", u(t, ent, "kill"));
        assertEquals("none", u(t, others, "kill"), "a player's death is not recorded");
        assertEquals("journal", u(t, others, "gamemode"));
        assertEquals("journal", u(t, others, "teleport"));
        assertEquals("none", u(t, ent, "teleport"), "moved entities are not recorded");
        assertEquals("journal", u(t, none, "gamerule"));
        assertEquals("journal", u(t, none, "time", "set"));
        assertEquals("journal", u(t, none, "scoreboard", "objectives", "add"));
        assertEquals("partial", u(t, none, "scoreboard", "players", "set"));
        assertEquals("none", u(t, none, "say"));
        assertEquals("none", u(t, others, "advancement"));
        assertEquals("partial", t.undoable(Effect.MODS).id());
        assertEquals(java.util.Set.of("read", "blocks", "self.move", "self.state", "self.creative", "self.items", "spawn", "world.shared",
                "world.explosive", "others.give", "others.move", "others.prank", "others.take", "others.harm", "world.rules"), t.journalKinds().keySet());
    }

    private static String u(EffectTable t, EffectTable.Target target, String... path) {
        EffectTable.Match m = t.lookup(List.of(path));
        return t.undoable(m, target, m.entry().kind(target)).id();
    }
}
