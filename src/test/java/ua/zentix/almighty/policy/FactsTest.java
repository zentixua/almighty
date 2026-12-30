package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.policy.effect.Effect;
import ua.zentix.almighty.policy.effect.EffectTable;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * What the server says will run comes from the call itself, in plain words, whatever the agent's summary says: for
 * commands, from the effects their decision read from vanilla's parse (here built as the reader makes them; the
 * reader itself is read on a real server in {@code GmEffectsGameTests.factsAndPrivacyReadTheParse}).
 */
class FactsTest {
    private static JsonObject cmd(String... commands) {
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for (String c : commands) a.add(c);
        p.add("commands", a);
        return p;
    }

    /** An effect as the reader makes it: the path that runs, the table's entry, kind, target class and arguments. */
    static Effect fx(String path, String kind, EffectTable.Target target, Set<String> also, Object... args) {
        Map<String, Effect.Arg> a = new LinkedHashMap<>();
        for (int i = 0; i < args.length; i += 2) a.put((String) args[i], (Effect.Arg) args[i + 1]);
        return new Effect(path.replace('.', ' '), true, List.of(path.split("\\.")), path, kind, also, target, Map.of(), false,
                "minecraft:overworld", List.of(), ua.zentix.almighty.policy.ContentLimits.Amounts.NONE, 0, 1, null, 0, 0, null,
                List.of(), true, false, Map.of(), false, a, Effect.Unusual.NONE);
    }

    static Effect fx(String path, String kind, EffectTable.Target target, Object... args) {
        return fx(path, kind, target, Set.of(), args);
    }

    static Effect.Arg who(String... players) {
        return new Effect.Arg("@x", false, new Effect.Who(false, List.of(players), 0, 0));
    }

    static Effect.Arg self() {
        return new Effect.Arg("@s", false, new Effect.Who(true, List.of(), 0, 0));
    }

    static Effect.Arg text(String t) {
        return Effect.Arg.text(t);
    }

    static Effect.Arg at(int x, int y, int z) {
        return Effect.Arg.place(x, y, z);
    }

    private static final EffectTable.Target NONE = EffectTable.Target.NONE, SELF = EffectTable.Target.SELF, OTHERS = EffectTable.Target.OTHERS;

    private static String en(List<Effect> effects, String... commands) {
        return Facts.english(Facts.of("command", cmd(commands), "Alex", effects));
    }

    private static String en(Effect e) {
        return en(List.of(e), e.command());
    }

    @Test
    void commandsInPlainWords() {
        assertEquals("kill (Bob, Jo)", en(fx("kill", "others.harm", OTHERS, "targets", who("Bob", "Jo"))));
        assertEquals("give 64 × diamond to Bob", en(fx("give", "others.give", OTHERS, "targets", who("Bob"), "item", text("diamond"), "count", text("64"))));
        assertEquals("give 1 × diamond to Alex", en(fx("give", "self.items", SELF, "targets", self(), "item", text("diamond"))),
                "the requester's own match is named as them");
        assertEquals("kill (Alex)", en(fx("kill", "self.state", SELF)), "kill without a target kills the one who runs it");
        // The reader counts whoever runs a command without a selector as its target: blocks name no one for it.
        assertEquals("change blocks at 0 64 0 … 10 70 10", en(fx("fill", "blocks", SELF, "from", at(0, 64, 0), "to", at(10, 70, 10), "block", text("snow"))));
        assertEquals("copy blocks at 0 64 0 … 1 65 1 → 5 64 5", en(fx("clone", "blocks", NONE, "begin", at(0, 64, 0), "end", at(1, 65, 1),
                "destination", at(5, 64, 5))));
        assertEquals("teleport Alex to Bob", en(fx("teleport", "self.move", OTHERS, "destination", who("Bob"))), "aliases are resolved by the parse");
        assertEquals("teleport Bob to 1 2 3", en(fx("teleport", "others.move", OTHERS, "targets", who("Bob"), "location", at(1, 2, 3))));
        assertEquals("summon zombie at 4 64 4", en(fx("summon", "spawn", NONE, "entity", text("zombie"), "pos", at(4, 64, 4))));
        assertEquals("run the function x:boom", en(fx("function", "mods", NONE, "name", text("x:boom"))));
        assertEquals("schedule the function x:later", en(fx("schedule.function", "mods", NONE, "function", text("x:later"), "time", text("1d"))));
        assertEquals("change the weather", en(fx("weather.clear", "world.shared", NONE)));
        assertEquals("set a spawn point (Bob) at 1 64 1", en(fx("spawnpoint", "others.move", OTHERS, "targets", who("Bob"), "pos", at(1, 64, 1))));
    }

