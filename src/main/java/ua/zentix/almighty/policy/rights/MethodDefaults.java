package ua.zentix.almighty.policy.rights;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;
import org.slf4j.Logger;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Policies;
import ua.zentix.almighty.policy.Role;

import java.io.BufferedReader;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/**
 * The method kinds' default rows (E2.3; principle 2, "every limit is a default in the rights table, and the owner lifts
 * it"; ADR-1 "methods are their own kinds"): who holds each {@link Node} by default, as data. The mod's own
 * {@code data/almighty/almighty/rights/methods.json} (read from the class path at start, so a node always has a
 * default), then datapacks' {@code data/<namespace>/almighty/rights/*.json} in id order (a datapack at the mod's own
 * path replaces it), then the owner's {@code config/almighty/rights/*.json} in name order; a later file wins per node.
 * Format: {@code {"defaults": {"<node>": "<role>"}}}, role {@code guest|member|builder|admin|owner}: that role and up.
 * <p>
 * Only the owner's own files may lower a node the mod gives admins or the owner alone ({@link #ownerFilesOnly}: code in
 * the server JVM, allowing the agent's own policy changes, other players' places …): a mod's datapack must not hand
 * those out. A permission plugin still
 * decides per player above these rows ({@code Nodes.holds}); the default is also its default resolver's answer.
 * Changes bump {@link Policies#CHANGES}, so the rights table and cached answers follow. Any thread reads; the server
 * thread loads.
 */
public final class MethodDefaults {
    private static final Logger LOG = LogUtils.getLogger();
    /** Under {@code data/<namespace>/}. */
    public static final String DIR = "almighty/rights";
    static final String BUILT_IN = "/data/almighty/almighty/rights/methods.json";
    /** The mod's own file as a resource id. */
    static final String MOD_ID = "almighty:" + DIR + "/methods.json";
    /**
     * Whether only the owner's own files may lower {@code n} below the mod's default: every node the mod gives admins
     * or the owner alone (code, policy approval, other players' places, other agents' undo, the audit, approvals). A
     * mod's datapack must not hand those to every player.
     */
    public static boolean ownerFilesOnly(Node n) {
        return MOD.get(n).role().atLeast(Role.ADMIN);
    }

    /** A node's default: the lowest role holding it, and where that came from. */
    public record Default(Role role, String source) {}

    private static final Map<Node, Default> MOD = builtIn();
    private static volatile Map<Node, Default> current = MOD;
    private static volatile List<String> errors = List.of();

    private MethodDefaults() {}

    /** The node's default role now. */
    public static Role role(Node n) {
        return current.get(n).role();
    }

    /** The node's default now, with its source. */
    public static Default get(Node n) {
        return current.get(n);
    }

    /** The mod's own default (what a click-grant's safety bound reads: a datapack cannot make a right grantable). */
    public static Role builtIn(Node n) {
        return MOD.get(n).role();
    }

    public static List<String> errors() {
        return errors;
    }

    private static Map<Node, Default> builtIn() {
        try (InputStream in = MethodDefaults.class.getResourceAsStream(BUILT_IN)) {
            if (in == null) throw new IllegalStateException("missing " + BUILT_IN);
            List<String> errs = new ArrayList<>();
            Map<Node, Default> out = new EnumMap<>(Node.class);
            apply(out, null, "mod:almighty", new String(in.readAllBytes(), StandardCharsets.UTF_8), true, errs);
            for (Node n : Node.values()) if (!out.containsKey(n)) errs.add("no default for " + n.id());
            if (!errs.isEmpty()) throw new IllegalStateException(BUILT_IN + ": " + errs);
            return Map.copyOf(out);
        } catch (IOException e) {
            throw new IllegalStateException(BUILT_IN + ": " + e.getMessage(), e);
        }
    }

