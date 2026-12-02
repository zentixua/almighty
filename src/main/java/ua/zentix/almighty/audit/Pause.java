package ua.zentix.almighty.audit;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.ConcurrentHashMap;

/**
 * The owner's red button (plan 4.11, A3): {@code /almighty pause [agent]} and {@code /almighty stop [agent]}. A paused
 * agent (or every agent) is refused any call with effects (reading stays allowed, so it can still look and explain),
 * its jobs freeze in the queue and its bots stop. Lasts until {@code /almighty resume}, across restarts: the state is
 * kept in {@code config/almighty/pause.json} (hard rule 2, E0.9; a missing file is not paused; no file in GameTest).
 * Thread-safe.
 */
public final class Pause {
    private static final Logger LOG = LogUtils.getLogger();
    private volatile boolean all;
    private final Set<String> agents = ConcurrentHashMap.newKeySet();
    private final Path file;

    /** In memory only (GameTest, unit tests). */
    public Pause() {
        this(null);
    }

    /** Kept in {@code file} (null: in memory), read now. An unreadable file pauses every agent: the owner meant a stop. */
    public Pause(Path file) {
        this.file = file;
        if (file == null || !Files.exists(file)) return;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            all = o.has("all") && o.get("all").getAsBoolean();
            if (o.has("agents")) for (JsonElement a : o.getAsJsonArray("agents")) agents.add(a.getAsString());
            if (all || !agents.isEmpty()) LOG.warn("Almighty: still paused since before the restart ({}): /almighty resume to continue",
                    all ? "every agent" : String.join(", ", agents));
        } catch (IOException | RuntimeException e) {
            all = true;
            LOG.error("Almighty: unreadable {} ({}): every agent stays paused until /almighty resume", file, e.toString());
        }
    }

    public synchronized void pause(String agent) {
        if (agent == null) all = true;
        else agents.add(agent);
        save();
    }

    /** Resume one agent, or (null) everything. */
    public synchronized void resume(String agent) {
        if (agent == null) {
            all = false;
            agents.clear();
        } else {
            agents.remove(agent);
        }
        save();
    }

    /**
     * Whether this agent's calls with effects are refused and its jobs frozen. The console, internal callers and the
     * owner's own commands ({@code internal}, {@link ua.zentix.almighty.bridge.Caller#INTERNAL}) are never paused: the
     * owner's undo during a pause of all must run (hard rule 2, E0.8).
     */
    public boolean paused(String agent) {
        if (agent == null || agent.equals(ua.zentix.almighty.bridge.Caller.INTERNAL.name())) return false;
        return all || agents.contains(agent);
    }

    /** Whether this agent itself was paused (not counting pause of all). */
    public boolean pausedAlone(String agent) {
        return agents.contains(agent);
    }

    public boolean all() {
        return all;
    }

    public Set<String> agents() {
        return Set.copyOf(agents);
    }

    /** Written atomically beside the other config files; a failed write is logged (the pause holds in memory). */
    private void save() {
        if (file == null) return;
        JsonObject o = new JsonObject();
        o.addProperty("all", all);
        JsonArray list = new JsonArray();
        new TreeSet<>(agents).forEach(list::add);
        o.add("agents", list);
        try {
            Files.createDirectories(file.getParent());
            Path tmp = file.resolveSibling(file.getFileName() + ".tmp");
            Files.writeString(tmp, o.toString(), StandardCharsets.UTF_8);
            try {
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING, StandardCopyOption.ATOMIC_MOVE);
            } catch (java.nio.file.AtomicMoveNotSupportedException e) {
                // Some container volumes have no atomic rename: a plain replace still keeps the pause.
                Files.move(tmp, file, StandardCopyOption.REPLACE_EXISTING);
            }
        } catch (IOException e) {
            LOG.error("Almighty: could not save {} ({}): the pause holds until the server stops", file, e.toString());
        }
    }
}
