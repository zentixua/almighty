package ua.zentix.almighty.mind;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;

import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** The mind tool: "drop names ... file:&lt;path&gt;, so a secret can be kept from it structurally", whatever method the path is of. */
class DropsTest {
    private static final Caller GM = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "test"), MIND = GM.withMind("judge");

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    private static Map<String, Method> methods() {
        Map<String, Method> m = new HashMap<>();
        m.put("pack", a -> CompletableFuture.completedFuture(json("{\"packs\":[{\"name\":\"secret\"},{\"name\":\"open\"}],\"hosting\":\"none\"}")));
        m.put("client", a -> CompletableFuture.completedFuture(json("{\"programs\":[{\"name\":\"secret\"},{\"name\":\"open\"}]}")));
        for (String k : List.of("role", "grant", "status")) m.put(k, a -> CompletableFuture.completedFuture(json("{\"ok\":true}")));
        List<String> dropped = List.of("packs/secret", "client/secret", "rights/roles/bob", "rights/lifts/web");
        Drops.hold(m, (mind, path) -> mind.equals("judge") && dropped.contains(path));
        return m;
    }

    private static JsonElement call(Caller by, String method, String params) throws RpcException {
        return methods().get(method).call(new Args(json(params), by)).join();
    }

    @Test
    void whatAMindDroppedIsMissingBehindEveryMethod() throws Exception {
        Map<String, String> named = Map.of("pack", "{\"action\":\"read\",\"name\":\"secret\"}", "client", "{\"action\":\"read\",\"name\":\"Secret\"}",
                "role", "{\"player\":\"Bob\",\"role\":\"guest\"}", "grant", "{\"kind\":\"web\",\"role\":\"member\"}");
        for (var e : named.entrySet()) {
            assertEquals(404, assertThrows(RpcException.class, () -> call(MIND, e.getKey(), e.getValue()), e.getKey()).status());
            call(GM, e.getKey(), e.getValue());
        }
        call(MIND, "client", "{\"action\":\"read\",\"name\":\"open\"}");
        call(MIND, "status", "{}");
    }

    @Test
    void aListLeavesItOut() throws Exception {
        assertEquals("{\"packs\":[{\"name\":\"open\"}],\"hosting\":\"none\"}", sorted(call(MIND, "pack", "{\"action\":\"list\"}")));
        assertEquals("{\"programs\":[{\"name\":\"open\"}]}", call(MIND, "client", "{}").toString());
        assertEquals(2, call(GM, "client", "{}").getAsJsonObject().getAsJsonArray("programs").size(), "the agent itself dropped nothing");
    }

    private static String sorted(JsonElement e) {
        JsonObject o = new JsonObject();
        o.add("packs", e.getAsJsonObject().get("packs"));
        o.add("hosting", e.getAsJsonObject().get("hosting"));
        return o.toString();
    }

    @Test
    void aDropThatWouldHideNothingIsRefused() throws Exception {
        assertEquals(List.of("file:client/shop", "web"), MindMethods.drop(new Args(json("{\"drop\":[\"file:client/shop\",\"web\"]}"))));
        // Code would do any kind of effect unread.
        assertEquals(List.of("others.harm", "engine", "scripts.run", "packs.write", "mods"), MindMethods.drop(new Args(json("{\"drop\":[\"others.harm\"]}"))));
        assertThrows(RpcException.class, () -> MindMethods.drop(new Args(json("{\"drop\":[\"file:catalog/items\"]}"))));
        assertThrows(RpcException.class, () -> MindMethods.drop(new Args(json("{\"drop\":[\"file:catalog\"]}"))));
    }
}
