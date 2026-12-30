package ua.zentix.almighty.policy;

import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.Platform;

import java.util.Map;
import java.util.UUID;
import java.util.function.Supplier;

/**
 * The {@link Node}s as the loader's permission nodes ({@code almighty.<id>}; NeoForge's permission API, on Fabric
 * lucko's fabric-permissions-api), so the server's permission handler decides for players: LuckPerms (groups, temporary grants) when installed, otherwise each node's default resolver, which
 * answers from the role ladder: owners from the policy (verified UUIDs only), operators of level 3+ as admins, level 2
 * as builders, every other verified player at the preset's player role (member on friends, guest otherwise),
 * unverified players as guests.
 */
public final class Nodes {
    /** The running server and its policy; null between servers (the resolver then answers false). */
    private static volatile MinecraftServer server;
    private static volatile Supplier<Policy> policy = Policy::defaults;
    /** Op levels and online players, copied on the server thread once a second (bridge threads read only these). */
    private static volatile Map<UUID, Integer> ops = Map.of();
    private static volatile Map<UUID, ServerPlayer> online = Map.of();
    /** Names of the players online now, and of every player seen since the server started (refusals name deciders). */
    private static volatile Map<UUID, String> names = Map.of();
    private static final Map<UUID, String> seen = new java.util.concurrent.ConcurrentHashMap<>();
    /** False in single-player and LAN worlds (nobody but the host to ask). */
    private static volatile boolean dedicated = true;

    /** Server thread: refresh the snapshots the gate reads from bridge threads. */
    public static void refresh(MinecraftServer s) {
        // The whole ops list, whoever is online: work an operator asked for goes on with their level while they are away
        // (#693), and a /deop reaches it within the second.
        Map<UUID, Integer> o = new java.util.HashMap<>(Mc.opLevels(s));
        Map<UUID, ServerPlayer> p = new java.util.HashMap<>();
        for (ServerPlayer sp : Logins.players(s)) {
            p.put(sp.getUUID(), sp);
            int level = Mc.opLevel(s, sp.getGameProfile());
            if (level > 0) o.put(sp.getUUID(), level);
        }
        ops = Map.copyOf(o);
        online = Map.copyOf(p);
        Map<UUID, String> n = new java.util.HashMap<>();
        p.forEach((id, sp) -> n.put(id, Mc.name(sp.getGameProfile())));
        names = Map.copyOf(n);
        seen.putAll(n);
        // A single-player or LAN world (the integrated server); GameTest's server stands in for a dedicated one.
        dedicated = s.isDedicatedServer() || s instanceof net.minecraft.gametest.framework.GameTestServer;
    }

    /** What the permission plugin says about players who are away ({@link PluginValues}). */
    private static final OfflineAnswers<PluginValues> AWAY = OfflineAnswers.background();

    /** A player leaves: keep what the plugin says about them now, so nothing they asked for waits for its storage (server thread). */
    public static void left(ServerPlayer p) {
        if (plugin()) AWAY.put(p.getUUID(), Policies.CHANGES.get(), PluginValues.ask(p.getUUID(), p));
    }

    private static boolean plugin() {
        return Platform.present() && Platform.get().permissionPlugin();
    }

    /** The plugin's last answer for a player who is away; its value null: none, or no plugin. Never waits. */
    private static OfflineAnswers.Answer<PluginValues> away(UUID id) {
        PluginValues reading = PluginValues.reading(id);
        if (reading != null) return new OfflineAnswers.Answer<>(reading, true);
        if (!plugin()) return new OfflineAnswers.Answer<>(null, true);
        return AWAY.get(id, Policies.CHANGES.get(), () -> PluginValues.ask(id, null));
    }

    /**
     * Whether a player's rights can be read now: online, or away with no permission plugin or one that has answered for
     * them. Until it has (after a restart), {@link Gate#rights} refuses their calls and they hold nothing it could deny.
     */
    public static boolean known(UUID id) {
        if (online.containsKey(id)) return true;
        var a = away(id);
        return a.current() || a.value() != null;
    }

