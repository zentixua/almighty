package ua.zentix.almighty.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tool calls become the same bridge calls the Python adapter made, with its checks: a parameter keeps its name,
 * arguments a tool does not take are refused instead of silently ignored, and exactly-one-of rules hold.
 */
class ToolsTest {
    static Tools.Call route(String tool, String args) throws Tools.ToolError {
        return Tools.route(tool, JsonParser.parseString(args).getAsJsonObject());
    }

    static void call(String tool, String args, String method, String params) throws Tools.ToolError {
        Tools.Call c = route(tool, args);
        assertEquals(method, c.method(), tool + " " + args);
        assertEquals(JsonParser.parseString(params), c.params(), tool + " " + args);
    }

    @Test
    void routesLikeTheAdapter() throws Tools.ToolError {
        call("status", "{}", "status", "{}");
        call("status", "{\"player\":\"Alex\"}", "player", "{\"player\":\"Alex\"}");
        // An explicit null for reaches the bridge (a mind acting on its own, never bound to its person by default).
        call("status", "{\"for\":null}", "status", "{\"for\":null}");
        call("entities", "{\"from\":[0,0,0],\"to\":[1,1,1]}", "entities", "{\"from\":[0,0,0],\"to\":[1,1,1]}");
        call("command", "{\"lines\":[\"$say $(x)\"],\"args\":{\"x\":1}}", "function", "{\"lines\":[\"$say $(x)\"],\"args\":{\"x\":1}}");
        call("rule", "{}", "rules", "{}");
        call("rule", "{\"action\":\"add\",\"on\":\"tick\",\"every\":20}", "rule.add", "{\"on\":\"tick\",\"every\":20}");
        call("rule", "{\"action\":\"set\",\"name\":\"x\",\"when\":null,\"limit\":5}", "rule.set", "{\"name\":\"x\",\"when\":null,\"limit\":5}");
        call("rule", "{\"action\":\"types\",\"query\":\"Break\"}", "event.types", "{\"query\":\"Break\"}");
        call("view", "{\"kind\":\"map\",\"center\":[0,0],\"size\":64}", "map", "{\"center\":[0,0],\"size\":64}");
        call("view", "{\"kind\":\"map\",\"from\":[0,0],\"to\":[9,9],\"size\":128}", "map", "{\"from\":[0,0],\"to\":[9,9]}");
        call("view", "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"north\"}", "look", "{\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"north\"}");
        call("view", "{\"kind\":\"blocks\",\"from\":[0,0,0],\"to\":[1,1,1],\"contents\":true}", "blocks", "{\"from\":[0,0,0],\"to\":[1,1,1],\"contents\":true}");
        call("view", "{\"kind\":\"blocks\",\"from\":[0,0,0],\"with\":{\"template\":\"a:b\"}}", "blocks", "{\"from\":[0,0,0],\"with\":{\"template\":\"a:b\"}}");
        assertThrows(Tools.ToolError.class, () -> route("view", "{\"kind\":\"blocks\",\"from\":[0,0,0],\"with\":{\"from\":[5,0,0]}}"));
        assertThrows(Tools.ToolError.class, () -> route("view", "{\"kind\":\"map\",\"center\":[0,0],\"contents\":true}"));
        call("view", "{\"kind\":\"eye\",\"who\":\"Alex\"}", "see", "{\"who\":\"Alex\"}");
        call("view", "{\"kind\":\"map\",\"center\":[0,0],\"image\":false}", "map", "{\"center\":[0,0],\"image\":false}");
        call("view", "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\",\"image\":false}", "look",
                "{\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\",\"image\":false}");
        call("view", "{\"kind\":\"eye\",\"who\":\"0a1b2c3d-0000-4000-8000-000000000001\"}", "see", "{\"who\":\"0a1b2c3d-0000-4000-8000-000000000001\"}");
        call("view", "{\"kind\":\"eye\",\"eye\":[0,64,0],\"yaw\":90}", "see", "{\"eye\":[0,64,0],\"yaw\":90}");
        // Undo is by change alone: job numbers start again with every server start, and one change may hold many jobs.
        assertThrows(Tools.ToolError.class, () -> route("build", "{\"undo\":5}"));
        // The paths below owner and the journal's undo reach the bridge through the tools.
        call("build", "{\"undo_change\":7}", "undo", "{\"change\":7}");
        call("build", "{\"undo_history\":{\"from\":[0,1,2],\"to\":[3,4,5],\"since\":60,\"by\":\"@tnt\"},\"dimension\":\"the_end\"}",
                "undo", "{\"history\":{\"from\":[0,1,2],\"to\":[3,4,5],\"since\":60,\"by\":\"@tnt\",\"dimension\":\"the_end\"}}");
        // The owner's override of a held box.
        call("build", "{\"ops\":[],\"override\":true}", "build", "{\"ops\":[],\"override\":true}");
        call("command", "{\"commands\":[\"fill 0 0 0 1 1 1 stone\"],\"override\":true}", "command", "{\"commands\":[\"fill 0 0 0 1 1 1 stone\"],\"override\":true}");
        call("script", "{\"path\":\"skills/build/run.groovy\",\"version\":\"abcdef12\",\"args\":{\"a\":1}}", "script", "{\"path\":\"skills/build/run.groovy\",\"version\":\"abcdef12\",\"args\":{\"a\":1}}");
        call("script", "{\"name\":\"welcome\",\"args\":{\"a\":1}}", "script", "{\"name\":\"welcome\",\"args\":{\"a\":1}}");
        call("events", "{\"streams\":[\"chat\",\"player/*\"],\"after\":3}", "events", "{\"streams\":[\"chat\",\"player/*\"],\"after\":3}");
        call("rule", "{\"action\":\"add\",\"on\":\"PlayerBlockBreakEvents.BEFORE\",\"when\":{\"block\":\"minecraft:diamond_ore\"},\"then\":[\"cancel\"],\"ttl_hours\":2}",
                "rule.add", "{\"on\":\"PlayerBlockBreakEvents.BEFORE\",\"when\":{\"block\":\"minecraft:diamond_ore\"},\"then\":[\"cancel\"],\"ttl_hours\":2}");
        call("area", "{\"action\":\"prepare\",\"from\":[0,0],\"to\":[100,100],\"wait\":10}", "area.prepare", "{\"from\":[0,0],\"to\":[100,100],\"wait\":10}");
        call("area", "{}", "areas", "{}");
        call("job", "{}", "jobs", "{}");
        call("job", "{\"id\":3,\"cancel\":true}", "cancel", "{\"id\":3}");
        // It ends at once: a wait has nothing to wait for, and is no reason to refuse the stop.
        call("job", "{\"id\":3,\"cancel\":true,\"wait\":3}", "cancel", "{\"id\":3}");
        call("command", "{\"lines\":[\"say x\"],\"wait\":5}", "function", "{\"lines\":[\"say x\"],\"wait\":5}");
        call("bot", "{\"action\":\"state\",\"name\":\"B\",\"after\":4}", "bot", "{\"name\":\"B\",\"after\":4}");
        call("bot", "{\"action\":\"act\",\"name\":\"B\",\"actions\":[{\"wait\":1}]}", "bot.act", "{\"name\":\"B\",\"actions\":[{\"wait\":1}]}");
        call("file", "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":\"t\",\"base\":\"new\"}", "file",
                "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":\"t\",\"base\":\"new\"}");
        call("file", "{}", "file", "{\"action\":\"list\"}");
        call("file", "{\"action\":\"maps\",\"path\":\"media/cat.png\",\"wide\":4}", "picture", "{\"picture\":\"media/cat.png\",\"wide\":4}");
        call("file", "{\"action\":\"search\",\"query\":\"raid\",\"path\":\"skills/\"}", "file", "{\"action\":\"search\",\"path\":\"skills/\",\"query\":\"raid\"}");
        call("file", "{\"action\":\"search\",\"query\":\"stone\",\"path\":\"catalog/blocks\",\"offset\":40}", "file",
                "{\"action\":\"search\",\"path\":\"catalog/blocks\",\"query\":\"stone\",\"offset\":40}");
        // Game 08.12: a list's next_offset is taken back (it was refused as not a list's argument).
        call("file", "{\"action\":\"list\",\"path\":\"catalog/blocks\",\"offset\":40}", "file",
                "{\"action\":\"list\",\"path\":\"catalog/blocks\",\"offset\":40}");
    }