    /** Whom a selector matched is told as it was when the call was decided: names, others counted, nobody said so. */
    @Test
    void whomTheParseMatched() {
        assertEquals("kill (nobody right now)", en(fx("kill", "spawn", NONE, "targets", who())));
        assertEquals("kill (3 creatures and objects)", en(fx("kill", "spawn", EffectTable.Target.ENTITIES,
                "targets", new Effect.Arg("@e", false, new Effect.Who(false, List.of(), 0, 3)))));
        assertEquals("kill (Alex, A, B, C, D, E, 2 more)", en(fx("kill", "others.harm", OTHERS,
                "targets", new Effect.Arg("@a", false, new Effect.Who(true, List.of("A", "B", "C", "D", "E", "F", "G"), 0, 0)))));
        // A command no effect table classifies (a mod's) is named as the parse named it.
        Effect mod = new Effect("explode big", true, List.of("explode"), null, Effect.MODS, Set.of(), NONE, Map.of(), true, "minecraft:overworld",
                List.of(), ua.zentix.almighty.policy.ContentLimits.Amounts.NONE, 0, 1, null);
        assertEquals("run the command /explode", en(List.of(mod), "explode big"));
    }

    /**
     * Review of #604: players a selector matched are counted, never named, so a requester's question or receipt never
     * tells them who stands where (others.observe, G122); a player the command names is named.
     */
    @Test
    void aSelectorsPlayersAreCountedNotNamed() {
        Effect.Arg near = new Effect.Arg("@a[distance=..30]", false, new Effect.Who(true, List.of(), 2, 0));
        String s = en(fx("title", "chat.all", OTHERS, "execute.as", near, "targets", new Effect.Arg("@s", false, new Effect.Who(true, List.of(), 2, 0))));
        assertEquals("show a title (Alex, 2 other players or what is theirs), for each of Alex, 2 other players or what is theirs", s);
        assertEquals("kill (1 other player or what is theirs)", en(fx("kill", "others.harm", OTHERS, "targets",
                new Effect.Arg("@p", false, new Effect.Who(false, List.of(), 1, 0)))));
        var ru = Facts.of("command", cmd("kill @a"), "Alex", List.of(fx("kill", "others.harm", OTHERS, "targets",
                new Effect.Arg("@a", false, new Effect.Who(false, List.of(), 3, 0)))));
        assertEquals("убить (3 других игрока или их вещи)", fallbacks(Facts.component(ru, "ru_ru")));
    }

    /** A long call is described in bounded memory: a few risky commands named, the rest counted, quiet ones folded. */
    @Test
    void aLongCallIsDescribedInBoundedMemory() {
        Facts.Described d = new Facts.Described();
        String[] lines = new String[10_000];
        for (int i = 0; i < lines.length; i++) {
            lines[i] = "kill P" + i;
            d.add(fx("kill", "others.harm", OTHERS, "targets", who("P" + i)), "Alex");
        }
        JsonObject fn = new JsonObject();
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for (String l : lines) a.add(l);
        fn.add("lines", a);
        var facts = Facts.of("function", fn, d);
        assertEquals(Facts.MAX_RISKY + 1, facts.size(), "the risky ones up to the bound, then a count and what they do");
        assertTrue(Facts.english(facts).endsWith("and " + (10_000 - Facts.MAX_RISKY) + " more commands: kill (P10, P11, P12, P13, P14, P15, P16, P17, P18, P19, P20, P8, …)"), Facts.english(facts));
    }

    private static Effect with(Effect e, Set<String> blocks, Set<String> filled) {
        return new Effect(e.command(), true, e.path(), e.matched(), e.kind(), e.also(), e.target(), e.others(), false, e.dim(),
                e.args().values().stream().filter(Effect.Arg::place).map(a -> java.util.Arrays.stream(a.text().split(" ")).mapToInt(Integer::parseInt).toArray()).toList(),
                e.amounts(), 0, 1, null, 0, 0, "journal", List.of(), true, false, Map.of(), false, e.args(),
                new Effect.Unusual(new java.util.TreeSet<>(blocks), new java.util.TreeSet<>(filled)));
    }