    /**
     * What the plugin says of a node or kind for a player who is away; null: nothing, the ladder or the profile decides. No
     * answer yet is a "no", and a last known "no" holds while a policy or role change has it asked again: never wider than
     * the plugin said.
     */
    private static Boolean away(UUID id, java.util.function.Function<PluginValues, Boolean> of) {
        var a = away(id);
        if (a.value() == null) return a.current() ? null : Boolean.FALSE;
        Boolean last = of.apply(a.value());
        return a.current() || Boolean.FALSE.equals(last) ? last : null;
    }

    /** A player's name from the snapshots (online now, or seen since the server started), or null; any thread. */
    public static String nameOf(UUID id) {
        String n = names.get(id);
        return n != null ? n : seen.get(id);
    }

    /** Who came under exactly this name since the server started; any thread. */
    public static java.util.Set<UUID> seenAs(String name) {
        return seen.entrySet().stream().filter(e -> e.getValue().equals(name)).map(Map.Entry::getKey).collect(java.util.stream.Collectors.toSet());
    }

    /** Tests: the online names and op levels the snapshots would hold, and whether the server is dedicated. */
    static void snapshot(Map<UUID, String> onlineNames, Map<UUID, Integer> opLevels, boolean isDedicated) {
        names = Map.copyOf(onlineNames);
        seen.putAll(onlineNames);
        ops = Map.copyOf(opLevels);
        dedicated = isDedicated;
    }

    /**
     * F10: who online may decide a request for {@code node} at once (any thread, snapshots and the permission handler):
     * the owners online, and the admins online who hold that node and {@code approve}. Never {@code except}.
     */
    public static java.util.List<String> onlineDeciders(Node node, UUID except) {
        return onlineDeciders(node, Role.ADMIN, except);
    }

    /** The same, admins only from role {@code needed} up (a right by effect whose lowest holder is higher). */
    public static java.util.List<String> onlineDeciders(Node node, Role needed, UUID except) {
        java.util.List<Map.Entry<UUID, String>> all = new java.util.ArrayList<>(names.entrySet());
        all.sort(Map.Entry.comparingByValue(String.CASE_INSENSITIVE_ORDER));
        java.util.List<String> owners = new java.util.ArrayList<>(), admins = new java.util.ArrayList<>();
        for (var e : all) {
            UUID id = e.getKey();
            if (id.equals(except) || !Identity.verified(id)) continue;
            Role r = role(id);
            if (r == Role.OWNER) owners.add(e.getValue());
            else if (r.atLeast(Role.ADMIN) && r.atLeast(needed) && holds(id, node) && holds(id, Node.APPROVE)) admins.add(e.getValue());
        }
        owners.addAll(admins);
        return owners;
    }

    /** Whether this is a dedicated server (false: single-player or LAN, the host alone decides). */
    public static boolean dedicated() {
        return dedicated;
    }

    /**
     * F10: who could give a player a right whose role is {@code needed} (any thread, from the snapshots): the
     * policy's owners (names when seen since start; null for one never seen), and, for rights an admin may grant on
     * the ladder ({@code /almighty role}: only below admin), the admins online. Never {@code except} (the asker).
     */
    public static java.util.List<String> deciders(Role needed, UUID except) {
        java.util.LinkedHashSet<String> out = new java.util.LinkedHashSet<>();
        boolean unnamedOwner = false;
        for (UUID owner : policy.get().owners()) {
            if (owner.equals(except)) continue;
            String n = names.getOrDefault(owner, seen.get(owner));
            if (n != null) out.add(n);
            else unnamedOwner = true;
        }
        if (needed.compareTo(Role.ADMIN) < 0) {
            java.util.List<Map.Entry<UUID, String>> admins = new java.util.ArrayList<>(names.entrySet());
            admins.sort(Map.Entry.comparingByValue(String.CASE_INSENSITIVE_ORDER));
            for (var e : admins) if (!e.getKey().equals(except) && role(e.getKey()).atLeast(Role.ADMIN)) out.add(e.getValue());
        }
        java.util.List<String> list = new java.util.ArrayList<>(out);
        if (unnamedOwner) list.add(null);
        return list;
    }

    /** Whether a name is an online player's (from the snapshot; any thread). */
    public static boolean online(String name) {
        for (ServerPlayer p : online.values()) if (Mc.name(p.getGameProfile()).equalsIgnoreCase(name)) return true;
        return false;
    }

