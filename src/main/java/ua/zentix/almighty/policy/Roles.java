package ua.zentix.almighty.policy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Roles granted on the ladder without a permission plugin (plan 4.4): {@code /almighty role <player> <role> [duration]},
 * kept in {@code config/almighty/roles.json}. A granter can give only roles below their own (the console counts as
 * owner); owner itself is only ever the policy's {@code owners}. With LuckPerms, use its groups and {@code settemp}
 * instead. Thread-safe.
 */
public final class Roles {
    /** Why no call gives the owner's role, and the way that makes an owner. */
    public static final String OWNER_WAY = "Owner is not a role that can be given: the owners are the list owners in policy.toml. At an owner's own"
            + " request, add the player's UUID to that list (file write policy.toml); or an owner types /almighty owner add <player>.";

    private static final Logger LOG = LogUtils.getLogger();
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().create();
    private static final Pattern DURATION = Pattern.compile("(\\d+)([smhd])");

    public record Grant(Role role, long until, String name, String by) {
        boolean live(long now) {
            return until == 0 || now < until;
        }
    }

    /**
     * F10: a right (a node: the effect kinds are nodes) given to a whole role by the owner's answer to a request
     * ([Tonight] or [Always]): every player of {@code role} or above holds it, until {@code until} (0: until cleared).
     */
    public record KindGrant(String node, Role role, long until, String by) {
        boolean live(long now) {
            return until == 0 || now < until;
        }
    }

    private final Path file;
    private final Path kindFile;
    private final LongSupplier clockMillis;
    private final Map<UUID, Grant> grants = new ConcurrentHashMap<>();
    private final Map<String, KindGrant> kinds = new ConcurrentHashMap<>();

    public Roles(Path file, LongSupplier clockMillis) {
        this.file = file;
        // Beside roles.json, in a file of its own: a jar from before F10 still reads roles.json as it always did.
        this.kindFile = file == null ? null : file.resolveSibling("kind-grants.json");
        this.clockMillis = clockMillis;
        load();
        loadKinds();
        // Through the config root's document store (E4.2): a write keeps history; an undo there reads the file again.
        // "No file" counts as a version too (empty deletes), so the first grant can be walked back.
        if (file != null) {
            ua.zentix.almighty.documents.DocumentStore st = ua.zentix.almighty.documents.DocumentStore.at(file.toAbsolutePath().getParent());
            st.register(file.getFileName().toString(), Roles::invalidJson, () -> {
                reloadRoles();
                return null;
            }, true);
            st.register(kindFile.getFileName().toString(), Roles::invalidJson, () -> {
                reloadKinds();
                return null;
            }, true);
        }
    }

    private static String invalidJson(String text) {
        if (text.isEmpty()) return null;   // "no file": no grants
        try {
            JsonParser.parseString(text).getAsJsonObject();
            return null;
        } catch (RuntimeException e) {
            return "not a JSON object: " + e.getMessage();
        }
    }

    /** Reads roles.json again (an undo through the store): read aside, then swapped in, never empty in between. */
    void reloadRoles() {
        Map<UUID, Grant> read = new java.util.HashMap<>();
        if (!load(read)) return;   // unreadable: the live grants stay (logged)
        grants.keySet().retainAll(read.keySet());
        grants.putAll(read);
        Policies.CHANGES.incrementAndGet();
    }

    /** Reads kind-grants.json again (an undo through the store), the same way. */
    void reloadKinds() {
        Map<String, KindGrant> read = new java.util.HashMap<>();
        if (!loadKinds(read)) return;
        kinds.keySet().retainAll(read.keySet());
        kinds.putAll(read);
        Policies.CHANGES.incrementAndGet();
    }

    /** Whether a live kind grant gives {@code node} to {@code role} (any thread). */
    public boolean kindHeld(Node node, Role role) {
        KindGrant g = kinds.get(node.id());
        return g != null && g.live(clockMillis.getAsLong()) && role.atLeast(g.role());
    }

    /** The live kind grants (owner's listing). */
    public java.util.List<KindGrant> kindGrants() {
        long now = clockMillis.getAsLong();
        return kinds.values().stream().filter(g -> g.live(now)).sorted(java.util.Comparator.comparing(KindGrant::node)).toList();
    }

