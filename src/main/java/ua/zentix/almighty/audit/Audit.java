package ua.zentix.almighty.audit;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Deque;
import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Predicate;

/**
 * Audit log: one JSON line per GM call with effects, and per refused call, in
 * {@code logs/almighty/audit-<date>.jsonl}: time, agent, address, method, parameters (clipped), outcome, status,
 * milliseconds, the requester's ticket and the job it started. Files older than {@code audit.days} are deleted.
 * Writing happens on its own thread (never the server thread); the last {@value #KEEP} entries stay in memory for
 * {@code /almighty log} and the {@code audit} method. Read-only calls that succeed are not logged (an agent's long
 * poll would flood the file).
 *
 * <p>Plan 4.9 named a log4j2 appender; a plain appending writer was chosen instead because configuring an appender
 * programmatically changes the server's global logging configuration, which other mods and panels also own.
 */
public final class Audit {
    static final int KEEP = 1000;
    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final Path dir;
    private final int days;
    private final Deque<JsonObject> recent = new ArrayDeque<>();
    private final AtomicLong dropped = new AtomicLong();
    private final AtomicLong seq = new AtomicLong();
    /** One line after another, at most this many waiting; no thread until there is one (a server that never starts leaks none). */
    private final ThreadPoolExecutor writer = new ThreadPoolExecutor(0, 1, 30, TimeUnit.SECONDS, new ArrayBlockingQueue<>(10_000), r -> {
        Thread t = new Thread(r, "almighty audit");
        t.setDaemon(true);
        return t;
    }, (line, full) -> dropped.incrementAndGet());
    /** The day written last. Writer thread. */
    private LocalDate day;
    /** The disk refused the last line: said once, not at every line. Writer thread. */
    private boolean refused;

    /** The day of each file: policy.toml {@code timezone}, else the machine's. */
    private volatile java.util.function.Supplier<ZoneId> zone = ZoneId::systemDefault;

    public void zone(java.util.function.Supplier<ZoneId> zone) {
        this.zone = zone;
    }

    /** {@code dir} null: memory only (tests). */
    public Audit(Path dir, int days) {
        this.dir = dir;
        this.days = days;
    }

    /**
     * Record a finished call; {@code readOnly}: a successful read is not recorded; {@code delivery}: the person's line the call
     * served ({@code d<seq>}), or null.
     */
    public void ended(Caller caller, String method, JsonObject params, String paramsText, JsonElement result, Throwable error,
                      long nanos, boolean readOnly, long change, String delivery) {
        if (readOnly && error == null) return;
        JsonObject e = entry(caller.name());
        if (caller.requester() != null) {
            e.addProperty("requester", caller.requester().toString());
            // Whoever reads or searches the file knows people by name.
            String name = ua.zentix.almighty.policy.Nodes.nameOf(caller.requester());
            if (name != null) e.addProperty("player", name);
        }
        // Whom a mind's call serves, where that is not the one it is recorded as (the weakest who bounds it).
        java.util.Set<java.util.UUID> askers = caller.askers();
        if (!askers.equals(caller.requester() == null ? java.util.Set.of() : java.util.Set.of(caller.requester()))) {
            JsonArray who = new JsonArray();
            askers.forEach(id -> who.add(id.toString()));
            e.add("askers", who);
        }
        e.addProperty("address", caller.address());
        e.addProperty("method", method);
        e.addProperty("params", paramsText);
        if (change > 0) e.addProperty("change", change);
        if (ua.zentix.almighty.platform.JsonFields.string(params, "for") instanceof String ticket) e.addProperty("ticket", ticket);
        if (caller.mind() != null) e.addProperty("mind", caller.mind());
        if (delivery != null) e.addProperty("delivery", delivery);
        if (error == null && gameRefused(method, result)) {
            // The call went through but the game itself refused every command: not "ok" in the owner's record.
            e.addProperty("outcome", "game_refused");
        } else if (error == null) {
            e.addProperty("outcome", "ok");
            if (result instanceof JsonObject o && o.has("kind") && o.get("id") instanceof com.google.gson.JsonPrimitive id && id.isNumber()) {
                e.addProperty("job", id.getAsLong());
            }
        } else if (error instanceof RpcException r) {
            e.addProperty("outcome", r.code());
            e.addProperty("status", r.status());
            e.addProperty("error", r.getMessage());
        } else {
            e.addProperty("outcome", "internal");
            e.addProperty("error", error.getClass().getSimpleName() + ": " + error.getMessage());
        }
        e.addProperty("ms", Math.round(nanos / 1e4) / 100.0);
        record(e);
    }

    /**
     * Whether a command or function call succeeded zero times: every command it reports has {@code ok: false} (a
     * function reports one object). A call with some commands done is not refused.
     */
    public static boolean gameRefused(String method, JsonElement result) {
        if (!method.equals("command") && !method.equals("function")) return false;
        if (result instanceof JsonObject o) return o.get("ok") instanceof com.google.gson.JsonPrimitive ok && ok.isBoolean() && !ok.getAsBoolean();
        if (!(result instanceof com.google.gson.JsonArray list) || list.isEmpty()) return false;
        for (JsonElement r : list) {
            if (!(r instanceof JsonObject o) || !(o.get("ok") instanceof com.google.gson.JsonPrimitive ok) || !ok.isBoolean() || ok.getAsBoolean()) return false;
        }
        return true;
    }

    /** A player's message the server did not pass on to the agent ({@code reason}: not_heard, limit). */
    public void dropped(String player, java.util.UUID uuid, String reason, String input) {
        JsonObject e = entry("server");
        e.addProperty("requester", uuid.toString());
        e.addProperty("player", player);
        e.addProperty("method", "gm");
        if (input != null) e.addProperty("input", input);
        e.addProperty("outcome", "dropped");
        e.addProperty("reason", reason);
        record(e);
    }