    /**
     * G133: whether {@code name} means this player alone: every online player the game matches it to (names match in
     * any case, and offline-mode servers may hold case twins) is them; with none online, their own name in any case.
     * Any thread (the snapshot).
     */
    public static boolean isSelf(UUID player, String playerName, String name) {
        if (name == null || player == null) return false;
        boolean any = false;
        for (ServerPlayer p : online.values()) {
            if (!Mc.name(p.getGameProfile()).equalsIgnoreCase(name)) continue;
            if (!p.getUUID().equals(player)) return false;
            any = true;
        }
        return any || name.equalsIgnoreCase(playerName);
    }

    /** Extra roles (the ladder of step 9: {@code /almighty role}); none yet. */
    private static volatile java.util.function.Function<UUID, Role> granted = id -> null;

    private Nodes() {}

    /** A node's default answer for a player when no permission plugin decides: the role ladder. */
    public static boolean byDefault(UUID id, Node n) {
        return roleHolds(role(id), n);
    }

    /** Rights given to whole roles by the owner's answers (F10, {@code Roles.kindHeld}); none until the server sets it. */
    private static volatile java.util.function.BiPredicate<Node, Role> kindGrants = (n, r) -> false;

    public static void kindGrants(java.util.function.BiPredicate<Node, Role> grants) {
        kindGrants = grants;
    }

    /**
     * Whether a role holds a node on the ladder: its default role, or a kind grant to that role (F10). Precedence as
     * the design: an explicit permission plugin value is asked first ({@link #holds}); this is the default below it.
     */
    public static boolean roleHolds(Role role, Node n) {
        return role.atLeast(n.defaultRole()) || kindGrants.test(n, role);
    }

    public static void start(MinecraftServer s, Supplier<Policy> p) {
        server = s;
        policy = p;
    }

    /**
     * A permission handler standing in for the server's (GameTest: the LuckPerms path without LuckPerms): answers
     * {@code true}/{@code false} for a player and node, or null to fall through to the server's handler.
     */
    public interface Handler {
        Boolean get(UUID player, Node node);

        /** The answer with the {@code almighty:zone} context set to {@code zone}; null: none. */
        default Boolean getIn(UUID player, Node node, String zone) {
            return null;
        }

        /** The integer node {@code almighty.quota.<counter>}; null: the policy's value. */
        default Integer quota(UUID player, String counter) {
            return null;
        }

        /** The option {@code almighty.role} (LuckPerms meta); null: unset. */
        default String role(UUID player) {
            return null;
        }

        /** The integer option {@code almighty.max_level}; null: unset. */
        default Integer maxLevel(UUID player) {
            return null;
        }

        /** The explicit value of the effect kind's node {@code almighty.kind.<kind>}; null: unset. */
        default Boolean kind(UUID player, String kind) {
            return null;
        }
    }

    /** Effect kinds that are permission nodes {@code almighty.kind.<kind>} (F15): every profile kind but {@code mods}. */
    public static final java.util.List<String> KIND_NODES = Profiles.KINDS.stream().filter(k -> !k.equals("mods")).toList();

    /** The profile's default for a player and kind (the node's default resolver); set by the server. */
    private static volatile java.util.function.BiPredicate<UUID, String> kindDefault = (id, k) -> false;

    public static void kindDefault(java.util.function.BiPredicate<UUID, String> d) {
        kindDefault = d;
    }

    /** The profile's default for {@code kind} at the player's role (a permission node's default answer). */
    public static boolean kindByDefault(UUID id, String kind) {
        return kindDefault.test(id, kind);
    }

    private static volatile Handler handler;

    public static void handler(Handler h) {
        handler = h;
    }

    public static void granted(java.util.function.Function<UUID, Role> roles) {
        granted = roles;
    }

    public static void stop(MinecraftServer s) {
        if (server == s) {
            server = null;
            host = null;
            kindDefault = (id, k) -> false;
        }
    }

    /** The host of a single-player world on the singleplayer profile (F16): the owner of their own game. */
    private static volatile UUID host;

    /** The single-player host (F16), or null. */
    public static UUID host() {
        return host;
    }

    /** The host's name when seen since start, or null. */
    public static String hostName() {
        UUID h = host;
        return h == null ? null : names.getOrDefault(h, seen.get(h));
    }

