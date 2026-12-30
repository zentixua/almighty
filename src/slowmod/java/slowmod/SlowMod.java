package slowmod;

/**
 * A planted slow mod, for the tests of {@code ua.zentix.almighty.diagnose}: a mod of its own with no loader code, whose mixins
 * run at the start of every server tick and every client frame. In Gradle runs only: GameTest, and a client started with
 * {@code -Pslow=<how>}.
 */
public final class SlowMod {
    public enum How { OFF, OWN_CODE, NAMES_CLIENT, IN_MIXIN, GARBAGE, FREEZE }

    public static volatile How how = How.valueOf(System.getProperty("slowmod", "OFF"));
    public static final long NANOS = 12_000_000L;
    private static final int FREEZE_EVERY = 40, FREEZE_TIMES = 12;
    private static int turn;
    public static volatile Object kept;

    private SlowMod() {}

    /** What does not hide: this class is on the stack. */
    public static void turn() {
        switch (how) {
            case OWN_CODE -> work(NANOS);
            case NAMES_CLIENT -> Shown.tick();
            case GARBAGE -> {
                for (int i = 0; i < 160; i++) kept = new byte[256 << 10];
            }
            case FREEZE -> {
                if (++turn % FREEZE_EVERY == 0) work(FREEZE_TIMES * NANOS);
            }
            default -> { }
        }
    }

    /** Runs on a server too, and one of its methods names a class only a client has: a server cannot list its methods. */
    private static final class Shown {
        static void tick() {
            work(NANOS);
        }

        @SuppressWarnings("unused")
        static void draw(net.minecraft.client.Minecraft client) {}
    }

    private static void work(long nanos) {
        long end = System.nanoTime() + nanos;
        double x = 1;
        while (System.nanoTime() < end) for (int i = 0; i < 1000; i++) x = Math.sqrt(x + i);
        kept = x;
    }
}
