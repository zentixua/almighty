package ua.zentix.almighty.client.diagnose;

import net.minecraft.CrashReport;
import net.minecraft.client.Minecraft;
import ua.zentix.almighty.client.program.BoxPart;
import ua.zentix.almighty.diagnose.Profile;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * The box's {@code diagnose}: {@code profile(seconds)}, what slows this client down and which mod ({@link Profile}), and
 * {@code system()}, what it runs on. Both answer later and hold no frame up; nothing here changes the game, writes a file
 * that stays or sends anything but the answer.
 */
public final class DiagnosePart implements BoxPart {
    private static final double SECONDS = 10;
    /** The recording under way, or null: one at a time for a program. */
    private volatile Thread recording;

    @Override
    public String name() {
        return "diagnose";
    }

    @Override
    public String js() {
        return "";
    }

    @Override
    public Object call(String op, List<Object> args) {
        return switch (op) {
            case "profile" -> profile(args.isEmpty() ? SECONDS : args.getFirst() instanceof Number n ? n.doubleValue() : Double.NaN);
            case "system" -> system(Minecraft.getInstance());
            default -> throw new IllegalArgumentException("diagnose has profile(seconds) and system(), no " + op);
        };
    }

    /** Starting and reading the recorder each take up to a second: a thread of its own. */
    private CompletionStage<Map<String, Object>> profile(double seconds) {
        Profile.checkSeconds(seconds);
        if (recording != null) throw new IllegalStateException("this program records already: await the first profile");
        CompletableFuture<Map<String, Object>> answer = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            Map<String, Object> seen = null;
            Throwable failed = null;
            try {
                seen = Profile.record(Profile.CLIENT, seconds);
            } catch (Throwable e) {
                failed = e;
            }
            // First: the program may ask for the next one as soon as it has this answer.
            recording = null;
            if (failed == null) answer.complete(seen);
            else answer.completeExceptionally(failed);
        }, "Almighty profile");
        t.setDaemon(true);
        recording = t;
        t.start();
        return answer;
    }

    /**
     * The system section of the game's own crash report: Java, its memory and flags, processor, graphics cards and the one in
     * use, settings of the picture. The hardware is asked off the client thread (it takes up to a second), the game on it.
     */
    private static CompletionStage<String> system(Minecraft game) {
        return CompletableFuture.supplyAsync(() -> new CrashReport("Almighty: what the game runs on", new Throwable()))
                .thenApplyAsync(report -> {
                    Minecraft.fillReport(game, game.getLanguageManager(), game.getLaunchedVersion(), game.options, report);
                    return withoutHome(report.getSystemReport().toLineSeparatedString(), System.getProperty("user.home", ""));
                }, game);
    }

    /** A launch flag may hold a path, and the home folder's name is often the person's own. */
    static String withoutHome(String text, String home) {
        return home.length() < 2 ? text : text.replace(home, "~").replace(home.replace('\\', '/'), "~");
    }

    @Override
    public void close() {
        Thread t = recording;
        if (t != null) t.interrupt();
    }
}