    public static void host(UUID id) {
        host = id;
    }

    /** A player's role on the ladder (the default answer when no permission plugin decides). */
    public static Role role(UUID id) {
        return role(id, true);
    }

    /**
     * G112: the role {@code id} holds without their own {@code roles.json} grant (owner, plugin, preset, op level): a
     * time-bound grant bounds what they give only when that grant is what makes their role.
     */
    public static Role roleWithoutGrant(UUID id) {
        return role(id, false);
    }

    private static Role role(UUID id, boolean withGrant) {
        if (id.equals(host)) return Role.OWNER;
        Policy p = policy.get();
        boolean verified = Identity.verified(id);
        if (verified && p.owners().contains(id)) return Role.OWNER;
        // F15: a permission plugin's option almighty.role (LuckPerms meta) is the role, below owner, for a verified player.
        Role explicit = verified ? explicitRole(id) : null;
        if (explicit != null) return Role.min(explicit, Role.ADMIN);
        Role best = verified ? p.preset().playerRole() : Role.GUEST;
        Role extra = withGrant ? granted.apply(id) : null;
        if (extra != null && verified && extra.compareTo(best) > 0) best = Role.min(extra, Role.ADMIN);
        Integer level = verified ? opLevel(id) : null;
        if (level != null) {
            Role byOp = level >= 3 ? Role.ADMIN : level == 2 ? Role.BUILDER : Role.MEMBER;
            if (byOp.compareTo(best) > 0) best = byOp;
        }
        return best;
    }

    /**
     * An operator's level, or null: not one, or away and never yet answered for by the permission plugin, which may say
     * they are less than an admin. Any thread.
     */
    private static Integer opLevel(UUID id) {
        Integer level = ops.get(id);
        return level != null && (online.containsKey(id) || !plugin() || away(id).value() != null) ? level : null;
    }

    /** The plugin's option {@code almighty.<key>} for a player, online or away. */
    private static String option(UUID id, String key, java.util.function.Function<PluginValues, String> away) {
        ServerPlayer player = server == null ? null : online.get(id);
        if (player != null) return Platform.present() ? Platform.get().option(id, player, key) : null;
        PluginValues v = away(id).value();
        return v == null ? null : away.apply(v);
    }

    /** The handler's {@code almighty.role} for a player; null when unset or unknown. */
    private static Role explicitRole(UUID id) {
        Handler h = handler;
        String v = h == null ? null : h.role(id);
        if (v == null) v = option(id, "role", PluginValues::role);
        return v == null || v.isBlank() ? null : Role.parse(v);
    }

    /**
     * F15: the handler's integer option {@code almighty.max_level} for a verified player below owner, at most 3
     * (level 4 is the owner's); null when unset: the profile's role decides.
     */
    public static Integer maxLevel(UUID id) {
        if (id == null || !Identity.verified(id) || role(id) == Role.OWNER) return null;
        Handler h = handler;
        Integer v = h == null ? null : h.maxLevel(id);
        if (v == null) {
            String s = option(id, "max_level", PluginValues::maxLevel);
            if (s != null && !s.isBlank()) {
                try {
                    v = Integer.parseInt(s.strip());
                } catch (NumberFormatException e) {
                    v = null;
                }
            }
        }
        return v == null || v < 0 ? null : Math.min(v, 3);
    }

    /**
     * F15: the explicit value of the node {@code almighty.kind.<kind>} for a verified player below owner (a permission
     * plugin's), or null: unset, an owner, an unverified player, or a kind with no node.
     */
    public static Boolean kindValue(UUID id, String kind) {
        if (id == null || !KIND_NODES.contains(kind) || !Identity.verified(id) || role(id) == Role.OWNER) return null;
        Handler h = handler;
        Boolean v = h == null ? null : h.kind(id, kind);
        if (v != null) return v;
        ServerPlayer player = server == null ? null : online.get(id);
        if (player != null) return Platform.present() ? Platform.get().kind(id, player, kind) : null;
        return away(id, a -> a.kinds().get(kind));
    }