    /**
     * One file's rows onto {@code into}. {@code mod}: the mod's defaults (the bound for {@link #ownerFilesOnly}; null
     * while reading them); {@code owner}: the owner's own file (may lower anything). Bad entries are skipped and named.
     */
    public static void apply(Map<Node, Default> into, Map<Node, Default> mod, String source, String text, boolean owner, List<String> errs) {
        JsonObject root;
        try {
            JsonElement e = JsonParser.parseString(text);
            if (!e.isJsonObject()) throw new IllegalArgumentException("not a JSON object");
            root = e.getAsJsonObject();
        } catch (RuntimeException e) {
            errs.add(source + ": " + e.getMessage());
            return;
        }
        if (!(root.get("defaults") instanceof JsonObject defaults)) {
            errs.add(source + ": expected \"defaults\": {\"<node>\": \"<role>\"}");
            return;
        }
        for (var entry : defaults.entrySet()) {
            Node n = null;
            for (Node x : Node.values()) if (x.id().equals(entry.getKey())) n = x;
            if (n == null) {
                errs.add(source + ": unknown node " + entry.getKey());
                continue;
            }
            String named = ua.zentix.almighty.platform.JsonFields.string(entry.getValue());
            Role r = named == null ? null : Role.parse(named);
            if (r == null) {
                errs.add(source + ": " + n.id() + ": a role is guest, member, builder, admin or owner");
                continue;
            }
            if (!owner && mod != null && mod.get(n).role().atLeast(Role.ADMIN) && !r.atLeast(mod.get(n).role())) {
                errs.add(source + ": " + n.id() + " is lowered only in the owner's config/almighty/rights/");
                continue;
            }
            into.put(n, new Default(r, source));
        }
    }

    private static Object seen;
    private static String ownerSeen = "";
    private static long ownerCheckedAt;

    /**
     * Read the defaults again when the server's data was reloaded or the owner's files changed (checked at most every
     * 2 s). Server thread.
     */
    public static synchronized void refresh(ResourceManager resources, Path ownerDir, long now) {
        if (now - ownerCheckedAt < 2000 && resources == seen && ownerCheckedAt != 0) return;
        ownerCheckedAt = now;
        String owner = signature(ownerDir);
        if (resources == seen && owner.equals(ownerSeen)) return;
        seen = resources;
        ownerSeen = owner;
        load(resources, ownerDir);
    }

    /** Read every source now (tests; {@link #refresh} otherwise). */
    public static synchronized void load(ResourceManager resources, Path ownerDir) {
        List<String> errs = new ArrayList<>();
        Map<Node, Default> out = new EnumMap<>(MOD);
        if (resources != null) {
            // The mod's own file first (a datapack at its path replaces it), then the rest by id, namespace first
            // (ResourceLocation's own order compares paths first).
            Map<ResourceLocation, Resource> found = new TreeMap<>(java.util.Comparator
                    .comparing((ResourceLocation id) -> !id.toString().equals(MOD_ID)).thenComparing(ResourceLocation::toString));
            found.putAll(resources.listResources(DIR, f -> f.getPath().endsWith(".json")));
            for (var e : found.entrySet()) {
                try (BufferedReader reader = e.getValue().openAsReader()) {
                    String text = reader.lines().collect(java.util.stream.Collectors.joining("\n"));
                    apply(out, MOD, e.getKey().toString(), text, false, errs);
                } catch (IOException ex) {
                    errs.add(e.getKey() + ": " + ex.getMessage());
                }
            }
        }
        for (Path f : files(ownerDir)) {
            try {
                apply(out, MOD, "config:" + f.getFileName(), Files.readString(f, StandardCharsets.UTF_8), true, errs);
            } catch (IOException ex) {
                errs.add("config:" + f.getFileName() + ": " + ex.getMessage());
            }
        }
        set(out, errs);
    }

    private static void set(Map<Node, Default> next, List<String> errs) {
        errs.forEach(e -> LOG.warn("Almighty rights defaults: {}", e));
        errors = List.copyOf(errs);
        Map<Node, Default> copy = Map.copyOf(next);
        if (!copy.equals(current)) {
            for (Node n : Node.values()) {
                Default was = current.get(n), now = copy.get(n);
                if (!was.role().equals(now.role())) LOG.info("Almighty rights defaults: {} from {} ({})", n.key(), now.role().id(), now.source());
            }
            current = copy;
            Policies.CHANGES.incrementAndGet();
        }
    }

    /** Back to the mod's own defaults (server stop: the next world reads its own data). */
    public static synchronized void reset() {
        seen = null;
        ownerSeen = "";
        ownerCheckedAt = 0;
        set(new EnumMap<>(MOD), new ArrayList<>());
    }

    static List<Path> files(Path dir) {
        if (dir == null || !Files.isDirectory(dir)) return List.of();
        try (var s = Files.list(dir)) {
            return s.filter(f -> f.getFileName().toString().endsWith(".json") && Files.isRegularFile(f)).sorted().toList();
        } catch (IOException e) {
            return List.of();
        }
    }

    private static String signature(Path dir) {
        StringBuilder b = new StringBuilder();
        for (Path f : files(dir)) {
            try {
                b.append(f.getFileName()).append(':').append(Files.size(f)).append(':').append(Files.getLastModifiedTime(f).toMillis()).append(';');
            } catch (IOException e) {
                b.append(f.getFileName()).append(":?;");
            }
        }
        return b.toString();
    }
}
