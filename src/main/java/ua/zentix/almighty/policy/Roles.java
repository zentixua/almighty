package ua.zentix.almighty.policy;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.mojang.logging.LogUtils;
import org.slf4j.Logger;
import ua.zentix.almighty.documents.DocumentStore;
import ua.zentix.almighty.policy.effect.Kinds;
import ua.zentix.almighty.policy.rights.MethodDefaults;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.function.BiFunction;
import java.util.function.Function;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

/**
 * Roles granted on the ladder without a permission plugin: {@code /almighty role <player> <role> [duration]},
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

    /** A role or a right given until {@code until} (0: until cleared) by {@code by}. */
    private interface Given {
        Role role();

        long until();

        String by();

        default boolean live(long now) {
            return until() == 0 || now < until();
        }
    }

    public record Grant(Role role, long until, String name, String by) implements Given {}

    /**
     * A right (a node, or an effect kind: {@link #EFFECT}) given to a whole role by the owner's answer to a request
     * ([Tonight] or [Always]): every player of {@code role} or above holds it.
     */
    public record KindGrant(String node, Role role, long until, String by) implements Given {}

    /**
     * One file of grants by key, kept through the config root's document store: a write keeps history, an undo there reads
     * the file again. "No file" counts as a version too (empty deletes), so the first grant can be walked back.
     */
    private final class Table<K, G extends Given> {
        final Map<K, G> rows = new ConcurrentHashMap<>();
        final Path file;
        final Function<String, K> key;
        /** A row of the file; null: not one that may be given (a hand edit gives nothing a command could not). */
        final BiFunction<String, JsonObject, G> row;

        Table(Path file, Function<String, K> key, BiFunction<String, JsonObject, G> row) {
            this.file = file;
            this.key = key;
            this.row = row;
            if (file == null) return;
            // At start there is nothing to keep instead: what stands before a damaged row applies.
            read(rows);
            store().register(name(), Roles::invalidJson, () -> {
                reload();
                return null;
            }, true);
        }

        private String name() {
            return file.getFileName().toString();
        }

        private DocumentStore store() {
            return DocumentStore.at(file.toAbsolutePath().getParent());
        }

        G live(K k) {
            G g = rows.get(k);
            return g != null && g.live(clockMillis.getAsLong()) ? g : null;
        }

        /** Read aside, then swapped in, never empty in between; unreadable: the live grants stay (logged). */
        void reload() {
            Map<K, G> read = new HashMap<>();
            if (!read(read)) return;
            rows.keySet().retainAll(read.keySet());
            rows.putAll(read);
            Policies.CHANGES.incrementAndGet();
        }

        /** The file's rows into {@code out}; false when it exists but cannot be read to its end. */
        private boolean read(Map<K, G> out) {
            if (!Files.isRegularFile(file)) return true;
            try {
                for (var e : JsonParser.parseString(Files.readString(file, StandardCharsets.UTF_8)).getAsJsonObject().entrySet()) {
                    G g = row.apply(e.getKey(), e.getValue().getAsJsonObject());
                    if (g != null) out.put(key.apply(e.getKey()), g);
                }
                return true;
            } catch (IOException | RuntimeException e) {
                LOG.error("Almighty: cannot read {} (what it grants does not apply until it is fixed): {}", file, e.toString());
                return false;
            }
        }

        /** After a real change: cached rights (rules, offline answers) drop on every bump. */
        void changed() {
            Policies.CHANGES.incrementAndGet();
            if (file == null) return;
            JsonObject o = new JsonObject();
            long now = clockMillis.getAsLong();
            rows.forEach((k, g) -> {
                if (!g.live(now)) return;
                JsonObject j = new JsonObject();
                j.addProperty("role", g.role().id());
                if (g.until() != 0) j.addProperty("until", g.until());
                if (g instanceof Grant player) j.addProperty("name", player.name());
                j.addProperty("by", g.by());
                o.add(k.toString(), j);
            });
            try {
                store().declare(name(), true).save(name(), GSON.toJson(o));
            } catch (IOException | DocumentStore.Invalid | DocumentStore.Conflict e) {
                LOG.warn("Almighty: cannot write {}: {}", file, e.toString());
            }
        }
    }

    private final LongSupplier clockMillis;
    private final Table<UUID, Grant> grants;
    private final Table<String, KindGrant> kinds;

    public Roles(Path file, LongSupplier clockMillis) {
        this.clockMillis = clockMillis;
        this.grants = new Table<>(file, UUID::fromString, (player, g) -> {
            Role r = Role.parse(g.get("role").getAsString());
            return r == null || r == Role.OWNER ? null : new Grant(r, until(g), text(g, "name"), text(g, "by"));
        });
        this.kinds = new Table<>(file == null ? null : file.resolveSibling("kind-grants.json"), key -> key, (key, g) -> {
            Role r = Role.parse(g.get("role").getAsString());
            return toRole(r) && grantable(key) ? new KindGrant(key, r, until(g), text(g, "by")) : null;
        });
    }

    private static long until(JsonObject g) {
        return g.has("until") ? g.get("until").getAsLong() : 0;
    }

    private static String text(JsonObject g, String key) {
        return g.has(key) ? g.get(key).getAsString() : "";
    }

    /** A right is given to a role between member and admin: owners hold everything, guests are every stranger. */
    private static boolean toRole(Role r) {
        return r != null && r != Role.OWNER && r != Role.GUEST;
    }

    /** Whether a click may give this right to a role: a node up to a builder's, an effect kind that is not {@link #NEVER_GRANTED}. */
    private static boolean grantable(String key) {
        if (key.startsWith(EFFECT)) {
            String kind = key.substring(EFFECT.length());
            return Profiles.KINDS.contains(kind) && !NEVER_GRANTED.contains(kind);
        }
        // The mod's own default bounds a click: a datapack lowering a default never makes a right grantable.
        Node n = Node.byId(key);
        return n != null && MethodDefaults.builtIn(n).compareTo(Role.BUILDER) <= 0;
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

    /** Whether a live kind grant gives {@code node} to {@code role} (any thread). */
    public boolean kindHeld(Node node, Role role) {
        KindGrant g = kinds.live(node.id());
        return g != null && role.atLeast(g.role());
    }

    /** The live kind grants (owner's listing). */
    public List<KindGrant> kindGrants() {
        long now = clockMillis.getAsLong();
        return kinds.rows.values().stream().filter(g -> g.live(now)).sorted(Comparator.comparing(KindGrant::node)).toList();
    }

    /**
     * Give {@code node} to {@code role} and above until {@code until} (0: always). Never a right above a builder's
     * (no grant of harm, server administration or code through a click), never to owners (they
     * hold everything). A wider grant of the same right replaces a narrower one. Returns null, or why not.
     */
    public synchronized String grantKind(Node node, Role role, long until, String by) {
        if (!grantable(node.id())) return node.key() + " is above a builder's rights: never granted to a role by a click";
        if (!toRole(role)) return "a right is granted to a role between member and admin";
        if (role.atLeast(node.defaultRole())) return role.id() + " already holds " + node.key();
        kinds.rows.put(node.id(), new KindGrant(node.id(), role, until, by));
        kinds.changed();
        return null;
    }

    /** Take a kind grant back; true if there was one. */
    public synchronized boolean clearKind(Node node) {
        return clearKey(node.id());
    }

    /** Take a grant back by its key (a node id, or {@code effect:<kind>}); true if there was one. */
    public synchronized boolean clearKey(String key) {
        if (kinds.rows.remove(key) == null) return false;
        kinds.changed();
        return true;
    }

    /** The key of an effect kind's grant in {@code kind-grants.json} (beside the node ids). */
    public static final String EFFECT = "effect:";

    /**
     * Effect kinds never given to a role by a click, whatever a profile says ({@code Kinds.Trait.NEVER_GRANTED}:
     * harm to others, the world's rules, server administration, code, unclassified mod commands, a map reset, stopping
     * the server, making an operator). The rest are given only where some role up to a builder holds
     * them in the world's profile ({@code EffectDecisions.decide} checks that).
     */
    public static final Set<String> NEVER_GRANTED = Kinds.ALL.stream()
            .filter(k -> k.is(Kinds.Trait.NEVER_GRANTED))
            .map(Kinds.Kind::id).collect(Collectors.toUnmodifiableSet());

    /** Give effect {@code kind} to {@code role} and above until {@code until} (0: always). Returns null, or why not. */
    public synchronized String grantEffect(String kind, Role role, long until, String by) {
        return grantEffects(List.of(kind), role, until, by);
    }

    /** Give every one of {@code kindsToGive}, or none of them (one ask's kinds). Returns null, or why not. */
    public synchronized String grantEffects(List<String> kindsToGive, Role role, long until, String by) {
        for (String kind : kindsToGive) {
            if (!Profiles.KINDS.contains(kind)) return kind + " is never granted to a role by a click";
            // Principle 2: no hard-wired ban, so the refusal names where the owner lifts it (a profile's role kinds).
            if (NEVER_GRANTED.contains(kind)) return kind + " is never granted to a role by a click: the owner lifts it in their copy of"
                    + " the world's profile (file path profiles/<name>.toml, that role's kinds)";
        }
        if (!toRole(role)) return "a right is granted to a role between member and admin";
        for (String kind : kindsToGive) kinds.rows.put(EFFECT + kind, new KindGrant(EFFECT + kind, role, until, by));
        kinds.changed();
        return null;
    }

    /** The roles that ended after {@code from}, up to {@code to}: a row stays until the next write, so a restart finds it too. */
    public Map<UUID, Grant> ended(long from, long to) {
        Map<UUID, Grant> out = new java.util.LinkedHashMap<>();
        grants.rows.forEach((id, g) -> {
            if (g.until() > from && g.until() <= to) out.put(id, g);
        });
        return out;
    }

    /** The rights given to a role that ended then. */
    public List<KindGrant> liftsEnded(long from, long to) {
        return kinds.rows.values().stream().filter(g -> g.until() > from && g.until() <= to).toList();
    }

    /** The live roles given to players. */
    public Map<UUID, Grant> given() {
        long now = clockMillis.getAsLong();
        Map<UUID, Grant> out = new java.util.LinkedHashMap<>();
        grants.rows.entrySet().stream().filter(e -> e.getValue().live(now)).sorted(Comparator.comparing(e -> e.getValue().name())).forEach(e -> out.put(e.getKey(), e.getValue()));
        return out;
    }

    /** The live granted role of a player, or null. */
    public Role of(UUID player) {
        Grant g = grant(player);
        return g != null ? g.role() : null;
    }

    public Grant grant(UUID player) {
        return grants.live(player);
    }

    /** Duration text such as {@code 3h}, {@code 30m}, {@code 2d}, {@code 1h30m}; null for an unparseable text. */
    public static Duration parse(String text) {
        Matcher m = DURATION.matcher(text.toLowerCase(Locale.ROOT));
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
     * The granter whose own grant here bounds what they give, or null: only when that grant is what makes them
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
     * As {@link #set}, ending at {@code until} (milliseconds since the epoch; 0: until cleared). A granter whose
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
        if (role == null) grants.rows.remove(player);
        else grants.rows.put(player, new Grant(role, until, name, by));
        grants.changed();
        return null;
    }
}