    /**
     * The levers only call reached keep a home on the 15 tools, each as its own method so the gate
     * checks that method's rights and friction: a resource pack, a player's role and a lift of a kind under file
     * paths.
     */
    @Test
    void leversOnceUnderCallHaveAHome() throws Tools.ToolError {
        call("file", "{\"action\":\"write\",\"path\":\"packs/sky\",\"text\":\"{\\\"files\\\":{\\\"pack.mcmeta\\\":\\\"{}\\\"},\\\"players\\\":\\\"all\\\"}\"}",
                "pack", "{\"name\":\"sky\",\"action\":\"add\",\"files\":{\"pack.mcmeta\":\"{}\"},\"players\":\"all\"}");
        call("file", "{\"action\":\"write\",\"path\":\"packs/sky\",\"text\":\"\"}", "pack", "{\"name\":\"sky\",\"action\":\"remove\"}");
        call("file", "{\"action\":\"list\",\"path\":\"packs/\"}", "pack", "{\"action\":\"list\"}");
        call("file", "{\"action\":\"write\",\"path\":\"packs/sky\",\"text\":\"{\\\"files\\\":{\\\"a.txt\\\":null},\\\"keep\\\":true}\"}",
                "pack", "{\"name\":\"sky\",\"action\":\"add\",\"files\":{\"a.txt\":null},\"keep\":true}");
        call("file", "{\"action\":\"read\",\"path\":\"packs/sky\"}", "pack", "{\"action\":\"read\",\"name\":\"sky\"}");
        call("file", "{\"action\":\"write\",\"path\":\"rights/roles/Petya\",\"text\":\"{\\\"role\\\":\\\"builder\\\",\\\"duration\\\":\\\"3h\\\"}\",\"for\":\"Artem\"}",
                "role", "{\"player\":\"Petya\",\"role\":\"builder\",\"duration\":\"3h\",\"for\":\"Artem\"}");
        call("file", "{\"action\":\"write\",\"path\":\"rights/roles/Petya\",\"text\":\"\"}", "role", "{\"player\":\"Petya\",\"role\":\"clear\"}");
        call("file", "{\"action\":\"write\",\"path\":\"rights/lifts/world.explosive\",\"text\":\"\"}", "grant", "{\"kind\":\"world.explosive\",\"role\":\"clear\"}");
        call("file", "{\"action\":\"read\",\"path\":\"rights/roles/Petya\"}", "rights", "{\"player\":\"Petya\"}");
        call("file", "{\"action\":\"list\",\"path\":\"rights/roles/\"}", "rights", "{\"given\":\"roles\"}");
        call("file", "{\"action\":\"read\",\"path\":\"rights/lifts/world.explosive\"}", "rights", "{\"given\":\"lifts\",\"kind\":\"world.explosive\"}");
        call("file", "{\"action\":\"write\",\"path\":\"rights/lifts/world.explosive\",\"text\":\"{\\\"role\\\":\\\"member\\\",\\\"until\\\":\\\"tonight\\\"}\"}",
                "grant", "{\"kind\":\"world.explosive\",\"role\":\"member\",\"until\":\"tonight\"}");
        call("file", "{\"action\":\"list\",\"path\":\"rights/asked/\"}", "asked", "{}");
        call("file", "{\"action\":\"read\",\"path\":\"rights/asked/ab12\"}", "asked", "{\"id\":\"ab12\"}");
        call("file", "{\"action\":\"write\",\"path\":\"rights/asked/ab12\",\"text\":\"\"}", "withdraw", "{\"id\":\"ab12\"}");
        call("file", "{\"action\":\"list\",\"path\":\"rights/refused\"}", "refused", "{}");
        for (String bad : List.of("{\"action\":\"write\",\"path\":\"rights/asked/ab12\",\"text\":\"yes\"}", "{\"action\":\"write\",\"path\":\"rights/refused/1\",\"text\":\"\"}",
                "{\"action\":\"write\",\"path\":\"packs/sky\",\"text\":\"[1]\"}",
                "{\"action\":\"write\",\"path\":\"packs/sky\",\"text\":\"{\\\"evil\\\":1}\"}",
                "{\"action\":\"write\",\"path\":\"rights/roles/a/b\",\"text\":\"\"}",
                "{\"action\":\"history\",\"path\":\"rights/roles/Petya\"}",
                "{\"action\":\"write\",\"path\":\"packs/sky\",\"text\":\"{}\",\"readers\":[\"all\"]}")) {
            assertThrows(Tools.ToolError.class, () -> route("file", bad), bad);
        }
        assertThrows(Tools.ToolError.class, () -> route("view", "{\"kind\":\"map\",\"center\":[0,0],\"url\":\"https://x\"}"));
        // An ordinary file under rights/ (the owner's table, grants) stays a file.
        assertEquals("file", route("file", "{\"action\":\"read\",\"path\":\"rights/grants/alex/bb.json\"}").method());
    }