    /**
     * Give {@code node} to {@code role} and above until {@code until} (0: always). Never a right above a builder's
     * (agent-safety 2.8: no grant of harm, server administration or code through a click), never to owners (they
     * hold everything). A wider grant of the same right replaces a narrower one. Returns null, or why not.
     */
    public synchronized String grantKind(Node node, Role role, long until, String by) {
        // The mod's own default bounds a click (E2.3): a datapack lowering a default never makes a right grantable.
        if (ua.zentix.almighty.policy.rights.MethodDefaults.builtIn(node).compareTo(Role.BUILDER) > 0) return node.key() + " is above a builder's rights: never granted to a role by a click";
        if (role == null || role == Role.OWNER || role == Role.GUEST) return "a right is granted to a role between member and admin";
        if (role.atLeast(node.defaultRole())) return role.id() + " already holds " + node.key();
        kinds.put(node.id(), new KindGrant(node.id(), role, until, by));
        Policies.CHANGES.incrementAndGet();
        saveKinds();
        return null;
    }

    /** Take a kind grant back; true if there was one. */
    public synchronized boolean clearKind(Node node) {
        return clearKey(node.id());
    }

    /** Take a grant back by its key (a node id, or {@code effect:<kind>}); true if there was one. */
    public synchronized boolean clearKey(String key) {
        if (kinds.remove(key) == null) return false;
        Policies.CHANGES.incrementAndGet();
        saveKinds();
        return true;
    }

    /** The key of an effect kind's grant in {@code kind-grants.json} (beside the node ids). */
    public static final String EFFECT = "effect:";

    /**
     * Effect kinds (F5) never given to a role by a click, whatever a profile says ({@code Kinds.Trait.NEVER_GRANTED}:
     * harm to others, the world's rules, server administration, code, unclassified mod commands, a map reset, stopping
     * the server, making an operator; agent-safety 2.8). The rest are given only where some role up to a builder holds
     * them in the world's profile ({@code EffectDecisions.decide} checks that).
     */
    public static final Set<String> NEVER_GRANTED = ua.zentix.almighty.policy.effect.Kinds.ALL.stream()
            .filter(k -> k.is(ua.zentix.almighty.policy.effect.Kinds.Trait.NEVER_GRANTED))
            .map(ua.zentix.almighty.policy.effect.Kinds.Kind::id).collect(java.util.stream.Collectors.toUnmodifiableSet());

    /** Whether a live grant gives effect {@code kind} to {@code role} (any thread). */
    public boolean effectHeld(String kind, Role role) {
        KindGrant g = kinds.get(EFFECT + kind);
        return g != null && g.live(clockMillis.getAsLong()) && role.atLeast(g.role());
    }

    /** The effect kinds granted to {@code role} now (by grants to it or a role below). */
    public Set<String> effectKinds(Role role) {
        long now = clockMillis.getAsLong();
        Set<String> out = new java.util.HashSet<>();
        kinds.forEach((key, g) -> {
            if (key.startsWith(EFFECT) && g.live(now) && role.atLeast(g.role())) out.add(key.substring(EFFECT.length()));
        });
        return out;
    }

    /** Give effect {@code kind} to {@code role} and above until {@code until} (0: always). Returns null, or why not. */
    public synchronized String grantEffect(String kind, Role role, long until, String by) {
        return grantEffects(java.util.List.of(kind), role, until, by);
    }

    /** Give every one of {@code kindsToGive}, or none of them (one ask's kinds). Returns null, or why not. */
    public synchronized String grantEffects(java.util.List<String> kindsToGive, Role role, long until, String by) {
        for (String kind : kindsToGive) {
            if (!Profiles.KINDS.contains(kind)) return kind + " is never granted to a role by a click";
            // Principle 2 (G27): no hard-wired ban, so the refusal names where the owner lifts it (a profile's role kinds).
            if (NEVER_GRANTED.contains(kind)) return kind + " is never granted to a role by a click: the owner lifts it in their copy of"
                    + " the world's profile (file path profiles/<name>.toml, that role's kinds)";
        }
        if (role == null || role == Role.OWNER || role == Role.GUEST) return "a right is granted to a role between member and admin";
        for (String kind : kindsToGive) kinds.put(EFFECT + kind, new KindGrant(EFFECT + kind, role, until, by));
        Policies.CHANGES.incrementAndGet();
        saveKinds();
        return null;
    }