    /**
     * A chat button's click the server refused (06.12 session B10): who clicked, whose button (agent, mind), its label
     * and why ({@code ChatActions.refusedClick}); a click that runs is audited as its call, and one that is somebody else's call (the sender's own, a
     * bot's driver's) also here, just before it ({@code reason} null). Of a bot's also its {@code driver}.
     */
    public void click(String player, java.util.UUID uuid, String agent, String mind, String label, String reason, Caller driver) {
        JsonObject e = entry(agent == null ? "server" : agent);
        if (mind != null) e.addProperty("mind", mind);
        e.addProperty("requester", uuid.toString());
        e.addProperty("player", player);
        e.addProperty("method", "click");
        e.addProperty("params", label);
        if (driver != null) e.addProperty("driver", driver.principal());
        e.addProperty("outcome", reason == null ? "clicked" : "refused");
        if (reason != null) e.addProperty("reason", reason);
        record(e);
    }

    /**
     * #618: where a mind's harness reached outside the world (the host's {@code host.report egress}, counted at the
     * network edge of the mind's box): one entry per report, attributed to the mind, its destinations summarised in
     * {@code params} and listed whole in {@code egress}. Outside actions are visible here and never undone.
     */
    public void egress(String agent, String mind, JsonArray egress) {
        JsonObject e = entry(agent);
        e.addProperty("mind", mind);
        e.addProperty("method", "egress");
        StringBuilder text = new StringBuilder();
        int shown = 0;
        for (JsonElement x : egress) {
            JsonObject d = x.getAsJsonObject();
            if (shown == 8) {
                text.append("; and ").append(egress.size() - 8).append(" more");
                break;
            }
            if (shown++ > 0) text.append("; ");
            text.append(d.get("host").getAsString()).append(": ").append(d.get("allowed").getAsInt()).append(" allowed");
            if (d.get("denied").getAsInt() > 0) text.append(", ").append(d.get("denied").getAsInt()).append(" denied");
        }
        e.addProperty("params", text.toString());
        e.add("egress", egress.deepCopy());
        e.addProperty("outcome", "ok");
        e.addProperty("undoable", "none");
        record(e);
    }

    /** Record an owner action (pause, revoke, undo …) from the console or a command. */
    public void owner(String who, String action, String detail) {
        JsonObject e = entry("owner");
        e.addProperty("by", who);
        e.addProperty("method", action);
        e.addProperty("params", detail);
        e.addProperty("outcome", "ok");
        record(e);
    }

    private JsonObject entry(String agent) {
        JsonObject e = new JsonObject();
        e.addProperty("n", seq.incrementAndGet());
        e.addProperty("time", Instant.now().toString());
        e.addProperty("agent", agent);
        return e;
    }

    /** {@code e} is written as it is now, on the writer's thread: nothing changes it from here on. */
    private void record(JsonObject e) {
        synchronized (recent) {
            recent.addLast(e);
            while (recent.size() > KEEP) recent.removeFirst();
        }
        if (dir != null) writer.execute(() -> write(e));
    }

    /** The last {@code limit} entries passing {@code filter}, oldest first. */
    public JsonArray recent(int limit, Predicate<JsonObject> filter) {
        List<JsonObject> out = new ArrayList<>();
        synchronized (recent) {
            for (var it = recent.descendingIterator(); it.hasNext() && out.size() < limit; ) {
                JsonObject e = it.next();
                if (filter.test(e)) out.add(e);
            }
        }
        JsonArray a = new JsonArray();
        for (int i = out.size() - 1; i >= 0; i--) a.add(out.get(i).deepCopy());
        return a;
    }

    public long dropped() {
        return dropped.get();
    }

    /** Waits for the lines handed over; no {@code shutdownNow}: its interrupt would close the file under a line. */
    public void stop() {
        writer.shutdown();
        try {
            writer.awaitTermination(5, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private Path file(LocalDate day) {
        return dir.resolve("audit-" + day + ".jsonl");
    }

    /** Opens the file for each line (0.01 to 0.02 ms measured on ext4), so a disk that comes back or a file moved away needs no care. */
    private void write(JsonObject line) {
        try {
            LocalDate today = LocalDate.now(zone.get());
            if (!today.equals(day)) prune();
            day = today;
            Files.createDirectories(dir);
            // Bytes, not writeString: that refuses half of a character pair, which a clipped or crafted text may hold.
            Files.write(file(today), (GSON.toJson(line) + "\n").getBytes(StandardCharsets.UTF_8), StandardOpenOption.CREATE, StandardOpenOption.APPEND);
            refused = false;
        } catch (IOException e) {
            if (!refused) LOG.error("Almighty audit: cannot write to {}: {}", dir, e.toString());
            refused = true;
            dropped.incrementAndGet();
        }
    }

    /** Delete audit files older than {@code days}. */
    private void prune() {
        if (!Files.isDirectory(dir)) return;
        LocalDate oldest = LocalDate.now(zone.get()).minusDays(days);
        try (DirectoryStream<Path> files = Files.newDirectoryStream(dir, "audit-*.jsonl")) {
            for (Path f : files) {
                String name = f.getFileName().toString();
                try {
                    LocalDate d = LocalDate.parse(name.substring("audit-".length(), name.length() - ".jsonl".length()));
                    if (d.isBefore(oldest)) Files.deleteIfExists(f);
                } catch (RuntimeException ignored) {
                    // Not ours.
                }
            }
        } catch (IOException e) {
            LOG.warn("Almighty audit: cannot prune {}: {}", dir, e.toString());
        }
    }
}
