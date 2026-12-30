import jdk.jfr.consumer.RecordedEvent;
import jdk.jfr.consumer.RecordedFrame;
import jdk.jfr.consumer.RecordedThread;
import jdk.jfr.consumer.RecordingFile;

import java.nio.file.Path;
import java.util.Comparator;
import java.util.HashMap;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * One scene's recording as JSON: samples and allocated bytes that belong to Almighty, by package and by method, on the
 * server thread and on every other one ({@code java Read.java <file.jfr>}; perf.py scales the shares).
 *
 * <p>A moment belongs to the innermost Almighty method on its stack: what vanilla, Groovy or the JDK does for it below
 * counts as its own, and a package that only passes a call on answers for none of it.
 */
public class Read {
    private static final String MOD = "ua.zentix.almighty.";

    /** Samples of one kind on one side: all of them, those inside the server's tick, and the mod's by package and by method. */
    private static final class Sum {
        double all, ticking;
        final Map<String, Double> packages = new HashMap<>(), methods = new HashMap<>();

        void add(RecordedEvent e, double weight) {
            all += weight;
            if (e.getStackTrace() == null) return;
            if (e.getStackTrace().getFrames().stream().anyMatch(f -> f.getMethod().getName().equals("tickServer"))) ticking += weight;
            for (RecordedFrame f : e.getStackTrace().getFrames()) {
                String cls = f.getMethod().getType().getName(), method = f.getMethod().getName(), pkg;
                if (cls.startsWith(MOD)) {
                    String rest = cls.substring(MOD.length());
                    pkg = rest.contains(".") ? rest.substring(0, rest.indexOf('.')) : "(root)";
                } else if (method.contains("almighty$")) {   // merged into the game's class by one of our mixins
                    pkg = "mixin";
                } else {
                    continue;
                }
                packages.merge(pkg, weight, Double::sum);
                methods.merge(cls.substring(cls.lastIndexOf('.') + 1).replaceAll("\\$\\$Lambda.*", "") + "." + method + ":" + f.getLineNumber(), weight, Double::sum);
                return;
            }
        }

        String json() {
            return "{\"all\":" + all + ",\"ticking\":" + ticking + ",\"packages\":" + map(packages, 100) + ",\"methods\":" + map(methods, 25) + "}";
        }

        private static String map(Map<String, Double> m, int most) {
            return m.entrySet().stream().sorted(Map.Entry.comparingByValue(Comparator.reverseOrder())).limit(most)
                    .map(e -> "\"" + e.getKey() + "\":" + e.getValue()).collect(Collectors.joining(",", "{", "}"));
        }
    }

    public static void main(String[] args) throws Exception {
        Sum cpu = new Sum(), othersCpu = new Sum(), alloc = new Sum(), othersAlloc = new Sum();
        Map<Long, long[]> allocated = new HashMap<>();   // by thread: the least and the most seen of its running total
        long serverId = -1;
        double gcMs = 0;
        try (RecordingFile in = new RecordingFile(Path.of(args[0]))) {
            while (in.hasMoreEvents()) {
                RecordedEvent e = in.readEvent();
                switch (e.getEventType().getName()) {
                    case "jdk.ExecutionSample" -> (server(e.getThread("sampledThread")) ? cpu : othersCpu).add(e, 1);
                    case "jdk.ObjectAllocationSample" -> (server(e.getThread()) ? alloc : othersAlloc).add(e, e.getLong("weight"));
                    case "jdk.ThreadAllocationStatistics" -> {
                        RecordedThread t = e.getThread("thread");
                        if (t == null) break;
                        if (server(t)) serverId = t.getId();
                        long now = e.getLong("allocated");
                        long[] seen = allocated.computeIfAbsent(t.getId(), k -> new long[]{now, now});
                        seen[0] = Math.min(seen[0], now);
                        seen[1] = Math.max(seen[1], now);
                    }
                    case "jdk.GarbageCollection" -> gcMs += e.getDuration("sumOfPauses").toNanos() / 1e6;
                    default -> { }
                }
            }
        }
        long[] server = allocated.getOrDefault(serverId, new long[2]);
        System.out.println("{\"cpu\":" + cpu.json() + ",\"others_cpu\":" + othersCpu.json() + ",\"alloc\":" + alloc.json()
                + ",\"others_alloc\":" + othersAlloc.json() + ",\"server_allocated\":" + (server[1] - server[0]) + ",\"gc_ms\":" + gcMs + "}");
    }

    private static boolean server(RecordedThread t) {
        return t != null && "Server thread".equals(t.getJavaName());
    }
}