    private void loadKinds() {
        loadKinds(kinds);
    }

    /** Reads kind-grants.json into {@code kinds}; false when the file exists but cannot be read. */
    private boolean loadKinds(Map<String, KindGrant> kinds) {
        if (kindFile == null || !Files.isRegularFile(kindFile)) return true;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(kindFile, StandardCharsets.UTF_8)).getAsJsonObject();
            for (var e : o.entrySet()) {
                JsonObject g = e.getValue().getAsJsonObject();
                Role r = Role.parse(g.get("role").getAsString());
                long until = g.has("until") ? g.get("until").getAsLong() : 0;
                String by = g.has("by") ? g.get("by").getAsString() : "";
                if (e.getKey().startsWith(EFFECT)) {
                    String kind = e.getKey().substring(EFFECT.length());
                    // A hand-edited file cannot give what a click never could.
                    if (r == null || r == Role.OWNER || r == Role.GUEST || !Profiles.KINDS.contains(kind) || NEVER_GRANTED.contains(kind)) continue;
                    kinds.put(e.getKey(), new KindGrant(e.getKey(), r, until, by));
                    continue;
                }
                Node n = null;
                for (Node x : Node.values()) if (x.id().equals(e.getKey())) n = x;
                if (r == null || r == Role.OWNER || r == Role.GUEST || n == null || ua.zentix.almighty.policy.rights.MethodDefaults.builtIn(n).compareTo(Role.BUILDER) > 0) continue;
                kinds.put(n.id(), new KindGrant(n.id(), r, g.has("until") ? g.get("until").getAsLong() : 0, g.has("by") ? g.get("by").getAsString() : ""));
            }
        } catch (IOException | RuntimeException e) {
            LOG.error("Almighty: cannot read {} (rights granted to roles do not apply until it is fixed): {}", kindFile, e.toString());
            return false;
        }
        return true;
    }

    private void saveKinds() {
        if (kindFile == null) return;
        JsonObject o = new JsonObject();
        long now = clockMillis.getAsLong();
        kinds.forEach((id, g) -> {
            if (!g.live(now)) return;
            JsonObject j = new JsonObject();
            j.addProperty("role", g.role().id());
            if (g.until() != 0) j.addProperty("until", g.until());
            j.addProperty("by", g.by());
            o.add(id, j);
        });
        write(kindFile, o);
    }

    /** The live granted role of a player, or null. */
    public Role of(UUID player) {
        Grant g = grants.get(player);
        return g != null && g.live(clockMillis.getAsLong()) ? g.role() : null;
    }

    public Grant grant(UUID player) {
        Grant g = grants.get(player);
        return g != null && g.live(clockMillis.getAsLong()) ? g : null;
    }

    /** Duration text such as {@code 3h}, {@code 30m}, {@code 2d}, {@code 1h30m}; null for an unparseable text. */
    public static Duration parse(String text) {
        Matcher m = DURATION.matcher(text.toLowerCase(java.util.Locale.ROOT));
        long seconds = 0;
        int end = 0;
        while (m.find()) {
            if (m.start() != end) return null;
            long n = Long.parseLong(m.group(1));
            seconds += switch (m.group(2)) {
                case "s" -> n;
                case "m" -> n * 60;
                case "h" -> n * 3600;
                default -> n * 86400;
            };
            end = m.end();
        }
        return end == text.length() && seconds > 0 ? Duration.ofSeconds(seconds) : null;
    }

    /**
     * Give {@code player} {@code role} ({@code null} clears) for {@code duration} (null: until cleared), by a granter of
     * {@code granterRole} ({@code granter}: that player, null for the console or an owner's approval). Returns null, or why not.
     */
    public synchronized String set(UUID player, String name, Role role, Duration duration, Role granterRole, UUID granter, String by) {
        return setUntil(player, name, role, duration == null ? 0 : clockMillis.getAsLong() + duration.toMillis(), granterRole, granter, by);
    }

    /**
     * G112: the granter whose own grant here bounds what they give, or null: only when that grant is what makes them
     * {@code granterRole} (an op-level or plugin admin's role outlasts any grant, and so may theirs).
     */
    public static UUID boundBy(UUID granter, Role granterRole) {
        return granter == null || Nodes.roleWithoutGrant(granter).compareTo(granterRole) >= 0 ? null : granter;
    }

    /** As {@link #set} by a granter with no grant of their own here (the console, tests). */
    public synchronized String set(UUID player, String name, Role role, Duration duration, Role granterRole, String by) {
        return set(player, name, role, duration, granterRole, null, by);
    }

    /**
     * As {@link #set}, ending at {@code until} (milliseconds since the epoch; 0: until cleared). G112: a granter whose
     * own role is a time-bound grant here gives nothing that outlasts it (principle 3: nobody grants more than they hold).
     */
    public synchronized String setUntil(UUID player, String name, Role role, long until, Role granterRole, String by) {
        return setUntil(player, name, role, until, granterRole, null, by);
    }

    public synchronized String setUntil(UUID player, String name, Role role, long until, Role granterRole, UUID granter, String by) {
        if (role == Role.OWNER) return OWNER_WAY;
        Grant own = granter == null ? null : grant(granter);
        if (role != null && own != null && own.until() > 0 && own.role() == granterRole) until = until == 0 ? own.until() : Math.min(until, own.until());
        Grant old = grant(player);
        if (old != null && !granterRole.atLeast(Role.OWNER) && old.role().compareTo(granterRole) >= 0) {
            return name + " is " + old.role().id() + ": only someone above that can change it";
        }
        if (role != null && role.compareTo(granterRole) >= 0) return "you can give only roles below your own (" + granterRole.id() + ")";
        if (role == null) grants.remove(player);
        else grants.put(player, new Grant(role, until, name, by));
        // Only a real change: cached rights (rules, offline answers) drop on every bump.
        Policies.CHANGES.incrementAndGet();
        save();
        return null;
    }

    private void load() {
        load(grants);
    }

    /** Reads roles.json into {@code grants}; false when the file exists but cannot be read. */
    private boolean load(Map<UUID, Grant> grants) {
        if (file == null || !Files.isRegularFile(file)) return true;
        try {
            JsonObject o = JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject();
            for (var e : o.entrySet()) {
                JsonObject g = e.getValue().getAsJsonObject();
                Role r = Role.parse(g.get("role").getAsString());
                if (r == null || r == Role.OWNER) continue;
                grants.put(UUID.fromString(e.getKey()), new Grant(r, g.has("until") ? g.get("until").getAsLong() : 0,
                        g.has("name") ? g.get("name").getAsString() : "", g.has("by") ? g.get("by").getAsString() : ""));
            }
        } catch (IOException | RuntimeException e) {
            LOG.error("Almighty: cannot read {} (granted roles do not apply until it is fixed): {}", file, e.toString());
            return false;
        }
        return true;
    }

    private void save() {
        if (file == null) return;
        JsonObject o = new JsonObject();
        long now = clockMillis.getAsLong();
        grants.forEach((id, g) -> {
            if (!g.live(now)) return;
            JsonObject j = new JsonObject();
            j.addProperty("role", g.role().id());
            if (g.until() != 0) j.addProperty("until", g.until());
            j.addProperty("name", g.name());
            j.addProperty("by", g.by());
            o.add(id.toString(), j);
        });
        write(file, o);
    }

    private static void write(Path file, JsonObject o) {
        try {
            // Through the config root's document store (E4.2): atomic, the replaced text kept in history.
            ua.zentix.almighty.documents.DocumentStore.at(file.toAbsolutePath().getParent())
                    .declare(file.getFileName().toString(), true).save(file.getFileName().toString(), GSON.toJson(o));
        } catch (IOException | ua.zentix.almighty.documents.DocumentStore.Invalid | ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            LOG.warn("Almighty: cannot write {}: {}", file, e.toString());
        }
    }
}