    /** A program on clients: file on client/<name>, its text an object or that as text; script with on runs once there. */
    @Test
    void programsOnClientsAreFilesAndScripts() throws Tools.ToolError {
        String body = "\"players\":[\"Alex\"],\"code\":\"emit(1)\",\"data\":{\"a\":1}";
        call("file", "{\"action\":\"write\",\"path\":\"client/shop\",\"text\":{" + body + "}}", "client", "{\"action\":\"write\",\"name\":\"shop\"," + body + "}");
        call("file", "{\"action\":\"write\",\"path\":\"client/shop\",\"text\":\"{\\\"data\\\":{\\\"a\\\":2}}\"}", "client", "{\"action\":\"write\",\"name\":\"shop\",\"data\":{\"a\":2}}");
        call("file", "{\"action\":\"write\",\"path\":\"client/shop\",\"text\":\"\"}", "client", "{\"action\":\"remove\",\"name\":\"shop\"}");
        call("file", "{\"action\":\"list\",\"path\":\"client\"}", "client", "{\"action\":\"list\"}");
        for (String action : List.of("read", "history", "undo", "purge")) {
            call("file", "{\"action\":\"" + action + "\",\"path\":\"client/shop\"}", "client", "{\"action\":\"" + action + "\",\"name\":\"shop\"}");
        }
        call("script", "{\"on\":\"Alex\",\"code\":\"return 1\",\"wait\":40,\"for\":\"Alex\"}", "client.run", "{\"on\":\"Alex\",\"code\":\"return 1\",\"wait\":40,\"for\":\"Alex\"}");
        assertTrue(ua.zentix.almighty.policy.Methods.readOnly("client", route("file", "{\"action\":\"read\",\"path\":\"client/shop\"}").params()));
        assertFalse(ua.zentix.almighty.policy.Methods.readOnly("client", route("file", "{\"action\":\"undo\",\"path\":\"client/shop\"}").params()));
        for (String bad : List.of("{\"action\":\"append\",\"path\":\"client/shop\",\"text\":\"x\"}", "{\"action\":\"write\",\"path\":\"client/shop\",\"text\":[1]}",
                "{\"action\":\"write\",\"path\":\"client/shop\",\"text\":{\"script\":\"x\"}}", "{\"action\":\"read\",\"path\":\"client/\"}",
                "{\"action\":\"write\",\"path\":\"client/shop\",\"text\":{},\"readers\":[\"all\"]}", "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":{}}")) {
            assertThrows(Tools.ToolError.class, () -> route("file", bad), bad);
        }
        assertThrows(Tools.ToolError.class, () -> route("script", "{\"on\":\"Alex\"}"));
        assertThrows(Tools.ToolError.class, () -> route("script", "{\"on\":\"Alex\",\"code\":\"1\",\"timeout_s\":3}"));
    }

