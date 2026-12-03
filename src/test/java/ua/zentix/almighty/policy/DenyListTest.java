package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.world.UnsafeRegions;
import ua.zentix.almighty.bridge.RpcException;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

/** One case per deny-list entry (AGENTS.md "Test invariants"), plus the near misses that must stay allowed. */
class DenyListTest {
    /** Sable's plots as compat/sable declares them (SablePlots.REGION; that package is not on every node). */
    static final UnsafeRegions.Region PLOTS = new UnsafeRegions.Region("Sable ship plots", 20_000_000, "build", "bot", "command");

    @BeforeEach
    void sableInstalled() {
        UnsafeRegions.set(java.util.List.of(PLOTS));
    }

    @AfterEach
    void noMods() {
        UnsafeRegions.set(java.util.List.of());
    }

    /** E2.9: the 20 M band is Sable's, declared by its compat module: without the mod nothing is refused there. */
    @Test
    void noPlotsWithoutSable() {
        UnsafeRegions.set(java.util.List.of());
        assertNull(DenyList.command("tp @s 20000000 64 0"));
        assertNull(DenyList.reason("area.prepare", json("{\"from\":[20000000,0],\"to\":[20000010,10]}")));
        assertNull(DenyList.reason("bot.spawn", json("{\"name\":\"b\",\"pos\":[0,64,-20000000]}")));
    }

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "stop", "/stop", "save-off", "save-all flush", "SAVE-ALL FLUSH", "forceload add 0 0",
            "tick rate 101", "tick rate 1000.5", "gamerule randomTickSpeed 2147483647", "gamerule minecraft:random_tick_speed 101",
            "execute run gamerule maxCommandChainLength 2147483647", "gamerule max_command_fork_count 99999999",
            "gamerule max_command_sequence_length 2147483647", "gamerule minecraft:max_command_forks 99999999",
            "execute as @a run stop", "execute positioned 0 0 0 run forceload add 0 0",
            "tp @s 20000000 64 0", "teleport Bob 0 64 -20480000", "fill 20000000 0 0 20000010 5 10 stone",
            "clone 0 0 0 1 1 1 20480000 0 0", "setblock 0 0 20000001 stone", "place feature tree 20000000 70 0",
            "spreadplayers 20000000 0 1 10 false @a", "forceload query 20000000 0",
            "almighty revoke gm", "almighty agent add sneaky", "/almighty reload",
            "execute run almighty agent remove gm", "gm hello", "execute as Owner run gm op me", "return run stop",
            // E6.2: behind execute vanilla's reload would hold the tick; alone it runs off the tick (act/Reloads).
            "execute as @p run reload", "execute run datapack enable \"file/x\"", "return run datapack disable \"file/x\""})
    void deniedCommands(String command) {
        assertNotNull(DenyList.command(command), command);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "stopsound @a", "reloadx", "save-all", "save-on", "forceload remove 0 0", "forceload query 0 0",
            "tick rate 100", "tick rate 20", "gamerule randomTickSpeed 30", "gamerule randomTickSpeed", "gamerule keepInventory true", "gamerule max_command_forks 65536", "tick freeze", "tp @s 19999999 64 0", "say stop the server",
            "give @s stone 20000000", "time set 20000000", "execute as @a run say hi",
            "say don't run stop", "tellraw @a \"run reload now\"",
            "datapack list"})
    void allowedCommands(String command) {
        assertNull(DenyList.command(command), command);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "TicketType.create('x', null)", "level.chunkSource.addRegionTicket(t, pos, 0, 0)", "x.addTicket(t)",
            "level.setChunkForced(0, 0, true)", "x.forceChunk(1)",
            "level.getChunk(0, 0)", "level.getChunkAt(pos)",
            "new Thread({ -> }).start()", "Thread.start { }", "Executors.newFixedThreadPool(2)", "new Timer()",
            "CompletableFuture.runAsync { }", "server.execute { }", "server.submit({ })", "pool.schedule(r)",
            "NeoForge.EVENT_BUS.post(e)", "bus.addListener(x)", "bus.register(this)",
            "Thread.sleep(1000)", "sleep(100)", "lock.wait()",
            "System.exit(0)", "Runtime.getRuntime().exec('ls')", "Runtime.getRuntime().halt(1)", "new ProcessBuilder('sh')",
            // E2.9 review: Groovy's own thread starters, an explicit this, and imports that hide a name.
            "Thread.startDaemon { gm.command('say hi') }", "Thread.startVirtualThread { }", "this.sleep(1000)",
            "import static java.lang.Thread.sleep as nap\nnap(1000)", "import java.util.concurrent.Executors as E\nE.newCachedThreadPool()",
            "import java.lang.Thread as T\nnew T({ }).start()"})
    void deniedScripts(String code) {
        assertNotNull(DenyList.script(code), code);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "level.getChunkNow(0, 0)", "gm.command('say hi')", "1 + 2", "player.sleeping", "state.registered = true",
            "list.collect { it * 2 }",
            // E2.9: read from the parse, so words that only name a call are not refused.
            "// never Thread.sleep(5) here\n1", "gm.command('say do not getChunk(0,0)')", "def note = 'System.exit(0)'; note",
            "/* new Thread() */ 2", "entity.sleep(pos)"})
    void allowedScripts(String code) {
        assertNull(DenyList.script(code), code);
    }

    @Test
    void bridgeCalls() {
        assertNotNull(DenyList.reason("command", json("{\"commands\":[\"say hi\",\"stop\"]}")), "any command in the list");
        assertNotNull(DenyList.reason("command", json("{\"commands\":\"save-off\"}")), "a single string");
        assertNotNull(DenyList.reason("function", json("{\"lines\":[\"$tick rate $(r)\"],\"args\":{\"r\":500}}")), "macro expanded");
        assertNull(DenyList.reason("function", json("{\"lines\":[\"$tick rate $(r)\"],\"args\":{\"r\":20}}")));
        assertNotNull(DenyList.reason("script", json("{\"code\":\"Thread.sleep(5)\"}")));
        assertNotNull(DenyList.reason("rule.add", json("{\"event\":\"x\",\"script\":\"level.getChunk(0,0)\"}")));
        assertNull(DenyList.reason("rule.add", json("{\"event\":\"x\"}")), "rule without a script");
        assertNotNull(DenyList.reason("build", json("{\"ops\":[{\"fill\":[[20480000,0,0],[20480001,1,1]],\"block\":\"stone\"}]}")));
        assertNull(DenyList.reason("build", json("{\"ops\":[{\"fill\":[[0,0,0],[1,1,1]],\"block\":\"stone\"}]}")));
        assertNotNull(DenyList.reason("area.prepare", json("{\"from\":[20000000,0],\"to\":[20000010,10]}")));
        assertNotNull(DenyList.reason("bot.spawn", json("{\"name\":\"b\",\"pos\":[0,64,-20000000]}")));
        assertNull(DenyList.reason("bot.spawn", json("{\"name\":\"b\",\"pos\":[0,64,0]}")));
        assertNotNull(DenyList.reason("bot.act", json("{\"name\":\"b\",\"actions\":[{\"chat\":\"/stop\"}]}")), "bot typing a command");
        assertNull(DenyList.reason("bot.act", json("{\"name\":\"b\",\"actions\":[{\"chat\":\"stop\"}]}")), "plain chat");
        assertNull(DenyList.reason("status", new JsonObject()));
        // E6.1: stop alone as a command call goes to the restart wrapper (decided by kind there); anywhere else it is refused.
        assertNull(DenyList.reason("command", json("{\"commands\":[\"stop\"]}")), "stop alone: the restart wrapper");
        assertNull(DenyList.reason("command", json("{\"commands\":[\"/stop\"]}")), "with its slash");
        for (String loose : new String[]{" /STOP ", "STOP", " stop", "stop ", "$stop", "//stop", "\u0001stop"}) {
            JsonObject p = new JsonObject();
            com.google.gson.JsonArray cs = new com.google.gson.JsonArray();
            cs.add(loose);
            p.add("commands", cs);
            assertNotNull(DenyList.reason("command", p), "only the exact line reaches the wrapper: " + loose);
        }
        assertNotNull(DenyList.reason("command", json("{\"commands\":[\"stop\",\"say bye\"]}")), "stop beside another line");
        assertNotNull(DenyList.reason("command", json("{\"commands\":[\"execute as @a run stop\"]}")), "under execute");
        assertNotNull(DenyList.reason("function", json("{\"lines\":[\"stop\"]}")), "a function line");
        RpcException e = assertThrows(RpcException.class, () -> DenyList.check("command", json("{\"commands\":[\"save-off\"]}")));
        assertEquals(403, e.status());
        assertEquals("denied", e.code());
    }

    /** E6.2: a function's reload would run vanilla's blocking way: refused with how to send it instead. */
    @org.junit.jupiter.api.Test
    void reloadInsideAFunctionIsRefused() {
        assertNotNull(DenyList.reason("function", json("{\"lines\": [\"say hi\", \"reload\"]}")));
        assertNotNull(DenyList.reason("function", json("{\"lines\": [\"datapack enable \\\"file/x\\\"\"]}")));
        // E6.2: on their own the server runs them off the tick; any other shape stays refused.
        for (String c : new String[]{"reload", "/reload", "datapack enable \\\"file/x\\\"", "datapack disable \\\"file/x\\\""}) {
            assertNull(DenyList.reason("command", json("{\"commands\": [\"" + c + "\"]}")), c);
        }
        assertNotNull(DenyList.reason("command", json("{\"commands\": [\" reload\"]}")), "a leading space");
        assertNotNull(DenyList.command("reload"), "a GM command not taken by the wrapper (a script's, a rule's that did not parse)");
        assertNotNull(DenyList.reason("bot.act", json("{\"name\": \"b\", \"actions\": [{\"chat\": \"/reload\"}]}")), "a bot's /reload runs vanilla's way");
    }
}