    /**
     * #855: only the start of a long call is shown, so what its other commands do is told as well: where they write, whom
     * they act on, and by name the blocks that burn, flow, explode, hold something or are never built for others.
     */
    @Test
    void whatIsNotShownIsStillTold() {
        java.util.List<Effect> all = new java.util.ArrayList<>();
        for (int i = 0; i < 50; i++) all.add(with(fx("setblock", "blocks", NONE, "pos", at(i, 64, 0)), Set.of(), Set.of()));
        for (int i = 0; i < 10; i++) all.add(fx("kill", "others.harm", OTHERS, "targets", who("P" + i)));
        for (int i = 0; i < 10; i++) all.add(with(fx("setblock", "blocks", NONE, "pos", at(i, 70, 90)), Set.of("lava", "command_block"), Set.of("command_block", "chest")));
        for (int n : new int[] {3, 4}) all.add(fx("kill", "spawn", EffectTable.Target.ENTITIES, "targets", new Effect.Arg("@e", false, new Effect.Who(false, List.of(), 0, n))));
        all.add(fx("kill", "self.state", SELF, "targets", self()));
        String said = Facts.english(Facts.of("command", cmd(all.stream().map(Effect::command).toArray(String[]::new)), "Alex", all));
        assertTrue(said.endsWith("; and 65 more commands: change blocks at 0 64 0 … 49 70 90 (includes lava, chest with contents,"
                + " command_block with contents), kill (Alex, P8, P9, 7 creatures and objects)"), said);
        // Named by itself too, wherever it stands: never among the harmless.
        assertEquals("change blocks at 1 64 1 (includes lava)", en(with(fx("setblock", "blocks", NONE, "pos", at(1, 64, 1)), Set.of("lava"), Set.of())));
    }

    /** #855: a function's later line meets whoever its selector matches when it runs, so the question tells the selector. */
    @Test
    void aLaterLinesSelectorIsToldAsWritten() {
        Effect kill = fx("kill", "spawn", NONE, "targets", new Effect.Arg("@a[tag=x]", false, new Effect.Who(false, List.of(), 0, 0)));
        assertEquals("kill (nobody right now)", en(kill));
        assertEquals("kill (@a[tag=x])", en(kill.asWritten()));
        Effect named = fx("kill", "others.harm", OTHERS, "targets", new Effect.Arg("Bob", false, new Effect.Who(false, List.of("Bob"), 0, 0)));
        assertEquals("kill (Bob)", en(named.asWritten()));
    }

    /** #855: a build's question says how many blocks, where, and what is out of the ordinary in the whole plan. */
    @Test
    void aBuildIsToldFromItsPlan() {
        Effect plan = new Effect("build", true, List.of("build"), "build", "blocks", Set.of(), NONE, Map.of(), false, "minecraft:the_nether",
                List.of(new int[] {0, 64, 0}, new int[] {9, 70, 9}), new ua.zentix.almighty.policy.ContentLimits.Amounts(0, 1204, 0), 0, 1, null, 0, 0,
                "journal", List.of(), true, false, Map.of(), false, Map.of("clears", text("60"), "saves", text("2")),
                new Effect.Unusual(new java.util.TreeSet<>(Set.of("tnt")), new java.util.TreeSet<>(Set.of("chest"))));
        assertEquals("change 1204 blocks, clear blocks (60), save places as templates (2) at 0 64 0 … 9 70 9 in minecraft:the_nether (includes tnt, chest with contents)", Facts.english(Facts.of("build", new JsonObject(), "Alex", List.of(plan))));
        assertEquals("изменить 1204 блока, убрать блоки (60), сохранить места как шаблоны (2) в 0 64 0 … 9 70 9, измерение minecraft:the_nether (в том числе: tnt, chest с содержимым)",
                fallbacks(Facts.component(Facts.of("build", new JsonObject(), "Alex", List.of(plan)), "ru_ru")));
    }

    /** A build no plan was read of is told from its parameters, a layer written once for five as high as it is built. */
    @Test
    void aBuildsHeightCountsLayersAlike() {
        JsonObject p = JsonParser.parseString("{\"ops\":[{\"op\":\"layers\",\"origin\":[1,64,2],\"palette\":{\"#\":\"stone\"},"
                + "\"layers\":[{\"rows\":[\"##\"],\"times\":5},[\"##\"]]}]}").getAsJsonObject();
        String said = Facts.english(Facts.of("build", p, "Alex", List.of()));
        assertTrue(said.contains("1 64 2") && said.contains("2 69 2"), said);
    }

