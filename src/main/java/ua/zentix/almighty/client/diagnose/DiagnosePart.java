package ua.zentix.almighty.client.diagnose;

import net.minecraft.CrashReport;
import net.minecraft.client.Minecraft;
import ua.zentix.almighty.client.program.BoxPart;
import ua.zentix.almighty.diagnose.Profile;

import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionStage;

/**
 * The box's {@code diagnose}: {@code profile(seconds)}, what slows this client down and which mod ({@link Profile}), and
 * {@code system()}, what it runs on. Both answer later and hold no frame up; nothing here changes the game, writes a file
 * that stays or sends anything but the answer.
 */
public final class DiagnosePart implements BoxPart {
    private static final double SECONDS = 10;
    /** What works on the answer under way, or null. */
    private volatile Thread worker;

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
            case "profile" -> {
                double seconds = args.isEmpty() ? SECONDS : args.getFirst() instanceof Number n ? n.doubleValue() : Double.NaN;
                Profile.checkSeconds(seconds);
                yield later(() -> Profile.record(Profile.CLIENT, seconds));
            }
            case "system" -> later(() -> system(Minecraft.getInstance()));
            default -> throw new IllegalArgumentException("diagnose has profile(seconds) and system(), no " + op);
        };
    }

    /**
     * Both answers take up to a second of work besides the time asked for: a thread of the part's own, and one question at a
     * time, or a program that never waits would pile them up.
     */
    private <T> CompletionStage<T> later(Callable<T> work) {
        if (worker != null) throw new IllegalStateException("diagnose answers one question at a time: await the first");
        CompletableFuture<T> answer = new CompletableFuture<>();
        Thread t = new Thread(() -> {
            T value = null;
            Throwable failed = null;
            try {
                value = work.call();
            } catch (Throwable e) {
                failed = e;
            }
            // First: the program may ask again as soon as it has this answer.
            worker = null;
            if (failed == null) answer.complete(value);
            else answer.completeExceptionally(failed);
        }, "almighty-diagnose");
        t.setDaemon(true);
        worker = t;
        t.start();
        return answer;
    }

    /**
     * The system section of the game's own crash report: Java, its memory and flags, processor, graphics cards and the one in
     * use, settings of the picture. The hardware is asked here (it takes up to a second), the game on its own thread.
     */
    private static String system(Minecraft game) throws Exception {
        CrashReport report = new CrashReport("Almighty: what the game runs on", new Throwable());
        if (Thread.interrupted()) throw new InterruptedException();
        CompletableFuture.runAsync(() -> Minecraft.fillReport(game, game.getLanguageManager(), game.getLaunchedVersion(), game.options, report), game).get();
        return withoutHome(report.getSystemReport().toLineSeparatedString(), System.getProperty("user.home", ""));
    }

    /** A launch flag may hold a path, and the home folder's name is often the person's own. */
    static String withoutHome(String text, String home) {
        return home.length() < 2 ? text : text.replace(home, "~").replace(home.replace('\\', '/'), "~");
    }

    @Override
    public void close() {
        Thread t = worker;
        if (t != null) t.interrupt();
    }
}