    /**
     * G55 (principle 7): what a permission plugin gives the verified players online, below owner, that concerns others:
     * an explicit {@code almighty.kind.others.*} the profile would not give their role, and a {@link
     * ua.zentix.almighty.policy.rights.RightsView#PROTECTING} node the ladder would not give them. A plugin's values are
     * read per player, never compiled into rows, so the honest cheap reading is the players online now (a group's grant
     * shows once a member is on): about 8 lookups per player, on the server thread at join and {@code whoami}. Each as
     * {class "others", kind, who ("player A, B"), source}, one per kind; never {@code except} (their own grants concern
     * others, not them).
     */
    public static java.util.List<String[]> pluginLifts(UUID except) {
        java.util.Map<String, java.util.List<Map.Entry<UUID, String>>> byKind = liftsNow();
        java.util.List<String[]> out = new java.util.ArrayList<>();
        byKind.forEach((kind, holders) -> {
            java.util.List<String> sorted = holders.stream().filter(e -> !e.getKey().equals(except)).map(Map.Entry::getValue).sorted().toList();
            if (sorted.isEmpty()) return;
            String listed = sorted.size() <= 5 ? String.join(", ", sorted)
                    : String.join(", ", sorted.subList(0, 5)) + " and " + (sorted.size() - 5) + " more";
            out.add(new String[]{"others", kind, "player " + listed, "permission plugin"});
        });
        return out;
    }

    /** What the plugin lifts for each verified player online, read at most once a second (joins in a burst share it). */
    private static volatile java.util.Map<String, java.util.List<Map.Entry<UUID, String>>> lifts = Map.of();
    private static volatile long liftsAt = Long.MIN_VALUE;
    private static volatile Object liftsKey = null;

    private static java.util.Map<String, java.util.List<Map.Entry<UUID, String>>> liftsNow() {
        long now = System.currentTimeMillis();
        // A new snapshot of who is online (or another handler) reads again at once; otherwise once a second.
        Object key = java.util.List.of(names, java.util.Objects.requireNonNullElse(handler, ""));
        if (key.equals(liftsKey) && now - liftsAt < 1000) return lifts;
        java.util.Map<String, java.util.List<Map.Entry<UUID, String>>> byKind = new java.util.LinkedHashMap<>();
        for (Map.Entry<UUID, String> e : names.entrySet()) {
            UUID id = e.getKey();
            if (!Identity.verified(id)) continue;
            Role role = role(id);
            if (role == Role.OWNER) continue;
            for (String kind : KIND_NODES) {
                if (kind.startsWith("others.") && Boolean.TRUE.equals(kindValue(id, kind)) && !kindByDefault(id, kind)) {
                    byKind.computeIfAbsent(kind, k -> new java.util.ArrayList<>()).add(e);
                }
            }
            for (Node n : ua.zentix.almighty.policy.rights.RightsView.PROTECTING) {
                if (!roleHolds(role, n) && holds(id, n)) byKind.computeIfAbsent(n.id(), k -> new java.util.ArrayList<>()).add(e);
            }
        }
        lifts = byKind;
        liftsAt = now;
        liftsKey = key;
        return byKind;
    }

    /** The node a rights-table kind {@code node:<id>} names, or null. */
    public static Node node(String kind) {
        if (!kind.startsWith(ua.zentix.almighty.policy.rights.RightsCompiler.NODE)) return null;
        String id = kind.substring(ua.zentix.almighty.policy.rights.RightsCompiler.NODE.length());
        for (Node n : Node.values()) if (n.id().equals(id)) return n;
        return null;
    }

    /**
     * The permission handler's answers as the rights table's per-player rows (E2.2, ADR-1: LuckPerms stays a source):
     * a node is {@code holds} (the handler, the offline query, else the ladder: the same answer the gate read before),
     * an effect kind its node's explicit value, {@code almighty:zone} grants, quotas and {@code max_level}.
     */
    public static ua.zentix.almighty.policy.rights.RightsTable.Live live(java.util.function.BiPredicate<UUID, Node> holds) {
        return new ua.zentix.almighty.policy.rights.RightsTable.Live() {
            public Boolean value(UUID player, String kind) {
                Node n = node(kind);
                if (n != null) return holds.test(player, n);
                return kindValue(player, kind);
            }

            public boolean valueIn(UUID player, String kind, String zone) {
                Node n = node(kind);
                return n != null && holdsIn(player, n, zone);
            }

            public Integer quota(UUID player, String counter) {
                return quotaValue(player, counter);
            }

            public Integer maxLevel(UUID player) {
                return Nodes.maxLevel(player);
            }
        };
    }

