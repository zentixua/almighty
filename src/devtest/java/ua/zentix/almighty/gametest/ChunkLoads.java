package ua.zentix.almighty.gametest;

import java.util.Arrays;

import static ua.zentix.almighty.gametest.GmGameTests.check;

/**
 * Sees a chunk loaded synchronously inside the walking engine or a bot's tick: such a load runs its event under the call
 * that asked for the chunk, so the caller is on the stack. A dead bot's respawn is vanilla's and loads the spawn as any
 * player's does: not counted.
 */
final class ChunkLoads {
    private static boolean listening;
    private static int engine, bot;
    private static String stack = "";

    private ChunkLoads() {}

    static void reset() {
        if (!listening) {
            listening = true;
            //? if neoforge {
            net.neoforged.neoforge.common.NeoForge.EVENT_BUS.addListener((net.neoforged.neoforge.event.level.ChunkEvent.Load e) -> loaded());
            //?} else
            /*net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> loaded());*/
        }
        engine = bot = 0;
    }

    private static void loaded() {
        StackTraceElement[] frames = Thread.currentThread().getStackTrace();
        boolean inEngine = false, inBot = false;
        for (StackTraceElement e : frames) {
            String type = e.getClassName();
            if (type.endsWith(".PlayerList") && e.getMethodName().equals("respawn")) return;
            inEngine |= type.startsWith("ua.zentix.almighty.engine.") || type.endsWith(".bot.Walk");
            inBot |= type.endsWith(".bot.Bot") && e.getMethodName().equals("tick");
        }
        if (inEngine) engine++;
        if (inBot) bot++;
        if (inEngine || inBot) stack = Arrays.toString(frames);
    }

    static int inEngine() {
        return engine;
    }

    static void none() {
        check(engine == 0 && bot == 0, "a chunk was loaded inside a bot's walk: " + stack);
    }
}