    /**
     * What a tool passes on under another name would be a second name for one thing (30.12: {@code start} in the tool, {@code from} in
     * {@code gm.call}). Every argument a tool shows is, for the method it reaches, a parameter of that name; but for the few that name
     * an act or a path instead of a parameter. And what a tool passes on, its method takes.
     */
    @Test
    void aParameterHasOneName() {
        Set<String> acts = Set.of("action", "kind", "cancel", "undo_change", "undo_history");
        java.util.Map<String, Set<String>> methods = java.util.Map.ofEntries(
                java.util.Map.entry("status", Set.of("status", "player")), java.util.Map.entry("entities", Set.of("entities")),
                java.util.Map.entry("command", Set.of("command", "function")), java.util.Map.entry("say", Set.of("say")),
                java.util.Map.entry("script", Set.of("script", "client.run")), java.util.Map.entry("rule", Set.of("rule.add", "rule.remove", "rules", "event.types")),
                java.util.Map.entry("events", Set.of("events")), java.util.Map.entry("view", Set.of("map", "look", "blocks", "see", "history")),
                java.util.Map.entry("build", Set.of("build", "undo")), java.util.Map.entry("area", Set.of("area.prepare", "area.release", "areas")),
                java.util.Map.entry("job", Set.of("job", "jobs", "cancel")), java.util.Map.entry("bot", Set.of("bot.spawn", "bot.act", "bot.remove", "bot", "bots")),
                java.util.Map.entry("scope", Set.of("scope.open", "scope.use", "scope.pause", "scope.resume", "scope.stop", "scope.undo", "scopes")),
                java.util.Map.entry("mind", Set.of("mind.open", "mind.set", "mind.close", "minds")), java.util.Map.entry("file", Set.of("file", "picture")));
        assertEquals(Tools.names(), methods.keySet());
        for (var e : Tools.list(Profile.FULL)) {
            JsonObject tool = e.getAsJsonObject();
            String name = tool.get("name").getAsString();
            Set<String> taken = new java.util.HashSet<>(ua.zentix.almighty.bridge.Args.EVERY);
            for (String m : methods.get(name)) taken.addAll(ua.zentix.almighty.policy.Methods.takes(m));
            for (String arg : tool.getAsJsonObject("inputSchema").getAsJsonObject("properties").keySet()) {
                assertTrue(acts.contains(arg) || taken.contains(arg), name + " calls something " + arg + " that " + methods.get(name) + " do not");
            }
        }
    }

    /** Some harnesses fill in every default of a schema: what asks for nothing refuses nothing, and goes no further. */
    @Test
    void aSchemasOwnDefaultsAreNoArguments() throws Tools.ToolError {
        String filled = "\"size\":128,\"properties\":true,\"image\":true,\"wait\":30";
        call("view", "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\"," + filled + "}", "look",
                "{\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\",\"image\":true,\"wait\":30}");
        call("view", "{\"kind\":\"map\",\"from\":[0,0],\"to\":[9,9]," + filled + "}", "map", "{\"from\":[0,0],\"to\":[9,9],\"image\":true,\"wait\":30}");
        assertThrows(Tools.ToolError.class, () -> route("view", "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\",\"size\":64}"));
        call("say", "{\"pass\":[\"d7\"]}", "say", "{\"pass\":[\"d7\"]}");
        assertThrows(Tools.ToolError.class, () -> route("say", "{}"));
    }

    /** Every refusal of an argument says what was given and what goes. */
    @Test
    void aRefusalNamesWhatTheToolTakes() {
        for (String[] c : new String[][]{
                {"view", "{\"kind\":\"blocks\",\"start\":[0,0,0]}", "view: does not take start; it takes kind, center, size, from, to, "},
                {"view", "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1]}", "view: missing parameter direction; given: kind, from, to; it takes kind, from, to, direction, image, dimension, wait"},
                {"view", "{\"kind\":\"blocks\",\"from\":[0,0,0],\"to\":[1,1,1],\"who\":\"A\"}", "view blocks: does not take who; it takes kind, from, to, properties, find, contents, with, dimension, wait"},
                {"build", "{\"undo_history\":{\"from\":[0,1,2],\"start\":1}}", "build undo_history: does not take start; it takes from, to, since, until, by"}}) {
            String said = assertThrows(Tools.ToolError.class, () -> route(c[0], c[1]), c[1]).getMessage();
            assertTrue(said.startsWith(c[2]), said);
        }
    }

    @Test
    void refusesWhatTheAdapterRefused() {
        for (String[] bad : new String[][]{
                {"command", "{}"}, {"command", "{\"commands\":[\"a\"],\"lines\":[\"b\"]}"}, {"command", "{\"commands\":[\"a\"],\"args\":{}}"},
                {"status", "{\"name\":\"Alex\"}"}, {"rule", "{\"action\":\"add\"}"}, {"rule", "{\"action\":\"remove\"}"},
                {"rule", "{\"action\":\"list\",\"on\":\"tick\"}"}, {"view", "{\"kind\":\"map\"}"}, {"view", "{\"kind\":\"map\",\"center\":[0,0,0]}"},
                {"view", "{\"kind\":\"eye\",\"who\":\"A\",\"yaw\":1}"}, {"view", "{\"kind\":\"blocks\",\"from\":[0,0,0],\"to\":[1,1,1],\"who\":\"A\"}"},
                {"build", "{}"}, {"build", "{\"undo_change\":1,\"dimension\":\"x\"}"}, {"build", "{\"ops\":[],\"undo_change\":2}"},
                {"build", "{\"undo_history\":{\"from\":[0,1,2],\"to\":[3,4,5]}}"}, {"build", "{\"undo_history\":{\"page\":\"1-2-3\"}}"},
                {"build", "{\"undo_change\":1,\"override\":true}"},
                {"script", "{}"}, {"script", "{\"code\":\"1\",\"name\":\"x\"}"}, {"script", "{\"code\":\"1\",\"path\":\"x.groovy\"}"}, {"script", "{\"path\":\"x.groovy\"}"},
                {"script", "{\"code\":\"1\",\"version\":\"abcdef12\"}"}, {"rule", "{\"action\":\"remove\",\"id\":1,\"when\":{}}"}, {"area", "{\"action\":\"release\"}"}, {"job", "{\"cancel\":true}"},
                {"bot", "{\"action\":\"act\",\"name\":\"B\"}"}, {"bot", "{\"action\":\"list\",\"name\":\"B\"}"},
                {"bot", "{\"action\":\"fly\"}"}, {"file", "{\"text\":\"t\"}"}, {"file", "{\"action\":\"read\"}"},
                {"file", "{\"action\":\"read\",\"path\":\"a.md\",\"text\":\"t\"}"}, {"file", "{\"action\":\"delete\",\"path\":\"a.md\"}"},
                {"file", "{\"action\":\"search\"}"}, {"view", "{\"kind\":\"web\",\"url\":\"https://x\"}"}}) {
            assertThrows(Tools.ToolError.class, () -> route(bad[0], bad[1]), bad[0] + " " + bad[1]);
        }
    }