    /**
     * Whether a player holds every right an agent at this trust floor has unasked: each node the floor's role holds,
     * and its command permission level (as {@code EffectDecisions.commandAs}: max of op level and role level). Only such a
     * player may reach the agent (plan 4.2: the floor is the rights of the least-trusted player whose text can reach
     * it), so acting on a message unasked never gives its author more than they may do themselves. Any thread: the
     * snapshots and the permission handler, as the gate reads them; it never waits for a player who is away.
     */
    public static boolean covers(UUID id, Role floor) {
        for (Node n : Node.values()) if (!n.playerOnly() && roleHolds(floor, n) && !holds(id, n)) return false;
        Integer op = Identity.verified(id) ? opLevel(id) : null;
        int level = Math.max(op == null ? 0 : op, role(id).commandLevel());
        return level >= floor.commandLevel();
    }

    /** The current policy (the gate's; any thread). */
    public static Policy policy() {
        return policy.get();
    }

    /**
     * Whether a verified player holds {@code node} in zone {@code zone} by a grant scoped to it: the permission
     * handler's answer with the dynamic context {@code almighty:zone=<zone>} (plan 4.3; LuckPerms: {@code /lp user Bob
     * permission set almighty.build true almighty:zone=arena}). Without a handler there are no scoped grants. Any thread.
     */
    public static boolean holdsIn(UUID id, Node node, String zone) {
        if (!Identity.verified(id)) return false;
        Handler h = handler;
        Boolean forced = h == null ? null : h.getIn(id, node, zone);
        if (forced != null) return forced;
        ServerPlayer player = server == null ? null : online.get(id);
        Boolean v = Platform.present() && player != null ? Platform.get().permissionIn(id, player, node, zone) : null;
        return Boolean.TRUE.equals(v);
    }

    /**
     * A player's hourly limit for {@code counter} ({@code build_blocks}, {@code give_items}): the permission handler's
     * integer node {@code almighty.quota.<counter>} (LuckPerms meta) for a verified player, else
     * {@code fallback} (the policy's {@code [quotas]}). Any thread.
     */
    public static long quota(UUID id, String counter, long fallback) {
        Integer v = quotaValue(id, counter);
        return v != null ? Math.max(0, v) : fallback;
    }

    /** The handler's {@code almighty.quota.<counter>} for a verified player, or null when unset. */
    public static Integer quotaValue(UUID id, String counter) {
        if (id == null || !Identity.verified(id)) return null;
        Handler h = handler;
        Integer forced = h == null ? null : h.quota(id, counter);
        if (forced != null) return forced;
        ServerPlayer player = server == null ? null : online.get(id);
        if (player != null) return Platform.present() ? Platform.get().quota(id, player, counter) : null;
        PluginValues a = away(id).value();
        return a == null ? null : a.quotas().get(counter);
    }

    /**
     * Whether a player holds a node: the permission handler's answer, for one who is away the last it gave
     * ({@link PluginValues}): never waited for.
     */
    public static boolean holds(UUID id, Node node) {
        // An owner is the owner whatever a plugin says; an unverified identity (anyone can claim an offline name) is a
        // guest whatever a plugin says; everyone else is the handler's to decide.
        Role ladder = role(id);
        if (ladder == Role.OWNER) return true;
        // Kind grants (F10) never reach an unverified name: the owner gave the right to people, not to claims.
        if (!Identity.verified(id)) return Role.GUEST.atLeast(node.defaultRole());
        Handler h = handler;
        Boolean forced = h == null ? null : h.get(id, node);
        if (forced != null) return forced;
        ServerPlayer player = server == null ? null : online.get(id);
        Boolean v = null;
        // No platform (unit tests), no handler yet, or nodes not gathered: the ladder answers.
        if (player != null) v = Platform.present() ? Platform.get().permission(id, player, node) : null;
        else v = away(id, a -> a.nodes().get(node));
        return v != null ? v : roleHolds(ladder, node);
    }
}