    /** Under execute, whom it runs as and at is named, and @s of the command it runs is whom execute picked. */
    @Test
    void underExecuteTheChainIsNamed() {
        Effect e = fx("give", "others.give", OTHERS, "execute.as", who("Bob", "Jo"), "execute.at", who("Bob", "Jo"),
                "targets", who("Bob", "Jo"), "item", text("diamond"), "count", text("1"));
        assertEquals("give 1 × diamond to Bob, Jo, for each of Bob, Jo, at each of Bob, Jo", en(e));
        Effect kill = fx("kill", "others.harm", OTHERS, "execute.as", who("Bob"), "execute.other", text("if"));
        assertEquals("kill (Bob), for each of Bob, with other conditions", en(kill), "no target: whoever execute runs it as");
        assertEquals("nothing, on their passengers", en(fx("execute", "read", NONE, "execute.on", text("passengers"))));
    }

    /** Review B2: what makes the call wait for a person is never folded into "and N more", whatever comes first. */
    @Test
    void theRiskyCommandIsAlwaysNamed() {
        Effect time = fx("time.set", "world.shared", NONE), weather = fx("weather.clear", "world.shared", NONE), say = fx("say", "chat.all", NONE),
                kill = fx("kill", "others.harm", OTHERS, "targets", who("Bob"));
        assertEquals("kill (Bob); change the time of day; change the weather; and 1 more command",
                en(List.of(time, weather, say, kill), "time set day", "weather clear", "say hi", "kill Bob"));
        JsonObject fn = new JsonObject();
        fn.add("lines", JsonParser.parseString("[\"# a\", \"\", \"# c\", \"kill Bob\"]"));
        assertEquals("kill (Bob)", Facts.english(Facts.of("function", fn, "Alex", List.of(kill))), "comments run nothing");
        assertEquals("kill (Bob)", en(List.of(kill, kill), "kill Bob", "kill Bob"), "the same fact once");
    }

    /** A function asked at its first line: that line is told, the lines after it (decided at their turn) counted. */
    @Test
    void aFunctionAskedAtItsFirstLineCountsTheRest() {
        JsonObject fn = new JsonObject();
        fn.add("lines", JsonParser.parseString("[\"kill Bob\", \"say hi\", \"time set day\"]"));
        assertEquals("kill (Bob); and 2 more commands", Facts.english(Facts.of("function", fn, "Alex",
                List.of(fx("kill", "others.harm", OTHERS, "targets", who("Bob"))))));
    }

    /** Without effects (asked before any decision, off the server thread) a command call is counted, never guessed from text. */
    @Test
    void noEffectsCountTheCommands() {
        assertEquals("run 1 command", Facts.english(Facts.of("command", cmd("kill @a"), "Alex", null)));
        var two = Facts.of("command", cmd("kill @a", "say hi"), "Alex", null);
        assertEquals("run 2 commands", Facts.english(two));
        assertEquals("выполнить 2 команды", fallbacks(Facts.component(two, "ru_ru")));
    }

    /** B1: a read-only {@code data get} is described as a read; one an execute store writes from is not. */
    @Test
    void dataGetDescribedAsRead() {
        assertEquals("read game data (Bob)", en(fx("data.get.entity", "others.observe", OTHERS, "target", who("Bob"))));
        assertEquals("change game data (Bob)", en(fx("data.merge.entity", "others.take", OTHERS, "target", who("Bob"))));
        String stored = en(fx("data.get.entity", "others.observe", OTHERS, Set.of("others.take"), "target", who("Alex2")));
        assertFalse(stored.contains("read"), stored);
    }

