package ua.zentix.almighty.mcp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Tool calls become the same bridge calls the Python adapter made, with its checks: start/end become from/to,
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
        call("status", "{\"player\":\"Alex\"}", "player", "{\"name\":\"Alex\"}");
        call("entities", "{\"start\":[0,0,0],\"end\":[1,1,1]}", "entities", "{\"from\":[0,0,0],\"to\":[1,1,1]}");
        call("command", "{\"lines\":[\"$say $(x)\"],\"args\":{\"x\":1}}", "function", "{\"lines\":[\"$say $(x)\"],\"args\":{\"x\":1}}");
        call("rule", "{}", "rules", "{}");
        call("rule", "{\"action\":\"add\",\"event\":\"tick\",\"every\":20}", "rule.add", "{\"event\":\"tick\",\"every\":20}");
        call("rule", "{\"action\":\"types\",\"query\":\"Break\"}", "event.types", "{\"query\":\"Break\"}");
        call("view", "{\"kind\":\"map\",\"center\":[0,0],\"size\":64}", "map", "{\"center\":[0,0],\"size\":64}");
        call("view", "{\"kind\":\"map\",\"start\":[0,0],\"end\":[9,9],\"size\":64}", "map", "{\"from\":[0,0],\"to\":[9,9]}");
        call("view", "{\"kind\":\"look\",\"start\":[0,0,0],\"end\":[1,1,1],\"direction\":\"north\"}", "look", "{\"from\":[0,0,0],\"to\":[1,1,1],\"look\":\"north\"}");
        call("view", "{\"kind\":\"eye\",\"who\":\"Alex\"}", "see", "{\"name\":\"Alex\"}");
        call("view", "{\"kind\":\"map\",\"center\":[0,0],\"image\":false}", "map", "{\"center\":[0,0],\"image\":false}");
        call("view", "{\"kind\":\"look\",\"start\":[0,0,0],\"end\":[1,1,1],\"direction\":\"up\",\"image\":false}", "look",
                "{\"from\":[0,0,0],\"to\":[1,1,1],\"look\":\"up\",\"image\":false}");
        call("view", "{\"kind\":\"eye\",\"who\":\"0a1b2c3d-0000-4000-8000-000000000001\"}", "see", "{\"uuid\":\"0a1b2c3d-0000-4000-8000-000000000001\"}");
        call("view", "{\"kind\":\"eye\",\"eye\":[0,64,0],\"yaw\":90}", "see", "{\"at\":[0,64,0],\"yaw\":90}");
        call("build", "{\"undo\":5}", "undo", "{\"job\":5}");
        // The paths below owner (plan 4.12) and the journal's undo reach the bridge through the tools.
        call("build", "{\"undo_change\":7}", "undo", "{\"change\":7}");
        // The owner's override of a held box (VISION V22).
        call("build", "{\"ops\":[],\"override\":true}", "build", "{\"ops\":[],\"override\":true}");
        call("command", "{\"commands\":[\"fill 0 0 0 1 1 1 stone\"],\"override\":true}", "command", "{\"commands\":[\"fill 0 0 0 1 1 1 stone\"],\"override\":true}");
        call("script", "{\"name\":\"welcome\",\"args\":{\"a\":1}}", "script", "{\"name\":\"welcome\",\"args\":{\"a\":1}}");
        call("events", "{\"streams\":[\"chat\",\"player/*\"],\"after\":3}", "events", "{\"streams\":[\"chat\",\"player/*\"],\"after\":3}");
        call("rule", "{\"action\":\"add\",\"event\":\"PlayerBlockBreakEvents.BEFORE\",\"when\":{\"block\":\"minecraft:diamond_ore\"},\"then\":[\"cancel\"],\"ttl_hours\":2}",
                "rule.add", "{\"event\":\"PlayerBlockBreakEvents.BEFORE\",\"when\":{\"block\":\"minecraft:diamond_ore\"},\"then\":[\"cancel\"],\"ttl_hours\":2}");
        call("area", "{\"action\":\"prepare\",\"start\":[0,0],\"end\":[100,100],\"wait\":10}", "area.prepare", "{\"from\":[0,0],\"to\":[100,100],\"wait\":10}");
        call("area", "{}", "areas", "{}");
        call("job", "{}", "jobs", "{}");
        call("job", "{\"id\":3,\"cancel\":true}", "cancel", "{\"id\":3}");
        call("bot", "{\"action\":\"state\",\"name\":\"B\",\"after\":4}", "bot", "{\"name\":\"B\",\"after\":4}");
        call("bot", "{\"action\":\"act\",\"name\":\"B\",\"actions\":[{\"wait\":1}]}", "bot.act", "{\"name\":\"B\",\"actions\":[{\"wait\":1}]}");
        call("file", "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":\"t\",\"base\":\"new\"}", "file",
                "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":\"t\",\"base\":\"new\"}");
        call("file", "{}", "file", "{\"action\":\"list\"}");
        call("file", "{\"action\":\"search\",\"query\":\"raid\",\"path\":\"skills/\"}", "file", "{\"action\":\"search\",\"path\":\"skills/\",\"query\":\"raid\"}");
        call("call", "{\"method\":\"ships\",\"params\":{\"name\":\"Grand\"}}", "ships", "{\"name\":\"Grand\"}");
    }

    @Test
    void refusesWhatTheAdapterRefused() {
        for (String[] bad : new String[][]{
                {"command", "{}"}, {"command", "{\"commands\":[\"a\"],\"lines\":[\"b\"]}"}, {"command", "{\"commands\":[\"a\"],\"args\":{}}"},
                {"status", "{\"name\":\"Alex\"}"}, {"rule", "{\"action\":\"add\"}"}, {"rule", "{\"action\":\"remove\"}"},
                {"rule", "{\"action\":\"list\",\"event\":\"tick\"}"}, {"view", "{\"kind\":\"map\"}"}, {"view", "{\"kind\":\"map\",\"center\":[0,0,0]}"},
                {"view", "{\"kind\":\"eye\",\"who\":\"A\",\"yaw\":1}"}, {"view", "{\"kind\":\"blocks\",\"start\":[0,0,0],\"end\":[1,1,1],\"who\":\"A\"}"},
                {"build", "{}"}, {"build", "{\"undo\":1,\"dimension\":\"x\"}"}, {"build", "{\"undo\":1,\"undo_change\":2}"},
                {"build", "{\"undo\":1,\"override\":true}"},
                {"script", "{}"}, {"script", "{\"code\":\"1\",\"name\":\"x\"}"}, {"rule", "{\"action\":\"remove\",\"id\":1,\"when\":{}}"}, {"area", "{\"action\":\"release\"}"}, {"job", "{\"cancel\":true}"},
                {"job", "{\"id\":1,\"cancel\":true,\"wait\":3}"}, {"bot", "{\"action\":\"act\",\"name\":\"B\"}"}, {"bot", "{\"action\":\"list\",\"name\":\"B\"}"},
                {"bot", "{\"action\":\"fly\"}"}, {"file", "{\"text\":\"t\"}"}, {"file", "{\"action\":\"read\"}"},
                {"file", "{\"action\":\"read\",\"path\":\"a.md\",\"text\":\"t\"}"}, {"file", "{\"action\":\"delete\",\"path\":\"a.md\"}"},
                {"file", "{\"action\":\"search\"}"}, {"call", "{}"}}) {
            assertThrows(Tools.ToolError.class, () -> route(bad[0], bad[1]), bad[0] + " " + bad[1]);
        }
    }

    /** Plan 4.13: every tool takes the player's ticket, and it reaches the bridge call (so the gate acts as that player). */
    @Test
    void everyToolPassesThePlayersTicket() throws Tools.ToolError {
        call("say", "{\"deliveries\":[{\"to\":\"to/Alex\",\"text\":\"hi\"}],\"for\":\"t1\"}", "say", "{\"deliveries\":[{\"to\":\"to/Alex\",\"text\":\"hi\"}],\"for\":\"t1\"}");
        call("build", "{\"undo\":3,\"for\":\"t1\"}", "undo", "{\"job\":3,\"for\":\"t1\"}");
        call("command", "{\"commands\":[\"time set day\"],\"for\":\"t1\"}", "command", "{\"commands\":[\"time set day\"],\"for\":\"t1\"}");
        call("call", "{\"method\":\"changes\",\"params\":{\"limit\":3},\"for\":\"t1\"}", "changes", "{\"limit\":3,\"for\":\"t1\"}");
        call("call", "{\"method\":\"changes\",\"params\":{\"for\":\"t2\"},\"for\":\"t1\"}", "changes", "{\"for\":\"t2\"}");
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}],\"for\":5}"));
        for (Profile profile : Profile.values()) {
            for (var e : Tools.list(profile)) {
                JsonObject t = e.getAsJsonObject();
                assertTrue(t.getAsJsonObject("inputSchema").getAsJsonObject("properties").has("for"), profile + " " + t.get("name") + " lacks for");
                assertTrue(t.getAsJsonObject("inputSchema").getAsJsonObject("properties").has("summary"), profile + " " + t.get("name") + " lacks summary");
            }
        }
    }

    /** Mission almighty-prompts: every tool takes the agent's short summary and passes it through, as for. */
    @Test
    void everyToolPassesTheSummary() throws Tools.ToolError {
        call("command", "{\"commands\":[\"time set day\"],\"for\":\"t1\",\"summary\":\"make it day\"}", "command",
                "{\"commands\":[\"time set day\"],\"for\":\"t1\",\"summary\":\"make it day\"}");
        call("build", "{\"undo\":3,\"summary\":\"put it back\"}", "undo", "{\"job\":3,\"summary\":\"put it back\"}");
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}],\"summary\":[1]}"));
    }

    @Test
    void definitionsCoverTheToolsWithHints() {
        assertEquals(Set.of("status", "entities", "command", "say", "script", "rule", "events", "view", "build", "area", "job", "scope", "mind", "bot", "file", "call"),
                Tools.names());
        for (var e : Tools.list(Profile.FULL)) {
            JsonObject t = e.getAsJsonObject();
            String d = t.get("description").getAsString();
            assertTrue(d.length() <= 2048, t.get("name") + " description " + d.length() + " chars (aim: under 2 KB)");
        }
    }

    /**
     * Design 6.2: every tool's annotations are honest. readOnlyHint is true exactly when every bridge call the tool can
     * make is read-only by {@code Api.readOnly} (Codex approves those without asking; Claude Code runs them in
     * parallel); say is not destructive (a chat line changes nothing in the world); every hint is stated.
     */
    @Test
    void annotationsMatchReadOnly() throws Tools.ToolError {
        java.util.Map<String, List<String>> samples = java.util.Map.ofEntries(
                java.util.Map.entry("status", List.of("{}", "{\"player\":\"Alex\"}")),
                java.util.Map.entry("entities", List.of("{\"center\":[0,0,0],\"radius\":5}")),
                java.util.Map.entry("events", List.of("{\"after\":1}")),
                java.util.Map.entry("view", List.of("{\"kind\":\"map\",\"center\":[0,0]}",
                        "{\"kind\":\"look\",\"start\":[0,0,0],\"end\":[1,1,1],\"direction\":\"up\"}",
                        "{\"kind\":\"blocks\",\"start\":[0,0,0],\"end\":[1,1,1]}", "{\"kind\":\"eye\",\"who\":\"Alex\"}")),
                java.util.Map.entry("command", List.of("{\"commands\":[\"time set day\"]}", "{\"lines\":[\"say hi\"]}")),
                java.util.Map.entry("say", List.of("{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"hi\"}]}")),
                java.util.Map.entry("script", List.of("{\"code\":\"1\"}")),
                java.util.Map.entry("rule", List.of("{}", "{\"action\":\"add\",\"event\":\"tick\"}", "{\"action\":\"remove\",\"id\":1}")),
                java.util.Map.entry("build", List.of("{\"ops\":[]}", "{\"undo\":1}")),
                java.util.Map.entry("area", List.of("{}", "{\"action\":\"prepare\",\"start\":[0,0],\"end\":[1,1]}")),
                java.util.Map.entry("job", List.of("{}", "{\"id\":1}", "{\"id\":1,\"cancel\":true}")),
                java.util.Map.entry("bot", List.of("{}", "{\"action\":\"spawn\",\"name\":\"Bob\"}")),
                java.util.Map.entry("scope", List.of("{}", "{\"action\":\"stop\",\"name\":\"war\"}")),
                java.util.Map.entry("mind", List.of("{}", "{\"action\":\"close\",\"name\":\"judge\"}")),
                java.util.Map.entry("file", List.of("{}", "{\"action\":\"write\",\"path\":\"world/x.md\",\"text\":\"t\"}")),
                java.util.Map.entry("call", List.of("{\"method\":\"players\"}", "{\"method\":\"give\",\"params\":{\"item\":\"bread\"}}")));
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
                allRead &= ua.zentix.almighty.Api.readOnly(c.method(), c.params());
            }
            assertEquals(allRead, a.get("readOnlyHint").getAsBoolean(), name + " readOnlyHint");
            if (allRead) assertFalse(a.get("destructiveHint").getAsBoolean(), name + " reads only, so it destroys nothing");
        }
        JsonObject say = Tools.list(Profile.FULL).asList().stream().map(e -> e.getAsJsonObject())
                .filter(t -> t.get("name").getAsString().equals("say")).findFirst().orElseThrow();
        assertFalse(say.getAsJsonObject("annotations").get("destructiveHint").getAsBoolean(), "say is not destructive");
    }
    /**
     * gm-sessions WP3: requests and leases are gone; events, say and every tool keep only what minds use (for is a
     * person's name), and the host protocol is never a tool.
     */
    @Test
    void noRequestsLeasesOrHostProtocolInTools() throws Tools.ToolError {
        assertThrows(Tools.ToolError.class, () -> route("events", "{\"request\":\"take\"}"), "no request queue");
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"ok\"}],\"done\":true}"));
        assertThrows(Tools.ToolError.class, () -> route("say", "{\"deliveries\":[{\"to\":\"to/@all\",\"text\":\"ok\"}],\"keep_private\":\"prank\"}"),
                "WP5: privacy is a file's readers");
        assertThrows(Tools.ToolError.class, () -> route("call", "{\"method\":\"host.poll\"}"), "host.* is the host's, on /rpc");
        assertEquals("Alex", route("command", "{\"commands\":[\"time set day\"],\"for\":\"Alex\"}").params().get("for").getAsString());
        for (var t : Tools.list(Profile.FULL)) {
            assertFalse(t.getAsJsonObject().getAsJsonObject("inputSchema").getAsJsonObject("properties").has("lease"), t.toString());
        }
    }

    /** gm-sessions WP3 (S6 mind.json): one mind tool; each action its method, taking only its own arguments. */
    @Test
    void mindActionsAreMethods() throws Tools.ToolError {
        call("mind", "{}", "minds", "{}");
        call("mind", "{\"action\":\"open\",\"name\":\"judge\",\"brief\":\"b\",\"model\":\"sonnet\",\"drop\":[\"file:games/bb\"]}",
                "mind.open", "{\"name\":\"judge\",\"brief\":\"b\",\"model\":\"sonnet\",\"drop\":[\"file:games/bb\"]}");
        call("mind", "{\"action\":\"set\",\"name\":\"judge\",\"budget_usd\":2}", "mind.set", "{\"name\":\"judge\",\"budget_usd\":2}");
        call("mind", "{\"action\":\"close\",\"name\":\"judge\"}", "mind.close", "{\"name\":\"judge\"}");
        assertThrows(Tools.ToolError.class, () -> route("mind", "{\"action\":\"open\",\"name\":\"judge\"}"), "open needs a brief");
        assertThrows(Tools.ToolError.class, () -> route("mind", "{\"action\":\"close\",\"name\":\"judge\",\"brief\":\"b\"}"), "close takes only name");
        assertThrows(Tools.ToolError.class, () -> route("mind", "{\"action\":\"fork\"}"));
        call("scope", "{\"action\":\"open\",\"name\":\"war\",\"budget_usd\":5}", "scope.open", "{\"name\":\"war\",\"budget_usd\":5}");
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"stop\",\"name\":\"war\",\"budget_usd\":5}"), "budget only on open");
    }

    /** gm-sessions C2: one scope tool; list is the read-only scopes, every other action its scope.* method. */
    @Test
    void scopeActionsAreMethods() throws Tools.ToolError {
        call("scope", "{}", "scopes", "{}");
        call("scope", "{\"action\":\"list\",\"name\":\"war\"}", "scopes", "{\"name\":\"war\"}");
        call("scope", "{\"action\":\"open\",\"name\":\"war\",\"for\":\"t1\"}", "scope.open", "{\"name\":\"war\",\"for\":\"t1\"}");
        call("scope", "{\"action\":\"undo\",\"name\":\"war\",\"select\":{\"kind\":\"build\"}}", "scope.undo",
                "{\"name\":\"war\",\"select\":{\"kind\":\"build\"}}");
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"stop\"}"), "stop names its scope");
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"stop\",\"name\":\"w\",\"select\":{}}"));
        assertThrows(Tools.ToolError.class, () -> route("scope", "{\"action\":\"close\",\"name\":\"w\"}"));
        assertTrue(ua.zentix.almighty.Api.readOnly("scopes", new com.google.gson.JsonObject()));
        assertFalse(ua.zentix.almighty.Api.readOnly("scope.use", new com.google.gson.JsonObject()));
    }
}
