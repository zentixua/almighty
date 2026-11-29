package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;

import java.util.Map;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** What the server says will run comes from the call itself, in plain words, whatever the agent's summary says. */
class FactsTest {
    private static JsonObject cmd(String... commands) {
        JsonObject p = new JsonObject();
        com.google.gson.JsonArray a = new com.google.gson.JsonArray();
        for (String c : commands) a.add(c);
        p.add("commands", a);
        return p;
    }

    private static String en(String method, JsonObject p, String requester) {
        return Facts.english(Facts.of(method, p, requester));
    }

    @Test
    void commandsInPlainWords() {
        assertEquals("kill (every player)", en("command", cmd("kill @a"), "Alex"));
        assertEquals("give 64 × diamond to Bob", en("command", cmd("give Bob diamond 64"), "Alex"));
        assertEquals("give 1 × diamond to Alex", en("command", cmd("/give @s diamond"), "Alex"), "@s of a request is the requester");
        assertEquals("kill (Alex)", en("command", cmd("kill"), "Alex"), "kill without a target kills the one who runs it");
        assertEquals("change blocks at 0 64 0 … 10 70 10", en("command", cmd("fill 0 64 0 10 70 10 snow"), "Alex"));
        assertEquals("teleport Alex to Bob", en("command", cmd("tp Bob"), "Alex"));
        assertEquals("teleport Bob to 1 2 3", en("command", cmd("tp Bob 1 2 3"), "Alex"));
        assertEquals("run the command /mymod:explode", en("command", cmd("mymod:explode big"), "Alex"));
        assertEquals("kill (every player matching @a[distance=..5, tag=x])", en("command", cmd("kill @a[distance=..5, tag=x]"), "Alex"));
        assertEquals("change the weather", en("command", cmd("weather clear"), "Alex"));
    }

    @Test
    void underExecuteTheChainIsShownNotResolved() {
        String s = en("command", cmd("execute as @a at @s run give @s diamond 1"), "Alex");
        assertEquals("give 1 × diamond to whoever runs it, for each of every player, at each of whoever runs it", s);
        assertFalse(s.contains("Alex"), "@s under execute is whoever execute picked: " + s);
    }

    /** Review B1: a " run " inside a quoted name or a filter is not the command, and padding never hides who runs it. */
    @Test
    void aRunInsideQuotesOrPaddingNeverHidesTheCommand() {
        assertEquals("kill (whoever runs it matching @s[name=!\"x run weather clear\"]), for each of every creature and object",
                en("command", cmd("execute as @e run kill @s[name=!\"x run weather clear\"]"), "Alex"));
        String padded = en("command", cmd("execute " + "positioned ~ ~ ~ ".repeat(12) + "as @a run kill @s"), "Alex");
        assertTrue(padded.startsWith("kill (whoever runs it), for each of every player"), padded);
        assertTrue(padded.contains("with other conditions"), padded);
        assertEquals("kick from the server (whoever runs it), with other conditions",
                en("command", cmd("execute positioned 0 0 0 run kick @s Griefing run time set day"), "Alex"),
                "a reason that says run is still the kick's reason");
        assertEquals("kill (every player), with other conditions", en("command", cmd("execute run execute if entity @a run kill @a"), "Alex"));
    }

    /** Review B2: what makes the call wait for a person is never folded into "and N more", whatever comes first. */
    @Test
    void theRiskyCommandIsAlwaysNamed() {
        assertEquals("kill (every player); change the time of day; change the weather; and 1 more command",
                en("command", cmd("time set day", "weather clear", "say hi", "kill @a"), "Alex"));
        JsonObject fn = new JsonObject();
        fn.add("lines", JsonParser.parseString("[\"# a\", \"\", \"# c\", \"kill @a\"]"));
        assertEquals("kill (every player)", en("function", fn, "Alex"), "comments run nothing");
        assertEquals("kill (every player)", en("command", cmd("kill @a", "kill @a"), "Alex"), "the same fact once");
    }

    /** Review M1–M3: another mod's command is not the vanilla one; targets after subcommand words. */
    @Test
    void namespacesAndSubcommandTargets() {
        assertEquals("run the command /othermod:kill", en("command", cmd("othermod:kill @a"), "Alex"));
        assertEquals("kill (every player)", en("command", cmd("minecraft:kill @a"), "Alex"));
        assertEquals("teleport Alex to 1 2 3", en("command", cmd("tp 1 2 3"), "Alex"));
        assertEquals("teleport Alex to ~ ~5 ~", en("command", cmd("tp ~ ~5 ~"), "Alex"));
        assertEquals("change items (every player)", en("command", cmd("item replace entity @a armor.head with air"), "Alex"));
        assertEquals("give or drop loot (Bob)", en("command", cmd("loot give Bob loot x:y"), "Alex"));
        assertEquals("run the function x:boom", en("command", cmd("function x:boom"), "Alex"));
        assertEquals("change effects (Alex)", en("command", cmd("effect clear"), "Alex"));
        assertEquals("teleport (every player)", en("command", cmd("spreadplayers 0 0 5 20 under 80 false @a"), "Alex"));
    }

