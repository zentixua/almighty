package ua.zentix.almighty.policy;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * The owner's policy, {@code config/almighty/policy.toml} (plan 4.5): the single source of truth for who the owners
 * are, which preset applies and how far each agent may go. Parsed strictly: every mistake is reported with its key,
 * and a bad file never replaces a good policy ({@link Policies}).
 */
public record Policy(Preset preset, Set<UUID> owners, Identity.Mode identity, Map<String, AgentRules> agents, Safety safety,
                     Map<String, Zone> zones, Limits limits, java.time.ZoneId timezone, int version) {

    /**
     * {@code [zones.<name>]} (plan 4.7): a box in a dimension where some nodes are denied below owner ({@code deny}),
     * or where the agent may use some nodes on its own initiative even above its floor ({@code agent_may}, its arena).
     */
    public record Zone(String name, String dim, int[] from, int[] to, Set<String> deny, Set<String> agentMay) {
        /** Nodes a zone can deny: those whose methods check their box against zones. */
        public static final Set<String> DENIABLE = Set.of("build", "area", "bots", "bots.admin", "command");
        /** Nodes a zone can open to the agent's own initiative: methods with a known box ({@code Gate.ZONED}). */
        public static final Set<String> MAY = Set.of("build", "area", "bots", "bots.admin");

        /** Whether this zone denies {@code node}: listed, or under a listed node ({@code bots} denies {@code bots.admin}). */
        public boolean denies(Node node) {
            for (String d : deny) if (node.id().equals(d) || node.id().startsWith(d + ".")) return true;
            return false;
        }

        /**
         * Whether any of these zones denies building, commands or an effect kind, or lets the agent use a kind, anywhere (commands then have their
         * coordinates checked, and an execute that moves where it runs is refused: its places are not known first).
         */
        public static boolean guards(java.util.Collection<Zone> zones) {
            for (Zone z : zones) {
                if (z.deny.contains("build") || z.deny.contains("command")) return true;
                for (String d : z.deny) if (Profiles.KINDS.contains(d)) return true;
                // An arena's kinds too: a command granted there by kind must not move out of it (execute at/as/in).
                for (String d : z.agentMay) if (Profiles.KINDS.contains(d)) return true;
            }
            return false;
        }

        /** The effect kinds this zone denies (E2.4: "no explosives at spawn"). */
        public Set<String> deniedKinds() {
            Set<String> out = new LinkedHashSet<>();
            for (String d : deny) if (Profiles.KINDS.contains(d)) out.add(d);
            return out;
        }

        /** The effect kinds the agent may on its own initiative wholly inside this zone. */
        public Set<String> mayKinds() {
            Set<String> out = new LinkedHashSet<>();
            for (String d : agentMay) if (Profiles.KINDS.contains(d)) out.add(d);
            return out;
        }

        /** Whether the box (inclusive, in {@code dim}) meets this zone. */
        public boolean meets(String dimension, int[] lo, int[] hi) {
            if (!dim.equals(dimension)) return false;
            for (int a = 0; a < 3; a++) {
                int zl = Math.min(from[a], to[a]), zh = Math.max(from[a], to[a]);
                if (hi[a] < zl || lo[a] > zh) return false;
            }
            return true;
        }

        /** Whether the box lies wholly inside this zone. */
        public boolean holds(String dimension, int[] lo, int[] hi) {
            if (!dim.equals(dimension)) return false;
            for (int a = 0; a < 3; a++) {
                if (lo[a] < Math.min(from[a], to[a]) || hi[a] > Math.max(from[a], to[a])) return false;
            }
            return true;
        }
    }

    /**
     * {@code [quotas]}: what one player's requests may take per hour below owner (plan 4.3), and per agent (plan S6,
     * F2, F12, F14): {@code callsPerMinute} bridge calls of each worker of an agent (0: no limit; VISION V21: one token
     * may carry many workers), {@code agentCallsPerMinute} of all its workers together (absent: {@value #AGENT_FACTOR}×
     * the worker's; 0: no limit), {@code botMinutes} minutes its bots may be online per hour when spawned below owner.
     * {@code summons}: entities one player's requests may summon per hour below owner (feedback F2), on every path
     * ({@code summon}, {@code execute summon}).
     */
    public record Limits(long buildBlocks, long giveItems, long callsPerMinute, long botMinutes, long summons, long agentCallsPerMinute) {
        /** The agent's ceiling when the file sets none: room for a dispatcher and its workers at full pace. */
        public static final int AGENT_FACTOR = 20;
        public static final Limits DEFAULT = new Limits(50_000, 128, 1200, 240, 300, 1200L * AGENT_FACTOR);

        static final Set<String> KEYS = Set.of("build_blocks", "give_items", "calls_per_minute", "bot_minutes", "summons",
                "agent_calls_per_minute");

        /** Whether any limit here is larger than in {@code old} (0 calls per minute is no limit). */
        boolean wider(Limits old) {
            return buildBlocks > old.buildBlocks || giveItems > old.giveItems || botMinutes > old.botMinutes || summons > old.summons
                    || calls(callsPerMinute) > calls(old.callsPerMinute)
                    || calls(agentCallsPerMinute) > calls(old.agentCallsPerMinute);
        }

        private static long calls(long perMinute) {
            return perMinute == 0 ? Long.MAX_VALUE : perMinute;
        }
    }

    /**
     * {@code [safety]}: {@code ask_admin}, the only kinds of request that may reach an admin when the requester lacks the
     * right (plan 4.8; empty: none); {@code confirm_first}, what the requesting player must still confirm though allowed
     * (the only requester question, E1.5): an effect kind ({@code others.move}, {@code world.rules}), a method
     * ({@code build}) or, as written before kinds, a command name ({@code tp}; warned).
     */
    public record Safety(Set<String> askAdmin, Set<String> confirmFirst, boolean privacyNotice) {
        public static final Safety NONE = new Safety(Set.of(), Set.of(), true);
    }

    /** How much other players' text reaches the agents, which fixes their trust floor (plan 4.2). */
    public enum Preset {
        /** Only owners address the agents: the floor is the ceiling (the behaviour before policies existed). */
        PRIVATE,
        /** Friends' server: verified players' text reaches the agent, so without a request it acts as a member. */
        FRIENDS,
        /** Public server: without a request the agent acts as a guest. */
        PUBLIC;

        public String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** The role a verified player without any grant has. */
        public Role playerRole() {
            return this == FRIENDS ? Role.MEMBER : Role.GUEST;
        }
    }

    /**
     * {@code [agents.<name>]}: {@code ceiling}, {@code floor}, and the MCP defaults for that agent's connections
     * ({@code profile} full or compact, {@code images}); null: unset (the URL's {@code ?profile=}, {@code ?images=} or
     * the defaults decide).
     */
    /** {@code allowFrom}: addresses the agent's token is accepted from; empty: any (plan 9.1, F1). */
    public record AgentRules(Role ceiling, Role floor, String profile, Boolean images, List<AddressRange> allowFrom) {
        public AgentRules(Role ceiling, Role floor) {
            this(ceiling, floor, null, null, List.of());
        }

        public AgentRules(Role ceiling, Role floor, String profile, Boolean images) {
            this(ceiling, floor, profile, images, List.of());
        }

        /** Whether the agent's token is accepted from {@code address}. */
        public boolean allows(String address) {
            if (allowFrom.isEmpty()) return true;
            for (AddressRange r : allowFrom) if (r.contains(address)) return true;
            return false;
        }
    }

    /** Whether {@code agent}'s token is accepted from {@code address} ({@code [agents.<name>] allow_from}). */
    public boolean allowsFrom(String agent, String address) {
        AgentRules r = agents.get(agent);
        return r == null || r.allows(address);
    }

    /** The agent's MCP profile from the policy, or null when unset. */
    public String profile(String agent) {
        AgentRules r = agents.get(agent);
        return r == null ? null : r.profile();
    }

    /** Whether the agent's MCP connections get images, from the policy; null when unset. */
    public Boolean images(String agent) {
        AgentRules r = agents.get(agent);
        return r == null ? null : r.images();
    }

    /** Ceiling of an agent the file does not list: the default agent may do everything an owner may, others less. */
    public static Role defaultCeiling(String agent) {
        return agent.equals("gm") ? Role.OWNER : Role.ADMIN;
    }

    public Role ceiling(String agent) {
        AgentRules r = agents.get(agent);
        return r != null && r.ceiling != null ? r.ceiling : defaultCeiling(agent);
    }

    /** The trust floor: the rights of the least-trusted player whose text can reach the agent, never above its ceiling. */
    public Role floor(String agent) {
        Role ceiling = ceiling(agent);
        AgentRules r = agents.get(agent);
        if (r != null && r.floor != null) return Role.min(r.floor, ceiling);
        return switch (preset) {
            case PRIVATE -> ceiling;
            case FRIENDS -> Role.min(Role.MEMBER, ceiling);
            case PUBLIC -> Role.GUEST;
        };
    }

    /**
     * The policy when the file exists but cannot be used at startup (no last good policy): public, every agent at
     * guest. A typo must never open the server wider than the owner chose.
     */
    public static Policy lockdown() {
        return new Policy(Preset.PUBLIC, Set.of(), Identity.Mode.AUTO, Map.of(), Safety.NONE, Map.of(), Limits.DEFAULT, java.time.ZoneId.systemDefault(), 1);
    }

    /** The policy when the file has nothing to say: private, no owners, every agent at its default ceiling. */
    public static Policy defaults() {
        return new Policy(Preset.PRIVATE, Set.of(), Identity.Mode.AUTO, Map.of(), Safety.NONE, Map.of(), Limits.DEFAULT, java.time.ZoneId.systemDefault(), 1);
    }

    public static final class Invalid extends Exception {
        public Invalid(String message) {
            super(message);
        }
    }

    /** Parse the file's text; every error names its key. */
    public static Policy parse(String toml) throws Invalid {
        Config c;
        try {
            c = new TomlParser().parse(toml);
        } catch (RuntimeException e) {
            throw new Invalid("not valid TOML: " + e.getMessage());
        }
        List<String> errors = new ArrayList<>();
        Set<String> known = Set.of("preset", "owners", "identity", "timezone", "agents", "safety", "zones", "quotas", "version");
        for (Config.Entry entry : c.entrySet()) if (!known.contains(entry.getKey())) errors.add("unknown key " + entry.getKey());
        // Schema version (plan F7): absent = 1. A file from a newer Almighty is refused with the reason, so the last
        // good policy stays instead of a newer file being half understood. Older schemas would be migrated here,
        // before reading; schema 1 is the first, so there is nothing to migrate yet.
        Object version = c.get("version");
        int schema = 1;
        if (version instanceof Number n && n.doubleValue() == Math.floor(n.doubleValue()) && n.intValue() >= 1) schema = n.intValue();
        if (version != null) {
            if (!(version instanceof Number n) || n.doubleValue() != Math.floor(n.doubleValue()) || n.intValue() < 1) {
                errors.add("version: a whole number from 1, not " + version);
            } else if (n.intValue() > VERSION) {
                throw new Invalid("version " + n.intValue() + " was written by a newer Almighty (this one reads version " + VERSION
                        + "): update Almighty, or set version = " + VERSION + " and check the file");
            }
        }

        Preset preset = Preset.PRIVATE;
        Object p = c.get("preset");
        if (p != null) {
            try {
                preset = Preset.valueOf(String.valueOf(p).toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException e) {
                errors.add("preset: private, friends or public, not " + p);
            }
        }
        Set<UUID> owners = new LinkedHashSet<>();
        Object o = c.get("owners");
        if (o instanceof List<?> list) {
            for (Object x : list) {
                try {
                    owners.add(UUID.fromString(String.valueOf(x).strip()));
                } catch (IllegalArgumentException e) {
                    errors.add("owners: not a UUID: " + x + " (owners are UUIDs, not names: names can be taken by others)");
                }
            }
        } else if (o != null) {
            errors.add("owners: a list of UUIDs");
        }
        Identity.Mode identity = Identity.Mode.AUTO;
        Object id = c.get("identity");
        if (id != null) {
            try {
                identity = Identity.Mode.parse(String.valueOf(id));
            } catch (IllegalArgumentException e) {
                errors.add("identity: auto, mojang, proxy or offline, not " + id);
            }
        }
        Map<String, AgentRules> agents = new LinkedHashMap<>();
        Object a = c.get("agents");
        if (a instanceof Config table) {
            for (Config.Entry e : table.entrySet()) {
                String name = e.getKey();
                if (!(e.getValue() instanceof Config t)) {
                    errors.add("agents." + name + ": a table such as [agents." + name + "]");
                    continue;
                }
                for (Config.Entry k : t.entrySet()) {
                    if (!Set.of("ceiling", "floor", "profile", "images", "allow_from").contains(k.getKey())) errors.add("agents." + name + ": unknown key " + k.getKey());
                }
                Role ceiling = role(t.get("ceiling"), "agents." + name + ".ceiling", errors);
                Role floor = role(t.get("floor"), "agents." + name + ".floor", errors);
                if (ceiling != null && floor != null && floor.compareTo(ceiling) > 0) {
                    errors.add("agents." + name + ".floor: above its ceiling " + ceiling.id());
                }
                String profile = null;
                Object givenProfile = t.get("profile"), givenImages = t.get("images");
                if (givenProfile != null) {
                    profile = String.valueOf(givenProfile).strip().toLowerCase(Locale.ROOT);
                    if (!profile.equals("full") && !profile.equals("compact")) errors.add("agents." + name + ".profile: full or compact, not " + givenProfile);
                }
                Boolean images = null;
                if (givenImages != null) {
                    if (givenImages instanceof Boolean b) images = b;
                    else errors.add("agents." + name + ".images: true or false");
                }
                List<AddressRange> allowFrom = new ArrayList<>();
                Object from = t.get("allow_from");
                if (from instanceof List<?> list) {
                    for (Object x : list) {
                        try {
                            allowFrom.add(AddressRange.parse(String.valueOf(x)));
                        } catch (IllegalArgumentException bad) {
                            errors.add("agents." + name + ".allow_from: " + bad.getMessage());
                        }
                    }
                    if (list.isEmpty()) errors.add("agents." + name + ".allow_from: an empty list would refuse every address; leave it out for any");
                } else if (from != null) {
                    errors.add("agents." + name + ".allow_from: a list of addresses or ranges such as [\"203.0.113.7\", \"10.0.0.0/8\"]");
                }
                agents.put(name, new AgentRules(ceiling, floor, profile, images, List.copyOf(allowFrom)));
            }
        } else if (a != null) {
            errors.add("agents: tables such as [agents.gm]");
        }
        Safety safety = Safety.NONE;
        Object sf = c.get("safety");
        if (sf instanceof Config t) {
            for (Config.Entry k : t.entrySet()) {
                if (!Set.of("ask_admin", "confirm_first", "privacy_notice").contains(k.getKey())) errors.add("safety: unknown key " + k.getKey());
            }
            Object notice = t.get("privacy_notice");
            if (notice != null && !(notice instanceof Boolean)) errors.add("safety.privacy_notice: true or false");
            Set<String> confirmFirst = kinds(t.get("confirm_first"), "safety.confirm_first", errors);
            Set<String> askAdmin = kinds(t.get("ask_admin"), "safety.ask_admin", errors);
            warnCommandNames("confirm_first", confirmFirst);
            warnCommandNames("ask_admin", askAdmin);
            safety = new Safety(askAdmin, confirmFirst, !(notice instanceof Boolean b) || b);
        } else if (sf != null) {
            errors.add("safety: a table [safety]");
        }
        Map<String, Zone> zones = new LinkedHashMap<>();
        Object z = c.get("zones");
        if (z instanceof Config table) {
            for (Config.Entry e : table.entrySet()) {
                String name = e.getKey(), key = "zones." + name;
                if (!(e.getValue() instanceof Config t)) {
                    errors.add(key + ": a table such as [zones." + name + "]");
                    continue;
                }
                for (Config.Entry k : t.entrySet()) {
                    if (!Set.of("dim", "from", "to", "deny", "agent_may").contains(k.getKey())) errors.add(key + ": unknown key " + k.getKey());
                }
                String dim = t.get("dim") == null ? "minecraft:overworld" : String.valueOf(t.<Object>get("dim"));
                if (!dim.contains(":")) dim = "minecraft:" + dim;
                if (net.minecraft.resources.ResourceLocation.tryParse(dim) == null) errors.add(key + ".dim: a dimension id such as \"overworld\" or \"minecraft:the_nether\"");
                int[] from = point(t.get("from"), key + ".from", errors), to = point(t.get("to"), key + ".to", errors);
                Set<String> deny = nodes(t.get("deny"), key + ".deny", errors, Zone.DENIABLE),
                        may = nodes(t.get("agent_may"), key + ".agent_may", errors, Zone.MAY);
                if (from != null && to != null) zones.put(name, new Zone(name, dim, from, to, deny, may));
            }
        } else if (z != null) {
            errors.add("zones: tables such as [zones.spawn]");
        }
        Limits limits = Limits.DEFAULT;
        Object q = c.get("quotas");
        if (q instanceof Config t) {
            for (Config.Entry k : t.entrySet()) {
                if (!Limits.KEYS.contains(k.getKey())) errors.add("quotas: unknown key " + k.getKey());
            }
            long calls = count(t.get("calls_per_minute"), "quotas.calls_per_minute", Limits.DEFAULT.callsPerMinute(), errors);
            limits = new Limits(count(t.get("build_blocks"), "quotas.build_blocks", Limits.DEFAULT.buildBlocks(), errors),
                    count(t.get("give_items"), "quotas.give_items", Limits.DEFAULT.giveItems(), errors),
                    calls,
                    count(t.get("bot_minutes"), "quotas.bot_minutes", Limits.DEFAULT.botMinutes(), errors),
                    count(t.get("summons"), "quotas.summons", Limits.DEFAULT.summons(), errors),
                    count(t.get("agent_calls_per_minute"), "quotas.agent_calls_per_minute",
                            calls > Long.MAX_VALUE / Limits.AGENT_FACTOR ? 0 : calls * Limits.AGENT_FACTOR, errors));
        } else if (q != null) {
            errors.add("quotas: a table [quotas]");
        }
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        Object tz = c.get("timezone");
        if (tz != null) {
            try {
                zone = java.time.ZoneId.of(String.valueOf(tz));
            } catch (java.time.DateTimeException e) {
                errors.add("timezone: a zone such as \"Europe/Warsaw\" or \"UTC\", not " + tz);
            }
        }
        if (!errors.isEmpty()) throw new Invalid(String.join("; ", errors));
        return new Policy(preset, Set.copyOf(owners), identity, Map.copyOf(agents), safety, Map.copyOf(zones), limits, zone, schema);
    }

    private static int[] point(Object v, String key, List<String> errors) {
        if (!(v instanceof List<?> l) || l.size() != 3 || !l.stream().allMatch(x -> x instanceof Number)) {
            errors.add(key + ": [x, y, z]");
            return null;
        }
        return new int[]{((Number) l.get(0)).intValue(), ((Number) l.get(1)).intValue(), ((Number) l.get(2)).intValue()};
    }

    private static Set<String> nodes(Object v, String key, List<String> errors, Set<String> allowed) {
        if (v == null) return Set.of();
        if (!(v instanceof List<?> l)) {
            errors.add(key + ": a list of node names or effect kinds such as [\"build\", \"world.explosive\"]");
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object x : l) {
            String n = String.valueOf(x).strip().toLowerCase(Locale.ROOT).replaceFirst("^almighty\\.", "");
            // E2.4: an effect kind keys a zone as well as a node (the where column).
            if (Profiles.KINDS.contains(n)) {
                out.add(n);
                continue;
            }
            boolean known = false;
            for (Node node : Node.values()) if (node.id().equals(n)) known = true;
            if (!known) errors.add(key + ": no node or effect kind " + x);
            else if (!allowed.contains(n)) errors.add(key + ": " + n + " is not checked by zones (only " + String.join(", ", new java.util.TreeSet<>(allowed)) + ")");
            else out.add(n);
        }
        return Set.copyOf(out);
    }

    private static long count(Object v, String key, long fallback, List<String> errors) {
        if (v == null) return fallback;
        if (!(v instanceof Number n) || n.longValue() < 0) {
            errors.add(key + ": a number, 0 or more");
            return fallback;
        }
        return n.longValue();
    }

    /**
     * E1.5, E1.6: {@code confirm_first} and {@code ask_admin} are keyed by effect kinds (what a command does, wherever it comes from); a command name
     * written before kinds still matches that command, with a warning naming the kinds to write instead. Methods
     * ({@code build}, {@code give}) stay as they are.
     */
    private static void warnCommandNames(String key, Set<String> listed) {
        for (String k : listed) {
            if (ua.zentix.almighty.policy.effect.Effect.WORDS.containsKey(k) || isMethod(k)) continue;
            org.slf4j.LoggerFactory.getLogger(Policy.class).warn("Almighty policy: safety.{} lists \"{}\", a command name: it still"
                    + " matches that command, but an effect kind says what it means wherever it comes from (such as others.harm, world.rules;"
                    + " /almighty check <player> <command> shows a command's kind)", key, k);
        }
    }

    private static boolean isMethod(String k) {
        try {
            return Gate.node(k, new com.google.gson.JsonObject(), n -> false) != null;
        } catch (ua.zentix.almighty.bridge.RpcException | RuntimeException e) {
            return false;
        }
    }

    private static Set<String> kinds(Object v, String key, List<String> errors) {
        if (v == null) return Set.of();
        if (!(v instanceof List<?> list)) {
            errors.add(key + ": a list of effect kinds, command names or methods");
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object x : list) {
            String k = String.valueOf(x).strip().toLowerCase(Locale.ROOT);
            if (k.startsWith("/")) k = k.substring(1);
            if (k.isEmpty() || !k.matches("[a-z0-9_.:-]+")) errors.add(key + ": not an effect kind, command name or method: " + x);
            else out.add(k);
        }
        return Set.copyOf(out);
    }

    private static Role role(Object v, String key, List<String> errors) {
        if (v == null) return null;
        Role r = Role.parse(String.valueOf(v));
        if (r == null) errors.add(key + ": guest, member, builder, admin or owner, not " + v);
        return r;
    }

    /** The file written on first start, with comments; {@code preset} chosen by {@link Policies}. */
    /**
     * The policy schema this Almighty writes and reads; {@code version} in the file, absent = 1. Version 2 (feedback
     * F17) has the same keys; it says that rights here come from each world's profile: a world without one starts on
     * the template setup picks ({@code GmServer.setupFresh}). A version 1 file keeps today's meaning: a world without a
     * profile stays {@code legacy}, and the owner switches it by a click ({@code Migration}).
     */
    public static final int VERSION = 2;

    public static String template(Preset preset) {
        return template(preset, VERSION);
    }

    /** The template at {@code version}: 1 for an existing install writing its first file (today's rules stay, F17). */
    public static String template(Preset preset, int version) {
        return template0(preset).replace("\nversion = " + VERSION + "\n", "\nversion = " + version + "\n");
    }

    private static String template0(Preset preset) {
        return """
                # Almighty policy: who may make the game master do what. Edit by hand and run /almighty reload, or ask
                # the game master to change it (when you, the owner, ask, it applies at once). A file with a mistake is
                # refused with the exact error, and the previous policy stays.

                # private: only owners talk to the agents; they may do everything their ceiling allows.
                # friends: verified players' text reaches the agents (unverified names and guests do not); unasked, they act as a member would.
                # public:  unasked, the agents act as a guest would; players' requests run with the player's rights.
                preset = "%s"

                # The file's format version (Almighty refuses a file from a newer version rather than misread it).
                # 2: a world without a profile starts on the template setup picks. 1 (older files): it stays as before.
                version = 2

                # Owners by UUID (in game: /almighty whoami). Names are never trusted: anyone can take a name offline.
                owners = []

                # Which UUIDs count as verified: auto (Mojang and Floodgate), mojang, proxy (Velocity forwarding), offline.
                identity = "auto"

                # Time zone for audit days and the times the server shows (for example "Europe/Warsaw"). Unset: the
                # machine's own zone.
                # timezone = "UTC"

                # Each agent: ceiling = the most it may ever do (guest, member, builder, admin, owner); floor = what it may
                # do unasked (derived from the preset unless set, never above the ceiling).
                [agents.gm]
                ceiling = "owner"
                # profile = "compact"   # MCP tools for this agent: full (14) or compact (6, small local models)
                # images = false        # views as text only; a connection URL's ?profile= and ?images= still override
                # allow_from = ["203.0.113.7", "10.0.0.0/8"]   # the token works only from these addresses

                [safety]
                # The only kinds of request that may reach an admin when the player (or the agent acting on its own) lacks
                # the right (command names such as "kick", or methods such as "build"); batched into one quiet line every
                # 10 minutes; owners are told each decision. Empty: none ever.
                ask_admin = []
                # What the requesting player must confirm even when allowed: effect kinds (for example "others.move") or methods ("build").
                confirm_first = []
                # Tell each joining player that an AI game master reads messages addressed to it.
                privacy_notice = true

                # What one player's requests may take per hour (below owner); the agent's own builds share one budget.
                [quotas]
                build_blocks = 50000
                give_items = 128
                # Entities summoned (summon, execute summon).
                summons = 300
                # Per agent: bridge calls per minute of each of its workers (a client names its worker with the header
                # X-Almighty-Worker; 0: no limit; a runaway loop gets 429; a feed poll that waits is not counted), of all its
                # workers together (agent_calls_per_minute; unset: 20 times calls_per_minute), and how many minutes its
                # bots may be online per hour when it spawned them below owner (then the bot is removed).
                calls_per_minute = 1200
                # agent_calls_per_minute = 24000
                bot_minutes = 240

                # Zones: boxes where some rights are denied below owner, or where the agent may act on its own.
                # deny: build, area, bots (bots.admin too), command, or an effect kind (world.explosive, blocks, spawn ...).
                # Commands are checked at their source and at every coordinate they name; ones that move where they run
                # (execute as/at/positioned/in...) are refused while any zone denies build, command or a kind. Entity
                # selectors are not checked. agent_may: build, area, bots, or an effect kind.
                # [zones.spawn]
                # dim = "overworld"
                # from = [-64, -64, -64]
                # to = [64, 320, 64]
                # deny = ["build", "area", "world.explosive"]
                # [zones.arena]
                # from = [5000, -64, 5000]
                # to = [5400, 320, 5400]
                # agent_may = ["build", "bots"]
                """.formatted(preset.id());
    }
}
