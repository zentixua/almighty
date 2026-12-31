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
import static org.junit.jupiter.api.Assertions.assertTrue;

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

    /** The 20 M band is Sable's, declared by its compat module: without the mod nothing is refused there. */
    /** The server-thread parse is bounded first, on the bridge thread: past the call's line caps nothing is parsed. */
    @Test
    void oversizedCallsAreRefusedBeforeTheParse() {
        com.google.gson.JsonArray many = new com.google.gson.JsonArray();
        for (int i = 0; i <= ua.zentix.almighty.act.CommandRunner.MAX_COMMANDS; i++) many.add("say hi");
        JsonObject p = new JsonObject();
        p.add("commands", many);
        assertEquals(400, assertThrows(RpcException.class, () -> DenyList.check("command", p)).status());
        JsonObject f = new JsonObject();
        com.google.gson.JsonArray lines = new com.google.gson.JsonArray();
        for (int i = 0; i <= ua.zentix.almighty.act.CommandRunner.MAX_LINES; i++) lines.add("say hi");
        f.add("lines", lines);
        assertEquals(400, assertThrows(RpcException.class, () -> DenyList.check("function", f)).status());
    }

    @Test
    void noPlotsWithoutSable() {
        UnsafeRegions.set(java.util.List.of());
        assertNull(DenyList.reason("area.prepare", json("{\"from\":[20000000,0],\"to\":[20000010,10]}")));
        assertNull(DenyList.reason("bot.spawn", json("{\"name\":\"b\",\"pos\":[0,64,-20000000]}")));
    }

    private static JsonObject json(String s) {
        return JsonParser.parseString(s).getAsJsonObject();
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
            // Groovy's own thread starters, an explicit this, and imports that hide a name.
            "Thread.startDaemon { gm.command('say hi') }", "Thread.startVirtualThread { }", "this.sleep(1000)",
            "import static java.lang.Thread.sleep as nap\nnap(1000)", "import java.util.concurrent.Executors as E\nE.newCachedThreadPool()",
            "import java.lang.Thread as T\nnew T({ }).start()",
            // 06.12 session B2: file IO on the server thread runs past any deadline (region and NBT reads froze the world 27 s).
            "NbtIo.readCompressed(path, acc)", "def f = new File('x'); f.text", "Files.readAllBytes(p)", "java.nio.file.Files.list(dir)",
            "new RegionFile(a, b, c, true)", "path.toFile()", "import java.nio.file.Files as F\nF.size(p)", "Paths.get('world')",
            "server.getWorldPath(LevelResource.ROOT).resolve('region/r.0.0.mca').bytes", "p.eachLine { println it }",
            "import java.io.File as F\nnew F('x').text"})
    void deniedScripts(String code) {
        assertNotNull(DenyList.script(code), code);
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "level.getChunkNow(0, 0)", "gm.command('say hi')", "1 + 2", "player.sleeping", "state.registered = true",
            "list.collect { it * 2 }",
            // Read from the parse, so words that only name a call are not refused.
            "// never Thread.sleep(5) here\n1", "gm.command('say do not getChunk(0,0)')", "def note = 'System.exit(0)'; note",
            "/* new Thread() */ 2", "entity.sleep(pos)", "mob.navigation.createPath(pos, 1)", "gm.command('say Files are fine')"})
    void allowedScripts(String code) {
        assertNull(DenyList.script(code), code);
    }

    /**
     * The thread rule (hard-limits proposal): a script call's own code runs on its own thread, so blocking work is the
     * owner's there (the engine is the code kind): sleep, files, processes, private futures. Inside gm.sync it runs on
     * the server thread and is refused as in a rule.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "Thread.sleep(50)", "sleep(10)", "lock.wait()", "Files.readAllBytes(p)", "new File('notes.txt').text", "p.eachLine { println it }",
            "import java.nio.file.Files\nFiles.size(p)", "new ProcessBuilder('ls').start().waitFor()", "'ls'.execute().text",
            "Runtime.getRuntime().exec('ls')", "CompletableFuture.supplyAsync { 1 }.get()", "import static java.lang.Thread.sleep\nsleep(5)"})
    void blockingWorkOffTheServerThread(String code) {
        assertNull(DenyList.reason("script", json("{\"code\":" + new com.google.gson.JsonPrimitive(code) + "}")), code);
        String inSync = "gm.sync { server -> " + code.replace("import java.nio.file.Files\n", "").replace("import static java.lang.Thread.sleep\n", "") + " }";
        assertNotNull(DenyList.reason("script", json("{\"code\":" + new com.google.gson.JsonPrimitive(inSync) + "}")), inSync);
        assertNotNull(DenyList.script(code), "a rule's script: " + code);
    }

    /** What the game calls later or what races the world is refused for a script call's own code too. */
    @ParameterizedTest
    @ValueSource(strings = {
            "TicketType.create('x', null)", "x.addTicket(t)", "new Thread({ -> }).start()", "Thread.start { }", "new Timer()",
            "bus.addListener(x)", "System.exit(0)", "Runtime.getRuntime().halt(1)",
            "Executors.newFixedThreadPool(2).submit { }"})
    void refusedOnEveryThread(String code) {
        assertNotNull(DenyList.reason("script", json("{\"code\":" + new com.google.gson.JsonPrimitive(code) + "}")), code);
    }

    /**
     * Review of #728: a script call with a gm.sync block anywhere keeps the server thread's rules throughout, since a
     * helper, an alias, a static import or a pointer to sync carries blocking work into the block where the parse
     * cannot follow it.
     */
    @ParameterizedTest
    @ValueSource(strings = {
            "def nap = { Thread.sleep(5000) }; gm.sync { s -> nap() }", "def read() { new File('x').text }; gm.sync { s -> read() }",
            "def b = { new File('x').text }; gm.sync(b)", "def p = gm.&sync; p { s -> Thread.sleep(5) }",
            "import java.nio.file.Files as F\ngm.sync { s -> F.write(p, b) }", "import java.io.File as Fl\ngm.sync { s -> new Fl('x').text }",
            "import static java.nio.file.Files.readString\ngm.sync { s -> readString(p) }"})
    void blockingWorkReachingASyncBlock(String code) {
        assertNotNull(DenyList.reason("script", json("{\"code\":" + new com.google.gson.JsonPrimitive(code) + "}")), code);
    }

    /** A path that reads like a region file is not judged by its name: where it is written is ({@code LiveRegionsTest}). */
    @ParameterizedTest
    @ValueSource(strings = {
            "new File('copy/region/r.0.0.mca').bytes", "Files.list(copy.resolve('entities/'))", "new RegionFile(a, b, c, true)",
            "gm.call('view', [what: 'entities'])", "gm.command('say see region/r.0.0.mca')"})
    void aRegionFilesNameIsNoReason(String code) {
        assertNull(DenyList.reason("script", json("{\"code\":" + new com.google.gson.JsonPrimitive(code) + "}")), code);
    }

    /** The refusal names the way: tickets name forceload add, exit names the restart wrapper, a process names a script call. */
    @Test
    void refusalsNameTheWay() {
        assertTrue(DenyList.script("level.setChunkForced(0, 0, true)").contains("forceload add"));
        assertTrue(DenyList.script("System.exit(0)").contains("gm.command('stop')"));
        assertTrue(DenyList.script("'ls'.execute()").contains("script call"), "Groovy's String.execute is a process: " + DenyList.script("'ls'.execute()"));
    }

    /**
     * What the bridge thread decides without a server; commands, function lines and a bot's typed commands are read on
     * vanilla's parse on the server thread (GmSafetyGameTests.denyListReadsTheParse, deniedAndAllowedCommands).
     */
    @Test
    void bridgeCalls() {
        assertNotNull(DenyList.reason("script", json("{\"code\":\"gm.sync { Thread.sleep(5) }\"}")));
        assertNotNull(DenyList.reason("rule.add", json("{\"event\":\"x\",\"then\":[{\"if\":{},\"then\":[{\"script\":\"level.getChunk(0,0)\"}]}]}")));
        assertNull(DenyList.reason("rule.add", json("{\"event\":\"x\"}")), "rule without a script");
        assertNotNull(DenyList.reason("build", json("{\"ops\":[{\"fill\":[[20480000,0,0],[20480001,1,1]],\"block\":\"stone\"}]}")));
        assertNull(DenyList.reason("build", json("{\"ops\":[{\"fill\":[[0,0,0],[1,1,1]],\"block\":\"stone\"}]}")));
        assertNotNull(DenyList.reason("area.prepare", json("{\"from\":[20000000,0],\"to\":[20000010,10]}")));
        assertNotNull(DenyList.reason("bot.spawn", json("{\"name\":\"b\",\"pos\":[0,64,-20000000]}")));
        assertNull(DenyList.reason("bot.spawn", json("{\"name\":\"b\",\"pos\":[0,64,0]}")));
        assertNull(DenyList.reason("status", new JsonObject()));
        RpcException e = assertThrows(RpcException.class, () -> DenyList.check("script", json("{\"code\":\"System.exit(0)\"}")));
        assertEquals(403, e.status());
        assertEquals("denied", e.code());
    }

    /** Only the exact stop line reaches the restart wrapper (reload lines are read on the parse: GmSafetyGameTests). */
    @Test
    void plainStopLines() {
        org.junit.jupiter.api.Assertions.assertTrue(DenyList.plainStop("stop") && DenyList.plainStop("/stop"));
        for (String c : new String[]{" /STOP ", "STOP", " stop", "stop ", "$stop", "//stop", "\u0001stop"}) {
            org.junit.jupiter.api.Assertions.assertFalse(DenyList.plainStop(c), "only the exact line reaches the wrapper: " + c);
        }
    }
}