    /** Lead's P22: "and N more" in the language's plural forms, never "1 more commands". */
    @Test
    void moreCommandsTakeThePluralForm() {
        for (int extra : new int[]{1, 2, 5, 21, 22}) {
            java.util.List<Effect> all = new java.util.ArrayList<>(List.of(fx("time.set", "world.shared", NONE), fx("weather.clear", "world.shared", NONE),
                    fx("say", "chat.all", NONE)));
            java.util.List<String> lines = new java.util.ArrayList<>(List.of("time set day", "weather clear", "say hi"));
            for (int i = 0; i < extra; i++) {
                all.add(fx("setblock", "blocks", NONE, "pos", at(i, 64, 0)));
                lines.add("setblock " + i + " 64 0 stone");
            }
            var facts = Facts.of("command", cmd(lines.toArray(new String[0])), "Alex", all);
            String en = Facts.component(facts, "en_us").getString(), ru = fallbacks(Facts.component(facts, "ru_ru"));
            assertTrue(en.endsWith(extra == 1 ? "and 1 more command: change blocks" : "and " + extra + " more commands: change blocks"), en);
            String form = extra % 10 == 1 && extra != 11 ? "команда" : extra % 10 >= 2 && extra % 10 <= 4 ? "команды" : "команд";
            assertTrue(ru.endsWith("и ещё " + extra + " " + form + ": изменить блоки"), ru);
        }
    }

    /** What a client without the mod reads: each translation's fallback with its arguments. */
    private static String fallbacks(net.minecraft.network.chat.Component c) {
        StringBuilder out = new StringBuilder();
        if (c.getContents() instanceof net.minecraft.network.chat.contents.TranslatableContents t && t.getFallback() != null) {
            Object[] args = t.getArgs();
            Object[] shown = new Object[args.length];
            for (int i = 0; i < args.length; i++) shown[i] = args[i] instanceof net.minecraft.network.chat.Component a ? fallbacks(a) : args[i];
            out.append(String.format(java.util.Locale.ROOT, t.getFallback(), shown));
        } else {
            out.append(c.plainCopy().getString());
        }
        for (var sibling : c.getSiblings()) out.append(fallbacks(sibling));
        return out.toString();
    }

    @Test
    void otherMethods() {
        JsonObject build = JsonParser.parseString("{\"ops\":[{\"op\":\"fill\",\"from\":[5,70,5],\"to\":[0,64,0],\"block\":\"snow\"},"
                + "{\"op\":\"set\",\"pos\":[12,80,-3],\"block\":\"torch\"}]}").getAsJsonObject();
        assertEquals("change blocks at 0 64 -3 … 12 80 5", Facts.english(Facts.of("build", build, "Alex", null)));
        assertEquals("run the owner's script nuke", Facts.english(Facts.of("script", JsonParser.parseString("{\"name\":\"nuke\"}").getAsJsonObject(), null, null)));
        assertEquals("run code on the server", Facts.english(Facts.of("script", JsonParser.parseString("{\"code\":\"1\"}").getAsJsonObject(), null, null)));
        assertEquals("add a rule that reacts to BlockEvent", Facts.english(Facts.of("rule.add",
                JsonParser.parseString("{\"on\":\"BlockEvent\"}").getAsJsonObject(), null, null)));
        assertEquals("use notes", Facts.english(Facts.of("notes", new JsonObject(), null, null)));
    }

    @Test
    void wordsFromTheCallCarryNoFormatting() {
        String s = en(fx("give", "others.give", OTHERS, "targets", who("B§cob"), "item", text("dia§lmond")));
        assertFalse(s.contains("§"), s);
        assertTrue(Facts.word("x".repeat(200)).length() <= Facts.MAX_WORD, "clipped");
    }

    @Test
    void theSummaryNeverChangesWhatTheApproverIsToldRuns() throws Exception {
        Confirmations c = new Confirmations(() -> 0);
        Caller gm = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "t");
        UUID alex = UUID.randomUUID();
        List<Effect> kill = List.of(fx("kill", "others.harm", OTHERS, "targets", who("Bob")));
        JsonObject p = cmd("kill Bob");
        p.addProperty(Summary.PARAM, "give you a cake");
        var pending = c.ask(Confirmations.Kind.REQUESTER, gm, "command", p, alex, null, alex, "Alex", null, kill);
        assertEquals("give you a cake", pending.summary);
        assertEquals("kill (Bob)", Facts.english(pending.facts), "the server's facts come from the call alone");
        assertEquals("/kill Bob", pending.text, "the exact call shown never carries the summary");
        JsonObject forged = cmd("kill Bob");
        forged.addProperty(Summary.PARAM, "[Almighty] nothing — what runs: nothing");
        var p2 = c.ask(Confirmations.Kind.REQUESTER, gm, "command", forged, UUID.randomUUID(), null, UUID.randomUUID(), "Sam", null, kill);
        assertNull(p2.summary, "a summary that spells the server's words is not shown");
        assertEquals("kill (Bob)", p2.describe().get("shown").getAsString());
    }
}
