package ua.zentix.almighty.rules;

import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Policies;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * What a rule read of its {@code files}, by the paths a fire filled in: a file may be long (milliseconds to read) and
 * its event frequent. Kept until one of those files or the policy changes, else for a second, as the creator's rights are:
 * only what passes the file tool by (an edit on the disk, an import, the undo of a change) waits
 * for that. A guard past its budget keeps it for the whole second, as nothing else holds down what it reads. Server thread.
 */
final class FileReads {
    /** What the files held ({@code files}, as the conditions see it) and whether the conditions on them hold, or why they could not be read. */
    private record Read(JsonObject files, boolean holds, Exception failed, List<String> paths, long version, long policy, long tick) {}

    private final Rules rules;
    private final Map<Map<String, String>, Read> kept = new HashMap<>();
    /** When a guard was last past its budget. */
    private long pastTick = -Rules.WINDOW;

    FileReads(Rules rules) {
        this.rules = rules;
    }

    /** Whether the conditions on what the files hold are met; adds them to {@code f}, the event's fields. */
    boolean hold(RuleSpec spec, JsonObject f) throws RpcException, Fields.Unsafe {
        Map<String, String> paths = new LinkedHashMap<>();
        for (var e : spec.decl().files().entrySet()) paths.put(e.getKey(), Fields.fill(e.getValue(), f, true));
        Read read = kept.get(paths);
        if (read == null || stale(read)) kept.put(paths, read = read(spec, paths));
        if (read.failed() instanceof RpcException e) throw e;
        if (read.failed() instanceof RuntimeException e) throw e;
        f.add(Declarative.FILES, read.files().get(Declarative.FILES));
        return read.holds();
    }

    private boolean stale(Read r) {
        long tick = rules.server.getTickCount();
        if (tick - r.tick() >= Rules.WINDOW) return true;
        return tick - pastTick >= Rules.WINDOW && (r.version() != version(r.paths()) || r.policy() != Policies.CHANGES.get());
    }

    private long version(List<String> paths) {
        long sum = 0;
        for (String p : paths) sum += rules.guard.fileVersion(p);
        return sum;
    }

    /** The guard is past its budget in {@code tick}. */
    void past(long tick) {
        pastTick = tick;
    }

    /** Each tick: nothing stale stays in memory, a purged file's text above all. */
    void forgetStale() {
        if (!kept.isEmpty()) kept.values().removeIf(this::stale);
    }

    /** Another reads from now on: what it may see is asked anew. */
    void forget() {
        kept.clear();
    }

    private Read read(RuleSpec spec, Map<String, String> paths) {
        JsonObject read = new JsonObject(), whole = new JsonObject();
        // Before the read: a write in between is seen as one after it.
        List<String> names = new ArrayList<>();
        for (String p : paths.values()) {
            try {
                names.add(ua.zentix.almighty.documents.FileTree.clean(p, false));
            } catch (RpcException noPath) {
                // The read says so.
            }
        }
        long version = version(names), policy = Policies.CHANGES.get(), tick = rules.server.getTickCount();
        try {
            for (var e : paths.entrySet()) read.add(e.getKey(), Declarative.content(e.getValue(), rules.guard.read(spec.creator(), e.getValue())));
        } catch (RpcException | RuntimeException e) {
            return new Read(null, false, e, names, version, policy, tick);
        }
        whole.add(Declarative.FILES, read);
        return new Read(whole, Fields.matches(spec.decl().whenFiles(), whole), null, names, version, policy, tick);
    }
}
