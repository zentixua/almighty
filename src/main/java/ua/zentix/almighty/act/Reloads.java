package ua.zentix.almighty.act;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import com.mojang.brigadier.context.CommandContextBuilder;
import com.mojang.brigadier.context.ParsedCommandNode;
import com.mojang.brigadier.tree.LiteralCommandNode;
import com.mojang.logging.LogUtils;
import net.minecraft.commands.CommandSourceStack;
import net.minecraft.server.MinecraftServer;
import org.slf4j.Logger;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/**
 * The GM's {@code reload} and {@code datapack enable|disable} (E6.2, layer 1 datapacks; hard rule 1, no stalls).
 * Vanilla's commands reload every datapack on the server thread and wait there for the whole reload
 * ({@code MinecraftServer.reloadResources} ends in {@code managedBlock} when called on that thread): 0.45–2.5 s without
 * mods, 9 s once on a modpack (spike Q2). Here the same vanilla reload is started from this class's own thread, so the
 * tick waits only for the server-side steps vanilla itself schedules on it (67–426 ms measured). Runs are one at a
 * time and coalesced: whatever arrives while one runs shares the next reload; a reload waits while the lag guard is on
 * (at most {@link #LAG_WAIT_MS}). Each run ends in a {@code reload} feed event: applied in how many ms, which packs.
 *
 * <p>Prior art: vanilla's own reload, only started off the server thread; neither loader offers a reload that does not
 * hold the tick. Rules survive a reload (they hang on the loader's bus, which a reload leaves alone).
 */
public final class Reloads {
    private static final Logger LOG = LogUtils.getLogger();
    /** The longest a reload waits for the lag guard to clear before it runs anyway. */
    static final long LAG_WAIT_MS = 120_000;

    /** One asked change: a pack to enable or disable, or null for a plain reload. */
    public record Change(String pack, boolean enable) {}

    private final MinecraftServer server;
    private final BooleanSupplier lagging;
    private final Consumer<JsonObject> done;
    private final ExecutorService worker = Executors.newSingleThreadExecutor(r -> {
        Thread t = new Thread(r, "Almighty reload");
        t.setDaemon(true);
        return t;
    });
    private final Object lock = new Object();
    private List<Change> next;
    private CompletableFuture<JsonObject> nextDone;

    public Reloads(MinecraftServer server, BooleanSupplier lagging, Consumer<JsonObject> done) {
        this.server = server;
        this.lagging = lagging;
        this.done = done;
    }

    /**
     * The change a command asks for when it is {@code reload} or {@code datapack enable|disable <name>} itself (read from
     * vanilla's parse with its source, never behind {@code execute}); null for any other command. {@code Change(null,
     * …)}: a plain reload.
     */
    public static Change asked(MinecraftServer server, CommandSourceStack source, String command) {
        return asked(server.getCommands().getDispatcher(), source, command);
    }

    /** {@link #asked(MinecraftServer, CommandSourceStack, String)} on a given dispatcher (the deny list's read). */
    public static Change asked(com.mojang.brigadier.CommandDispatcher<CommandSourceStack> dispatcher, CommandSourceStack source, String command) {
        String text = ua.zentix.almighty.policy.CommandWalk.unslash(command);
        var parsed = dispatcher.parse(text, source);
        if (!parsed.getExceptions().isEmpty() || parsed.getReader().canRead()) return null;
        CommandContextBuilder<CommandSourceStack> c = parsed.getContext();
        if (c.getChild() != null) return null;
        List<String> literals = new ArrayList<>();
        for (ParsedCommandNode<CommandSourceStack> n : c.getNodes()) {
            if (n.getNode() instanceof LiteralCommandNode<CommandSourceStack> l) literals.add(l.getLiteral());
        }
        if (literals.equals(List.of("reload"))) return new Change(null, true);
        if (literals.size() >= 2 && literals.get(0).equals("datapack") && (literals.get(1).equals("enable") || literals.get(1).equals("disable"))
                && c.getArguments().get("name") != null && c.getArguments().get("name").getResult() instanceof String name) {
            // Vanilla's enable takes a position (first, last, before, after); the wrapper enables at the end (highest).
            return new Change(name, literals.get(1).equals("enable"));
        }
        return null;
    }

    /** Ask for a change; the future completes when the reload that carries it has been applied. */
    public CompletableFuture<JsonObject> request(Change change) {
        synchronized (lock) {
            if (next == null) {
                next = new ArrayList<>();
                nextDone = new CompletableFuture<>();
                worker.execute(this::run);
            }
            next.add(change);
            return nextDone;
        }
    }

    private void run() {
        long waitedUntil = System.currentTimeMillis() + LAG_WAIT_MS;
        while (lagging.getAsBoolean() && System.currentTimeMillis() < waitedUntil) {
            try {
                Thread.sleep(500);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                break;
            }
        }
        List<Change> changes;
        CompletableFuture<JsonObject> future;
        synchronized (lock) {
            changes = next;
            future = nextDone;
            next = null;
            nextDone = null;
        }
        JsonObject out = new JsonObject();
        JsonArray errors = new JsonArray();
        try {
            // The pack list is read and chosen on the server thread (a pack folder may have appeared since).
            List<String> ids = server.submit(() -> {
                var repo = server.getPackRepository();
                repo.reload();
                List<String> selected = new ArrayList<>(repo.getSelectedIds());
                for (Change c : changes) {
                    if (c.pack() == null) continue;
                    if (c.enable()) {
                        if (repo.getPack(c.pack()) == null) errors.add("no pack " + c.pack());
                        else if (!selected.contains(c.pack())) selected.add(c.pack());
                    } else if (!selected.remove(c.pack())) {
                        errors.add(c.pack() + " is not enabled");
                    }
                }
                return selected;
            }).get(60, TimeUnit.SECONDS);
            long t0 = System.nanoTime();
            // Off the server thread: vanilla does not wait for the whole reload on the tick.
            server.reloadResources(ids).get(5, TimeUnit.MINUTES);
            long ms = (System.nanoTime() - t0) / 1_000_000;
            out.addProperty("ok", true);
            out.addProperty("applied_ms", ms);
            JsonArray packs = new JsonArray();
            ids.forEach(packs::add);
            out.add("packs", packs);
            if (!errors.isEmpty()) out.add("errors", errors);
            LOG.info("Almighty: reload applied in {} ms ({} changes)", ms, changes.size());
        } catch (Exception e) {
            Throwable cause = e instanceof java.util.concurrent.ExecutionException && e.getCause() != null ? e.getCause() : e;
            out.addProperty("ok", false);
            out.addProperty("error", cause.getClass().getSimpleName() + ": " + cause.getMessage());
            LOG.warn("Almighty: reload failed: {}", cause.toString());
        }
        done.accept(out);
        future.complete(out);
    }

    /** At server stop: the worker thread ends (a reload under way finishes with the server or fails). */
    public void stop() {
        worker.shutdownNow();
    }
}