    /** Plan 4.13: every tool takes the player's ticket, and it reaches the bridge call (so the gate acts as that player). */
    @Test
    void everyToolPassesThePlayersTicket() throws Tools.ToolError {
        call("say", "{\"deliveries\":[{\"to\":\"to/Alex\",\"text\":\"hi\"}],\"for\":\"t1\"}", "say", "{\"deliveries\":[{\"to\":\"to/Alex\",\"text\":\"hi\"}],\"for\":\"t1\"}");
        call("build", "{\"undo_change\":3,\"for\":\"t1\"}", "undo", "{\"change\":3,\"for\":\"t1\"}");
        call("command", "{\"commands\":[\"time set day\"],\"for\":\"t1\"}", "command", "{\"commands\":[\"time set day\"],\"for\":\"t1\"}");
        call("status", "{\"for\":\"t1\"}", "status", "{\"for\":\"t1\"}");
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}],\"for\":5}"));
        // S6: the tools with effects advertise for and summary; a read-only tool does not (a for given to one still passes).
        for (Profile profile : Profile.values()) {
            for (var e : Tools.list(profile)) {
                JsonObject t = e.getAsJsonObject();
                boolean effects = !Tools.readOnlyTool(t);
                assertEquals(effects, t.getAsJsonObject("inputSchema").getAsJsonObject("properties").has("for"), profile + " " + t.get("name") + " for");
                assertEquals(effects, t.getAsJsonObject("inputSchema").getAsJsonObject("properties").has("summary"), profile + " " + t.get("name") + " summary");
            }
        }
    }

    /**
     * Game 07.12: every tool, read-only ones too, takes {@code scope} (set by a mind's host for its subagents) and passes
     * it to the bridge call, where Dispatch resolves it; a scope that is not a path string is refused here.
     */
    @Test
    void everyToolTakesTheCallsScope() throws Tools.ToolError {
        for (Profile profile : Profile.values()) {
            for (var e : Tools.list(profile)) {
                JsonObject t = e.getAsJsonObject();
                assertTrue(t.getAsJsonObject("inputSchema").getAsJsonObject("properties").has("scope"), profile + " " + t.get("name"));
            }
        }
        call("command", "{\"commands\":[\"time set day\"],\"scope\":\"mind:judge/worker-ac857e89\"}", "command",
                "{\"commands\":[\"time set day\"],\"scope\":\"mind:judge/worker-ac857e89\"}");
        call("status", "{\"scope\":\"worker-ac857e89\"}", "status", "{\"scope\":\"worker-ac857e89\"}");
        call("scope", "{\"action\":\"list\",\"scope\":\"w\"}", "scopes", "{\"scope\":\"w\"}");
        assertThrows(Tools.ToolError.class, () -> route("status", "{\"scope\":5}"));
    }

    /** Mission almighty-prompts: every tool takes the agent's short summary and passes it through, as for. */
    @Test
    void everyToolPassesTheSummary() throws Tools.ToolError {
        call("command", "{\"commands\":[\"time set day\"],\"for\":\"t1\",\"summary\":\"make it day\"}", "command",
                "{\"commands\":[\"time set day\"],\"for\":\"t1\",\"summary\":\"make it day\"}");
        call("build", "{\"undo_change\":3,\"summary\":\"put it back\"}", "undo", "{\"change\":3,\"summary\":\"put it back\"}");
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}],\"summary\":[1]}"));
    }

    @Test
    void definitionsCoverTheToolsWithHints() {
        // The S6 surface, 15 tools; call is gone (what only it reached is on /rpc or has a home above).
        assertEquals(Set.of("status", "entities", "command", "say", "script", "rule", "events", "view", "build", "area", "job", "scope", "mind", "bot", "file"),
                Tools.names());
        for (var e : Tools.list(Profile.FULL)) {
            JsonObject t = e.getAsJsonObject();
            String d = t.get("description").getAsString();
            assertTrue(d.length() <= 2048, t.get("name") + " description " + d.length() + " chars (aim: under 2 KB)");
            // The one text every speaker has, a mind's subagents of any kind included.
            if (t.get("name").getAsString().equals("say")) {
                assertTrue(d.contains("all minds and their helpers are one game master") && d.contains("is in to/<name> (events)"), d);
            }
        }
    }

    /**
     * Every tool's annotations are honest. readOnlyHint is true exactly when every bridge call the tool can
     * make is read-only by {@code ua.zentix.almighty.policy.Methods.readOnly} (Codex approves those without asking; Claude Code runs them in
     * parallel); say is not destructive (a chat line changes nothing in the world); every hint is stated.
     */
    @Test
    void annotationsMatchReadOnly() throws Tools.ToolError {
        java.util.Map<String, List<String>> samples = java.util.Map.ofEntries(
                java.util.Map.entry("status", List.of("{}", "{\"player\":\"Alex\"}")),
                java.util.Map.entry("entities", List.of("{\"center\":[0,0,0],\"radius\":5}")),
                java.util.Map.entry("events", List.of("{\"after\":1}")),
                java.util.Map.entry("view", List.of("{\"kind\":\"map\",\"center\":[0,0]}",
                        "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\"}",
                        "{\"kind\":\"blocks\",\"from\":[0,0,0],\"to\":[1,1,1]}", "{\"kind\":\"eye\",\"who\":\"Alex\"}",
                        "{\"kind\":\"history\",\"from\":[0,0,0],\"to\":[1,1,1],\"since\":60}")),
                java.util.Map.entry("command", List.of("{\"commands\":[\"time set day\"]}", "{\"lines\":[\"say hi\"]}")),
                java.util.Map.entry("say", List.of("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}]}")),
                java.util.Map.entry("script", List.of("{\"code\":\"1\"}", "{\"on\":\"Alex\",\"code\":\"1\"}")),
                java.util.Map.entry("rule", List.of("{}", "{\"action\":\"add\",\"on\":\"tick\"}", "{\"action\":\"remove\",\"name\":\"x\"}")),
                java.util.Map.entry("build", List.of("{\"ops\":[]}", "{\"undo_change\":1}")),
                java.util.Map.entry("area", List.of("{}", "{\"action\":\"prepare\",\"from\":[0,0],\"to\":[1,1]}")),
                java.util.Map.entry("job", List.of("{}", "{\"id\":1}", "{\"id\":1,\"cancel\":true}")),
                java.util.Map.entry("bot", List.of("{}", "{\"action\":\"spawn\",\"name\":\"Bob\"}")),
                java.util.Map.entry("scope", List.of("{}", "{\"action\":\"stop\",\"name\":\"war\"}")),
                java.util.Map.entry("mind", List.of("{}", "{\"action\":\"close\",\"name\":\"judge\"}")),
                java.util.Map.entry("file", List.of("{}", "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":\"t\"}")));
        assertEquals(Tools.names(), samples.keySet(), "a sample for every tool");
        for (var e : Tools.list(Profile.FULL)) {
            JsonObject t = e.getAsJsonObject();
            String name = t.get("name").getAsString();
            JsonObject a = t.getAsJsonObject("annotations");
            for (String hint : List.of("readOnlyHint", "destructiveHint", "idempotentHint", "openWorldHint")) {
                assertTrue(a.has(hint), name + " states " + hint);
            }
            boolean allRead = true;
            for (String args : samples.get(name)) {
                Tools.Call c = route(name, args);
                allRead &= ua.zentix.almighty.policy.Methods.readOnly(c.method(), c.params());
            }
            assertEquals(allRead, a.get("readOnlyHint").getAsBoolean(), name + " readOnlyHint");
            if (allRead) assertFalse(a.get("destructiveHint").getAsBoolean(), name + " reads only, so it destroys nothing");
        }
        JsonObject say = Tools.list(Profile.FULL).asList().stream().map(e -> e.getAsJsonObject())
                .filter(t -> t.get("name").getAsString().equals("say")).findFirst().orElseThrow();
        assertFalse(say.getAsJsonObject("annotations").get("destructiveHint").getAsBoolean(), "say is not destructive");
    }

    /** view history: a box and since, or the next page of the answer before; its fields belong to no other kind. */
    @Test
    void viewHistoryRoutes() throws Tools.ToolError {
        Tools.Call c = route("view", "{\"kind\":\"history\",\"from\":[1,2,3],\"to\":[4,5,6],\"since\":3600,\"by\":\"@tnt\"}");
        assertEquals("history", c.method());
        assertEquals("{\"from\":[1,2,3],\"to\":[4,5,6],\"since\":3600,\"by\":\"@tnt\"}", c.params().toString());
        route("view", "{\"kind\":\"history\",\"from\":[1,2,3],\"to\":[4,5,6],\"page\":\"1-2-3\"}");
        for (String bad : List.of("{\"kind\":\"history\",\"from\":[1,2,3],\"to\":[4,5,6]}",
                "{\"kind\":\"history\",\"from\":[1,2,3],\"to\":[4,5,6],\"since\":5,\"page\":\"1-2-3\"}",
                "{\"kind\":\"history\",\"from\":[1,2,3],\"to\":[4,5,6],\"page\":\"1-2-3\",\"until\":5}",
                "{\"kind\":\"history\",\"from\":[1,2],\"to\":[4,5],\"since\":5}",
                "{\"kind\":\"history\",\"from\":[1,2,3],\"to\":[4,5,6],\"since\":5,\"image\":false}",
                "{\"kind\":\"map\",\"center\":[0,0],\"since\":5}")) {
            assertThrows(Tools.ToolError.class, () -> route("view", bad), bad);
        }
    }

    /**
     * Requests and leases are gone; events, say and every tool keep only what minds use (for is a
     * person's name), and the host protocol is never a tool.
     */
    @Test
    void noRequestsLeasesOrHostProtocolInTools() throws Tools.ToolError {
        assertThrows(Tools.ToolError.class, () -> route("events", "{\"request\":\"take\"}"), "no request queue");
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"ok\"}],\"done\":true}"));
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"ok\"}],\"keep_private\":\"prank\"}"),
                "privacy is a file's readers");
        assertThrows(Tools.ToolError.class, () -> route("call", "{\"method\":\"host.poll\"}"), "no call tool: host.* is the host's, on /rpc");
        for (String name : Tools.names()) assertFalse(name.startsWith("host"), name);
        assertEquals("Alex", route("command", "{\"commands\":[\"time set day\"],\"for\":\"Alex\"}").params().get("for").getAsString());
        for (var t : Tools.list(Profile.FULL)) {
            assertFalse(t.getAsJsonObject().getAsJsonObject("inputSchema").getAsJsonObject("properties").has("lease"), t.toString());
        }
    }

    /** One mind tool; each action its method, taking only its own arguments. */
    @Test
    void mindActionsAreMethods() throws Tools.ToolError {
        call("mind", "{}", "minds", "{}");
        call("mind", "{\"action\":\"open\",\"name\":\"judge\",\"brief\":\"b\",\"model\":\"sonnet\",\"drop\":[\"file:games/bb\"]}",
                "mind.open", "{\"name\":\"judge\",\"brief\":\"b\",\"model\":\"sonnet\",\"drop\":[\"file:games/bb\"]}");
        call("mind", "{\"action\":\"set\",\"name\":\"judge\",\"budget_usd\":2}", "mind.set", "{\"name\":\"judge\",\"budget_usd\":2}");
        call("mind", "{\"action\":\"open\",\"name\":\"judge\",\"brief\":\"b\",\"model\":\"opus\",\"effort\":\"medium\"}",
                "mind.open", "{\"name\":\"judge\",\"brief\":\"b\",\"model\":\"opus\",\"effort\":\"medium\"}");
        call("mind", "{\"action\":\"set\",\"name\":\"judge\",\"effort\":\"high\"}", "mind.set", "{\"name\":\"judge\",\"effort\":\"high\"}");
        call("mind", "{\"action\":\"close\",\"name\":\"judge\"}", "mind.close", "{\"name\":\"judge\"}");
        assertThrows(Tools.ToolError.class, () -> route("mind", "{\"action\":\"open\",\"name\":\"judge\"}"), "open needs a brief");
        assertThrows(Tools.ToolError.class, () -> route("mind", "{\"action\":\"close\",\"name\":\"judge\",\"brief\":\"b\"}"), "close takes only name");
        assertThrows(Tools.ToolError.class, () -> route("mind", "{\"action\":\"fork\"}"));
        call("scope", "{\"action\":\"open\",\"name\":\"war\",\"budget_usd\":5}", "scope.open", "{\"name\":\"war\",\"budget_usd\":5}");
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"stop\",\"name\":\"war\",\"budget_usd\":5}"), "budget only on open");
    }

    /** One scope tool; list is the read-only scopes, every other action its scope.* method. */
    @Test
    void scopeActionsAreMethods() throws Tools.ToolError {
        call("scope", "{}", "scopes", "{}");
        call("scope", "{\"action\":\"list\",\"name\":\"war\"}", "scopes", "{\"name\":\"war\"}");
        call("scope", "{\"action\":\"open\",\"name\":\"war\",\"for\":\"t1\"}", "scope.open", "{\"name\":\"war\",\"for\":\"t1\"}");
        call("scope", "{\"action\":\"undo\",\"name\":\"war\",\"select\":{\"since\":600}}", "scope.undo",
                "{\"name\":\"war\",\"select\":{\"since\":600}}");
        call("scope", "{\"action\":\"undo\",\"select\":{\"where\":{\"for\":\"Petya\"}}}", "scope.undo", "{\"select\":{\"where\":{\"for\":\"Petya\"}}}");
        call("scope", "{\"action\":\"list\",\"select\":{}}", "scopes", "{\"select\":{}}");
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"undo\"}"), "an undo says of what");
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"stop\"}"), "stop names its scope");
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"stop\",\"name\":\"w\",\"select\":{}}"));
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"close\",\"name\":\"w\"}"));
        assertTrue(ua.zentix.almighty.policy.Methods.readOnly("scopes", new com.google.gson.JsonObject()));
        assertFalse(ua.zentix.almighty.policy.Methods.readOnly("scope.use", new com.google.gson.JsonObject()));
    }

    /** Every parameter a tool's schema offers is one its route takes: an offered parameter is never refused as unknown. */
    @Test
    void everyOfferedParameterIsTaken() {
        for (var t : Tools.list(Profile.FULL)) {
            JsonObject tool = t.getAsJsonObject();
            String name = tool.get("name").getAsString();
            for (String p : tool.getAsJsonObject("inputSchema").getAsJsonObject("properties").keySet()) {
                JsonObject args = new JsonObject();
                args.addProperty(p, "x");
                try {
                    Tools.route(name, args);
                } catch (Tools.ToolError | RuntimeException e) {
                    // A wrong value ("x" for a number) may fail otherwise; only an unknown-parameter refusal counts.
                    // The tool-wide check (A.allow) says "<tool>: does not take"; an action taking only its own
                    // arguments ("rule list: does not take name") is a per-action rule, not an unknown parameter.
                    assertFalse(String.valueOf(e.getMessage()).startsWith(name + ": does not take"), name + " offers " + p + " but refuses it: " + e.getMessage());
                }
            }
        }
    }

    /**
     * Claude Code saves a result over 50,000 characters to a file and shows its start, unless the tool declares how long
     * its results may be: every tool that can answer longer does, for what it can answer, in both profiles.
     */
    @Test
    void toolsWithLongResultsDeclareTheirSize() throws Tools.ToolError {
        assertEquals("blocks", route("view", "{\"kind\":\"blocks\",\"from\":[0,0,0],\"to\":[1,1,1]}").method());
        assertTrue(ResultBudget.budget("blocks") > 50_000 && ResultBudget.budget("pack") > 50_000);
        for (Profile profile : Profile.values()) {
            for (var e : Tools.list(profile)) {
                JsonObject tool = e.getAsJsonObject();
                String name = tool.get("name").getAsString();
                Integer declared = tool.has("_meta") ? tool.getAsJsonObject("_meta").get("anthropic/maxResultSizeChars").getAsInt() : null;
                assertEquals(Tools.LONG_RESULTS.get(name), declared, name);
            }
        }
        // view answers with blocks, file with packs and files: with the summary line and the note about a cut, nothing they
        // send is longer than they say.
        JsonObject blocks = new JsonObject();
        blocks.addProperty("text", "\"\n".repeat(400_000));
        assertTrue(sent("blocks", blocks) <= Tools.LONG_RESULTS.get("view"));
        assertTrue(sent("pack", blocks) <= Tools.LONG_RESULTS.get("file"));
        JsonObject file = new JsonObject();
        file.addProperty("path", "notes/long.md");
        file.addProperty("version", "v1");
        file.addProperty("text", "\"\n".repeat(ua.zentix.almighty.documents.FileTree.PART_CHARS / 2));
        assertTrue(sent("file", file) <= Tools.LONG_RESULTS.get("file"));
        assertNull(ResultBudget.fit("file", file).note(), "a text of one part comes whole");
        for (int files : new int[] {3, 512}) {
            JsonObject inside = new JsonObject();
            for (int i = 0; i < files; i++) inside.addProperty("data/arena/function/" + "f".repeat(180) + i + ".mcfunction", "say \"hi\"\n".repeat(200_000 / files));
            JsonObject document = new JsonObject();
            document.add("files", inside);
            file.addProperty("path", "datapacks/arena");
            file.addProperty("text", document.toString());
            assertTrue(sent("file", file) <= Tools.LONG_RESULTS.get("file"));
        }
        // The client's own ceiling.
        Tools.LONG_RESULTS.values().forEach(chars -> assertTrue(chars > 50_000 && chars <= 500_000));
        // Every other budget stays under the size nobody has to declare.
        ResultBudget.BUDGETS.forEach((method, chars) -> assertTrue(chars <= 50_000 || Set.of("blocks", "pack", "client").contains(method), method));
    }

    /** How many characters a result goes out with, all its texts together. */
    private static int sent(String method, JsonObject result) {
        int chars = 0;
        for (var c : McpProtocol.content(method, result, true).getAsJsonArray("content")) chars += c.getAsJsonObject().get("text").getAsString().length();
        return chars;
    }

    /**
     * What an action or a view does not take is refused, never silently left out; a value that is its
     * schema's own default asks for nothing (some clients fill those in) and passes.
     */
    @Test
    void whatAnActionDoesNotTakeIsRefused() throws Tools.ToolError {
        for (List<String> bad : List.of(
                List.of("view", "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\",\"size\":64}"),
                List.of("view", "{\"kind\":\"map\",\"center\":[0,0],\"properties\":false}"),
                List.of("view", "{\"kind\":\"map\",\"from\":[0,0],\"to\":[9,9],\"size\":64}"),
                List.of("view", "{\"kind\":\"eye\",\"who\":\"Alex\",\"size\":64}"),
                List.of("area", "{\"action\":\"release\",\"id\":1,\"wait\":5}"),
                List.of("area", "{\"ttl_seconds\":60}"),
                List.of("bot", "{\"action\":\"spawn\",\"name\":\"Bob\",\"replace\":true}"),
                List.of("bot", "{\"action\":\"state\",\"name\":\"Bob\",\"wait\":5}"),
                List.of("job", "{\"id\":1,\"cancel\":true,\"detail\":true}"))) {
            Tools.ToolError e = assertThrows(Tools.ToolError.class, () -> route(bad.get(0), bad.get(1)), bad.get(1));
            assertTrue(e.getMessage().contains("does not take") || e.getMessage().contains("size goes with center"), e.getMessage());
        }
        call("view", "{\"kind\":\"look\",\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\",\"size\":128,\"properties\":true}", "look",
                "{\"from\":[0,0,0],\"to\":[1,1,1],\"direction\":\"up\"}");
        call("area", "{\"action\":\"release\",\"id\":1,\"wait\":0,\"ttl_seconds\":300}", "area.release", "{\"id\":1}");
        call("bot", "{\"wait\":30,\"replace\":false}", "bots", "{}");
    }

    /** The compact profile's act say without to reaches everyone online: a player's name can be all, @all cannot. */
    @Test
    void actSaysToEveryoneByDefault() throws Tools.ToolError {
        call("act", "{\"kind\":\"say\",\"text\":\"hi\"}", "say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}]}");
        call("act", "{\"kind\":\"say\",\"text\":\"hi\",\"to\":[\"Alex\"]}", "say", "{\"deliveries\":[{\"to\":\"to/Alex\",\"text\":\"hi\"}]}");
    }

    /** file edit: its fields go to the file method as given; a lever's path is written, not edited. */
    @Test
    void fileEditRoutes() throws Tools.ToolError {
        call("file", "{\"action\":\"edit\",\"path\":\"games/a.json\",\"set\":{\"x.y\":1}}", "file", "{\"action\":\"edit\",\"path\":\"games/a.json\",\"set\":{\"x.y\":1}}");
        call("file", "{\"action\":\"edit\",\"path\":\"notes/a.md\",\"old\":\"a\",\"text\":\"b\"}", "file", "{\"action\":\"edit\",\"path\":\"notes/a.md\",\"old\":\"a\",\"text\":\"b\"}");
        assertFalse(ua.zentix.almighty.policy.Methods.readOnly("file", JsonParser.parseString("{\"action\":\"edit\"}").getAsJsonObject()));
        for (String lever : List.of("client/shop", "packs/items", "rights/roles/Alex", "rights/lifts/tnt")) {
            assertThrows(Tools.ToolError.class, () -> route("file", "{\"action\":\"edit\",\"path\":\"" + lever + "\",\"set\":{\"a\":1}}"), lever);
        }
        assertThrows(Tools.ToolError.class, () -> route("file", "{\"action\":\"write\",\"path\":\"notes/a.md\",\"text\":\"b\",\"old\":\"a\"}"));
    }
}
