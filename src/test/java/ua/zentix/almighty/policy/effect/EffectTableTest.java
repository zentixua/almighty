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

/** The effect tables as data: longest prefix, target-dependent kinds, later files override, named mistakes. */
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

    /** A mod's strike names its size argument, summed against the profile's explosive_size. */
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
        assertEquals("server.op", t.lookup(List.of("op")).entry().kind(EffectTable.Target.OTHERS));
        assertEquals("server.admin", t.lookup(List.of("deop")).entry().kind(EffectTable.Target.OTHERS));
    }

    /** A command's reach (how far a mod's strike changes blocks: its held box widens by it) is read, bounded, absent by default. */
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

    /** Caps are data in either form, numbers only. */
    @Test
    void capsReadInEitherForm() {
        java.util.List<String> errors = new java.util.ArrayList<>();
        EffectTable t = EffectTable.parse(java.util.Map.of("a.json", "{\"commands\": {\"m.spray\": {\"self\": \"chat.reply\", \"others\": \"chat.all\","
                + " \"caps\": {\"count\": 100}}, \"m.big\": {\"kind\": \"blocks\", \"caps\": {\"radius\": 8}},"
                + " \"m.bad\": {\"kind\": \"blocks\", \"caps\": {\"radius\": \"x\"}}}}"), errors);
        org.junit.jupiter.api.Assertions.assertEquals(100.0, t.lookup(java.util.List.of("m", "spray")).entry().caps().get("count"));
        org.junit.jupiter.api.Assertions.assertEquals(8.0, t.lookup(java.util.List.of("m", "big")).entry().caps().get("radius"));
        org.junit.jupiter.api.Assertions.assertNull(t.lookup(java.util.List.of("m", "bad")));
        org.junit.jupiter.api.Assertions.assertTrue(errors.stream().anyMatch(e -> e.contains("caps")), errors.toString());
    }

    /**
     * The box a command writes is data in either form (a mod's fill-like command counts toward the tick's volume bound
     * and the block quota by its own table); vanilla's fill, clone, fillbiome and setblock name theirs.
     */
    @Test
    void boxReadInEitherForm() throws IOException {
        java.util.List<String> errors = new java.util.ArrayList<>();
        EffectTable t = EffectTable.parse(java.util.Map.of("a.json", "{\"commands\": {\"m.paint\": {\"kind\": \"blocks\", \"box\": [\"a\", \"b\"]},"
                + " \"m.wipe\": {\"entities\": \"spawn\", \"box\": [\"p\", \"q\"]}, \"m.bad\": {\"kind\": \"blocks\", \"box\": [\"a\"]}}}"), errors);
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("a", "b"), t.lookup(java.util.List.of("m", "paint")).entry().box());
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("p", "q"), t.lookup(java.util.List.of("m", "wipe")).entry().box());
        org.junit.jupiter.api.Assertions.assertNull(t.lookup(java.util.List.of("m", "bad")));
        org.junit.jupiter.api.Assertions.assertTrue(errors.stream().anyMatch(e -> e.contains("box")), errors.toString());
        java.util.Map<String, String> files = new LinkedHashMap<>();
        files.put("a.json", "{\"commands\": {\"fill\": {\"kind\": \"blocks\", \"box\": [\"from\", \"to\"]}}}");
        files.put("b.json", "{\"commands\": {\"fill\": {\"kind\": \"blocks\", \"undoable\": \"partial\"}, \"m.odd\": {\"kind\": \"blocks\", \"box\": [1, \"\"]}}}");
        errors.clear();
        EffectTable over = EffectTable.parse(files, errors);
        // An override for another reason keeps the box: the tick's volume bound stays on.
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("from", "to"), over.lookup(java.util.List.of("fill")).entry().box());
        org.junit.jupiter.api.Assertions.assertNull(over.lookup(java.util.List.of("m", "odd")), "a box of a number and a blank is refused");
        String text;
        try (InputStream in = EffectTableTest.class.getResourceAsStream("/data/minecraft/almighty/effects/vanilla.json")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        EffectTable vanilla = EffectTable.parse(java.util.Map.of("vanilla.json", text), new java.util.ArrayList<>());
        for (String c : new String[] {"fill", "clone", "fillbiome", "setblock"}) {
            org.junit.jupiter.api.Assertions.assertNotNull(vanilla.lookup(java.util.List.of(c)).entry().box(), c);
        }
        // fill|setblock … destroy drop their blocks' loot, so undo cannot bring them back (it would make the drops twice),
        // yet the box they write stays: the tick's volume bound and the block quota still count them.
        for (String c : new String[] {"fill", "setblock"}) {
            EffectTable.Match destroy = vanilla.lookup(java.util.List.of(c, "destroy"));
            org.junit.jupiter.api.Assertions.assertEquals(c + ".destroy", destroy.prefix());
            org.junit.jupiter.api.Assertions.assertEquals(vanilla.lookup(java.util.List.of(c)).entry().box(), destroy.entry().box(), c);
            org.junit.jupiter.api.Assertions.assertEquals(EffectTable.Undoable.NONE, vanilla.undoable(destroy, EffectTable.Target.NONE, "blocks"), c);
            org.junit.jupiter.api.Assertions.assertEquals(EffectTable.Undoable.JOURNAL, vanilla.undoable(vanilla.lookup(java.util.List.of(c, "replace")), EffectTable.Target.NONE, "blocks"), c);
        }
        // 26.x: fill … replace <filter> destroy.
        EffectTable.Match filtered = vanilla.lookup(java.util.List.of("fill", "replace", "destroy"));
        org.junit.jupiter.api.Assertions.assertEquals(EffectTable.Undoable.NONE, vanilla.undoable(filtered, EffectTable.Target.NONE, "blocks"));
        org.junit.jupiter.api.Assertions.assertEquals(java.util.List.of("from", "to"), filtered.entry().box());
    }

    /**
     * Undo reverts what the GM's own operations recorded, at the operation (audit/CommandRecord): every shipped entry
     * that says journal for some target names how it is recorded (a box, a spawn place, an item kind for players, or a
     * setting the global lane records), never "journal" with nothing to record it.
     */
    @Test
    void everyJournalEntryHasARecorder() throws IOException {
        EffectTable vanilla = vanilla();
        java.util.Set<String> journal = new java.util.TreeSet<>();
        vanilla.journalKinds().values().forEach(journal::addAll);
        journal.remove("default");
        assertTrue(journal.size() > 10, journal.toString());
        for (String path : journal) {
            EffectTable.Recorded how = vanilla.recorded(vanilla.lookup(List.of(path.split("\\."))));
            assertTrue(how != EffectTable.Recorded.UNRECORDED, path + " says journal but names no recorder");
        }
        Map<String, EffectTable.Recorded> expected = Map.of("summon", EffectTable.Recorded.AT, "clone", EffectTable.Recorded.BOX,
                "data.merge.block", EffectTable.Recorded.BOX, "loot.insert", EffectTable.Recorded.BOX, "give", EffectTable.Recorded.PLAYERS,
                "time.set", EffectTable.Recorded.SETTINGS, "kill", EffectTable.Recorded.PARTIAL, "fill.destroy", EffectTable.Recorded.PARTIAL,
                "say", EffectTable.Recorded.NOTHING, "place", EffectTable.Recorded.PARTIAL);
        expected.forEach((path, how) -> assertEquals(how, vanilla.recorded(vanilla.lookup(List.of(path.split("\\.")))), path));
        assertEquals(EffectTable.Recorded.PARTIAL, vanilla.recorded(null), "an unclassified (mod) command");
        // forceload add is journal, recorded by its safe path (world/ForcedChunks), not by the command record; the rest of
        // forceload stays none.
        assertEquals(EffectTable.Recorded.SETTINGS, vanilla.recorded(vanilla.lookup(List.of("forceload", "add"))));
        assertEquals(EffectTable.Recorded.PARTIAL, vanilla.recorded(vanilla.lookup(List.of("forceload", "remove"))));
        // The block-entity edits name the block they edit, by each game version's argument name.
        assertEquals(List.of("targetPos|target", "targetPos|target"), vanilla.lookup(List.of("data", "merge", "block")).entry().box());
        assertEquals(List.of("begin", "end", "destination"), vanilla.lookup(List.of("clone")).entry().box());
    }

    /** {@code at}, a box's destination corner and alternative argument names parse, and an override keeps them. */
    @Test
    void atDestinationAndAlternativesAreData() {
        List<String> errors = new ArrayList<>();
        Map<String, String> files = new LinkedHashMap<>();
        files.put("a.json", "{\"commands\": {\"m.spawn\": {\"kind\": \"spawn\", \"undoable\": \"journal\", \"at\": \"where\"},"
                + " \"m.copy\": {\"kind\": \"blocks\", \"box\": [\"a\", \"b\", \"to\"]}, \"m.alt\": {\"kind\": \"blocks\", \"box\": [\"x|y\", \"x|y\"]},"
                + " \"m.four\": {\"kind\": \"blocks\", \"box\": [\"a\", \"b\", \"c\", \"d\"]}, \"m.blank\": {\"kind\": \"spawn\", \"at\": \"a||b\"}}}");
        files.put("b.json", "{\"commands\": {\"m.spawn\": {\"kind\": \"spawn\", \"undoable\": \"partial\"}}}");
        EffectTable t = EffectTable.parse(files, errors);
        assertEquals("where", t.lookup(List.of("m", "spawn")).entry().at(), "an override keeps the spawn place");
        assertEquals(EffectTable.Recorded.AT, t.recorded(t.lookup(List.of("m", "spawn"))));
        assertEquals(List.of("a", "b", "to"), t.lookup(List.of("m", "copy")).entry().box());
        assertEquals("y", EffectTable.Entry.argument("x|y", java.util.Set.of("y", "z")));
        assertNull(EffectTable.Entry.argument("x|y", java.util.Set.of("z")));
        assertNull(t.lookup(List.of("m", "four")), "four corners are refused");
        assertNull(t.lookup(List.of("m", "blank")), "a blank alternative is refused");
        assertEquals(2, errors.size(), errors.toString());
    }

    private static EffectTable vanilla() throws IOException {
        String text;
        try (InputStream in = EffectTableTest.class.getResourceAsStream("/data/minecraft/almighty/effects/vanilla.json")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        return EffectTable.parse(Map.of("vanilla.json", text), new ArrayList<>());
    }

    /**
     * Undoable is data. A kind's default comes from the top-level object (a later file overrides it per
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
        // Undo reverts only what the GM's own operations recorded: no entity's before is kept, so a mob killed, moved or
        // rewritten stays as the change left it.
        assertEquals("none", u(t, ent, "kill"), "a killed or removed entity does not come back");
        assertEquals("none", u(t, others, "kill"), "a player's death is not recorded");
        // A player: experience and their own effects come back whole; a move and a mode only in part (they walk on, creative was
        // used); what an effect did to another player, a ride or a trigger is not kept.
        for (EffectTable.Target who : List.of(self, others, none)) {
            assertEquals("journal", u(t, who, "experience"), who + ": experience");
            if (who != others) assertEquals("journal", u(t, who, "effect", "give"), who + ": effect give");
            for (String[] p : List.of(new String[] {"teleport"}, new String[] {"spreadplayers"}, new String[] {"rotate"}, new String[] {"gamemode"},
                    new String[] {"gamemode", "creative"}, new String[] {"gamemode", "spectator"})) assertEquals("partial", u(t, who, p), who + ": " + String.join(" ", p));
            for (String[] p : List.of(new String[] {"ride"}, new String[] {"trigger"})) assertEquals("none", u(t, who, p), who + ": " + String.join(" ", p));
        }
        for (String verb : List.of("give", "clear")) assertEquals("none", u(t, others, "effect", verb), "it goes back, but asks first: " + verb);
        assertEquals("partial", u(t, others, "damage"));
        for (String kind : List.of("self.move", "self.state", "self.creative", "others.move", "others.prank")) {
            assertEquals("none", t.undoable(kind).id(), "kind default: " + kind);
        }
        // Items for players stay journaled: their slots are recorded.
        for (String[] p : List.of(new String[] {"give"}, new String[] {"clear"}, new String[] {"item", "replace", "entity"},
                new String[] {"item", "modify", "entity"}, new String[] {"loot", "give"}, new String[] {"loot", "replace", "entity"},
                new String[] {"enchant"})) {
            assertEquals("journal", u(t, others, p), "others: " + String.join(" ", p));
            assertEquals("journal", u(t, self, p), "self: " + String.join(" ", p));
        }
        for (String[] p : List.of(new String[] {"effect", "give"}, new String[] {"effect", "clear"}, new String[] {"tag"})) {
            assertEquals("journal", u(t, ent, p), "entities: " + String.join(" ", p));
        }
        for (String[] p : List.of(new String[] {"teleport"}, new String[] {"spreadplayers"}, new String[] {"rotate"},
                new String[] {"data", "merge", "entity"}, new String[] {"data", "modify", "entity"}, new String[] {"data", "remove", "entity"},
                new String[] {"attribute"}, new String[] {"damage"})) {
            assertEquals("partial", u(t, ent, p), "entities: " + String.join(" ", p));
        }
        for (String[] p : List.of(new String[] {"item", "replace", "entity"}, new String[] {"item", "modify", "entity"}, new String[] {"loot", "replace", "entity"},
                new String[] {"enchant"}, new String[] {"kill"}, new String[] {"ride"})) {
            assertEquals("none", u(t, ent, p), "entities: " + String.join(" ", p));
        }
        // Of another player's data nothing is kept.
        assertEquals("none", u(t, others, "data", "merge", "entity"));
        assertEquals("none", u(t, others, "attribute"), "a player's attributes are not recorded");
        assertEquals("journal", u(t, others, "tag"), "a player's tags come back whole");
        assertEquals("journal", u(t, none, "gamerule"));
        assertEquals("journal", u(t, none, "time", "set"));
        assertEquals("journal", u(t, none, "scoreboard", "objectives", "add"));
        // #576: a score comes back as it was, and an objective with its scores.
        for (String verb : List.of("set", "add", "remove", "reset", "operation")) assertEquals("journal", u(t, none, "scoreboard", "players", verb));
        assertEquals("partial", u(t, none, "scoreboard", "players", "enable"));
        for (String verb : List.of("remove", "modify", "setdisplay")) assertEquals("journal", u(t, none, "scoreboard", "objectives", verb));
        assertEquals("none", u(t, none, "say"));
        assertEquals("none", u(t, others, "advancement"));
        assertEquals("partial", t.undoable(Effect.MODS).id());
        // Undo reverts only what the GM's own operations recorded: a blast is the game's later work, never undone.
        assertEquals("none", t.undoable("world.explosive").id());
        // Their own writes come back; what flows or burns out of what they copied or generated does not.
        assertEquals("partial", u(t, none, "clone"));
        assertEquals("partial", u(t, none, "place", "feature"));
        assertEquals("partial", u(t, none, "place", "template"));
        // Of players items, effects given and experience: no move, creative, prank or harm kind is journal anywhere.
        assertEquals(java.util.Set.of("read", "blocks", "self.items", "self.state", "spawn", "world.shared", "others.give", "others.take", "others.observe",
                "world.rules", "chat.all"), t.journalKinds().keySet());
        // Whatever a server shares comes back value by value (world/SharedSettings). What ran on meanwhile does not, though the setting does: hunger, mobs
        // and crops at another tick rate or none, whoever first joined in another game mode, a border's harm. So these ask first.
        for (String[] p : List.of(new String[] {"team", "add"}, new String[] {"team", "join"}, new String[] {"team", "remove"}, new String[] {"bossbar", "add"},
                new String[] {"bossbar", "set"}, new String[] {"data", "remove", "storage"}, new String[] {"setworldspawn"},
                new String[] {"worldborder", "warning"})) {
            assertEquals("journal", u(t, none, p), String.join(" ", p));
        }
        for (String[] p : List.of(new String[] {"tick", "sprint"}, new String[] {"tick", "rate"}, new String[] {"tick", "freeze"}, new String[] {"tick", "unfreeze"},
                new String[] {"defaultgamemode"}, new String[] {"worldborder", "damage"})) assertEquals("none", u(t, none, p), String.join(" ", p));
    }

    private static String u(EffectTable t, EffectTable.Target target, String... path) {
        EffectTable.Match m = t.lookup(List.of(path));
        return t.undoable(m, target, m.entry().kind(target)).id();
    }

    /**
     * Conflicts come from the tables. The shipped table puts time, weather, a game rule (named by two
     * nodes), the difficulty and the world border in the lane, keeps scores, teams, storage and forceloads out, and
     * holds what writes blocks; queries and unclassified commands do neither.
     */
    @Test
    void shippedConflicts() throws IOException {
        String text;
        try (InputStream in = EffectTableTest.class.getResourceAsStream("/data/minecraft/almighty/effects/vanilla.json")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(Map.of("minecraft:almighty/effects/vanilla.json", text), errors);
        assertTrue(errors.isEmpty(), errors.toString());
        assertEquals(1, c(t, "time", "set").laneDepth());
        assertEquals(1, c(t, "weather", "clear").laneDepth());
        assertEquals(2, c(t, "gamerule", "keepInventory").laneDepth());
        assertEquals(1, c(t, "difficulty").laneDepth());
        assertEquals(1, c(t, "worldborder", "set").laneDepth());
        assertEquals(1, c(t, "setworldspawn").laneDepth());
        for (List<String> out : List.of(List.of("time", "query"), List.of("worldborder", "get"), List.of("scoreboard", "players", "set"),
                List.of("scoreboard", "objectives", "add"), List.of("team", "add"), List.of("data", "modify", "storage"),
                List.of("forceload", "add"), List.of("fill"), List.of("say"), List.of("somemod", "terraform"))) {
            assertEquals(0, t.conflicts(out).laneDepth(), "not in the lane: " + out);
        }
        for (String block : List.of("fill", "setblock", "clone", "place", "fillbiome")) assertTrue(c(t, block).holds(), block);
        assertTrue(c(t, "data", "merge", "block").holds());
        assertTrue(c(t, "loot", "replace", "block").holds());
        for (List<String> free : List.of(List.of("summon"), List.of("teleport"), List.of("time", "set"), List.of("data", "merge", "entity"),
                List.of("somemod", "terraform"))) {
            assertTrue(!t.conflicts(free).holds(), "holds nothing: " + free);
        }
    }

    /** A mod's or datapack's table joins by data: kind defaults, entry overrides, a later file's say; mistakes named. */
    @Test
    void conflictsAreData() {
        Map<String, String> files = new LinkedHashMap<>();
        files.put("minecraft:almighty/effects/vanilla.json", """
                {"lane": {"world.shared": true}, "holds": {"blocks": true},
                 "commands": {"time": "world.shared", "fill": "blocks"}}""");
        files.put("seasons:almighty/effects/seasons.json", """
                {"lane": {"world.rules": true},
                 "commands": {"seasons": "world.shared", "seasons.query": "read", "zone.rule": {"kind": "world.rules", "lane": 3},
                              "zone.list": {"kind": "world.rules", "lane": false}, "terra.raise": {"kind": "spawn", "holds": true, "reach": 16},
                              "paint": {"self": "blocks", "none": "blocks", "holds": false}}}""");
        List<String> errors = new ArrayList<>();
        EffectTable t = EffectTable.parse(files, errors);
        assertTrue(errors.isEmpty(), errors.toString());
        assertEquals(1, c(t, "seasons", "set").laneDepth());
        assertEquals(0, c(t, "seasons", "query").laneDepth());
        assertEquals(3, c(t, "zone", "rule", "pvp").laneDepth());
        assertEquals(0, c(t, "zone", "list").laneDepth());
        assertTrue(c(t, "terra", "raise").holds());
        assertEquals(16, c(t, "terra", "raise").reach());
        assertTrue(!c(t, "paint").holds(), "an entry by target overrides its kind's holds");
        assertTrue(c(t, "fill").holds());
        errors.clear();
        EffectTable.parse(Map.of("x.json", """
                {"lane": {"world.shared": "yes", "nonsense": true}, "holds": [],
                 "commands": {"a": {"kind": "world.rules", "lane": 0}, "b": {"kind": "blocks", "holds": 1}, "c": {"kind": "world.rules", "lane": true}}}"""),
                errors);
        assertEquals(6, errors.size(), errors.toString());
    }

    /**
     * Which kinds claims guard beyond blocks is the tables' {@code claims}: the shipped table guards summoning,
     * explosives, taking, harm and pranks, not moves or reads; a later file widens or narrows it per kind.
     */
    @Test
    void claimsAreData() throws IOException {
        EffectTable t = vanilla();
        for (String k : List.of("spawn", "world.explosive", "others.take", "others.harm", "others.prank")) assertTrue(t.claimed(List.of(k)), k);
        for (String k : List.of("read", "others.move", "blocks", "chat.all", "self.items")) assertTrue(!t.claimed(List.of(k)), k);
        assertTrue(t.claimed(List.of("read", "spawn")), "any one of the kinds");
        String text;
        try (InputStream in = EffectTableTest.class.getResourceAsStream("/data/minecraft/almighty/effects/vanilla.json")) {
            text = new String(in.readAllBytes(), StandardCharsets.UTF_8);
        }
        Map<String, String> files = new LinkedHashMap<>();
        files.put("minecraft:almighty/effects/vanilla.json", text);
        files.put("config:claims.json", """
                {"claims": {"others.move": true, "others.prank": false}}""");
        List<String> errors = new ArrayList<>();
        EffectTable owner = EffectTable.parse(files, errors);
        assertTrue(errors.isEmpty(), errors.toString());
        assertTrue(owner.claimed(List.of("others.move")));
        assertTrue(!owner.claimed(List.of("others.prank")));
        assertTrue(owner.claimed(List.of("spawn")), "the rest kept");
    }

    private static EffectTable.Conflicts c(EffectTable t, String... path) {
        return t.conflicts(List.of(path));
    }
}
