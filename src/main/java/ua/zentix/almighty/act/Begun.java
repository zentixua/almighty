package ua.zentix.almighty.act;

import net.minecraft.server.MinecraftServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.Dispatch;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Confirmations;
import ua.zentix.almighty.scope.Scopes;

import java.util.concurrent.Executor;

/**
 * How a call was begun: runs it again ({@link ua.zentix.almighty.bridge.Waits}) on such a thread, as its caller, in its
 * change and scope, by the approval it runs by. {@code landed}: it waited for its places already ({@link Landings}).
 */
public record Begun(Executor thread, Caller caller, Journal.Change change, Confirmations.Pending approved, String scope, boolean landed)
        implements Executor {
    private static final ThreadLocal<Boolean> LANDED = ThreadLocal.withInitial(() -> false);

    /** The call running on this thread. */
    public static Begun here(MinecraftServer server) {
        return new Begun(server.isSameThread() ? server : Mc.ioPool(), Dispatch.current(), Journal.current(), Confirmations.running(), Scopes.within(),
                LANDED.get());
    }

    Begun landing() {
        return new Begun(thread, caller, change, approved, scope, true);
    }

    @Override
    public void execute(Runnable again) {
        thread.execute(() -> {
            LANDED.set(landed);
            try {
                within(() -> {
                    again.run();
                    return null;
                });
            } finally {
                LANDED.remove();
            }
        });
    }

    /** Runs {@code work} on this thread as the call itself runs. */
    public <E extends Exception> void within(Dispatch.ThrowingSupplier<Void, E> work) throws E {
        Dispatch.as(caller, () -> Journal.with(change, () -> Confirmations.within(approved, () -> Scopes.within(scope, work))));
    }
}