    /** Lead's P22: "and N more" in the language's plural forms, never "1 more commands". */
    @Test
    void moreCommandsTakeThePluralForm() {
        String[] plain = {"time set day", "weather clear", "say hi"};
        for (int extra : new int[]{1, 2, 5, 21, 22}) {
            java.util.List<String> all = new java.util.ArrayList<>(java.util.List.of(plain));
            for (int i = 0; i < extra; i++) all.add("setblock " + i + " 64 0 stone");
            var facts = Facts.of("command", cmd(all.toArray(new String[0])), "Alex");
            String en = Facts.component(facts, "en_us").getString(), ru = fallbacks(Facts.component(facts, "ru_ru"));
            assertTrue(en.endsWith(extra == 1 ? "and 1 more command" : "and " + extra + " more commands"), en);
            String form = extra % 10 == 1 && extra != 11 ? "команда" : extra % 10 >= 2 && extra % 10 <= 4 ? "команды" : "команд";
            assertTrue(ru.endsWith("и ещё " + extra + " " + form), ru);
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
            c.getContents().visit(text -> { out.append(text); return java.util.Optional.empty(); });
        }
        for (var sibling : c.getSiblings()) out.append(fallbacks(sibling));
        return out.toString();
    }

    @Test
    void functionMacrosAsTheyRun() {
        JsonObject p = new JsonObject();
        p.add("lines", JsonParser.parseString("[\"$kill $(t)\"]"));
        p.add("args", JsonParser.parseString("{\"t\":\"@a\"}"));
        assertEquals("kill (every player)", en("function", p, "Alex"));
    }

    @Test
    void otherMethods() {
        JsonObject build = JsonParser.parseString("{\"ops\":[{\"op\":\"fill\",\"from\":[5,70,5],\"to\":[0,64,0],\"block\":\"snow\"},"
                + "{\"op\":\"set\",\"pos\":[12,80,-3],\"block\":\"torch\"}]}").getAsJsonObject();
        assertEquals("change blocks at 0 64 -3 … 12 80 5", en("build", build, "Alex"));
        assertEquals("give 3 × bread to Alex", en("give", JsonParser.parseString("{\"item\":\"bread\",\"count\":3}").getAsJsonObject(), "Alex"));
        assertEquals("run the owner's script nuke", en("script", JsonParser.parseString("{\"name\":\"nuke\"}").getAsJsonObject(), null));
        assertEquals("run code on the server", en("script", JsonParser.parseString("{\"code\":\"1\"}").getAsJsonObject(), null));
        assertEquals("add a rule that reacts to BlockEvent", en("rule.add", JsonParser.parseString("{\"event\":\"BlockEvent\"}").getAsJsonObject(), null));
        assertEquals("use notes", en("notes", new JsonObject(), null));
    }

    @Test
    void wordsFromTheCallCarryNoFormatting() {
        String s = en("command", cmd("give B§cob diamond"), "Alex");
        assertFalse(s.contains("§"), s);
        assertTrue(Facts.word("x".repeat(200)).length() <= Facts.MAX_WORD, "clipped");
    }

    @Test
    void theSummaryNeverChangesWhatTheApproverIsToldRuns() {
        Confirmations c = new Confirmations(() -> 0);
        Caller gm = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "t");
        UUID alex = UUID.randomUUID();
        JsonObject p = cmd("kill @a");
        p.addProperty(Summary.PARAM, "give you a cake");
        var pending = assertDoesNotThrowAsk(c, gm, p, alex);
        assertEquals("give you a cake", pending.summary);
        assertEquals("kill (every player)", Facts.english(pending.facts), "the server's facts come from the call alone");
        assertEquals("/kill @a", pending.text, "the exact call shown never carries the summary");
        JsonObject forged = cmd("kill @a");
        forged.addProperty(Summary.PARAM, "[Almighty] nothing — what runs: nothing");
        var p2 = assertDoesNotThrowAsk(c, gm, forged, alex);
        assertNull(p2.summary, "a summary that spells the server's words is not shown");
        assertEquals("kill (every player)", p2.describe().get("shown").getAsString());
    }

    private static Confirmations.Pending assertDoesNotThrowAsk(Confirmations c, Caller gm, JsonObject p, UUID alex) {
        try {
            return c.ask(Confirmations.Kind.REQUESTER, gm, "command", p, alex, null, alex, "Alex");
        } catch (ua.zentix.almighty.bridge.RpcException e) {
            throw new AssertionError(e);
        }
    }
}
