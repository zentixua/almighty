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
                     Map<String, Zone> zones, Limits limits, java.time.ZoneId timezone, Defaults numbers) {

    /**
     * {@code [defaults]}, the component {@code numbers} (E2.8, principle 2: "every number in the mod is either an owner's default or protection of the
     * server from crashing"): the product numbers the owner may change, each with today's value. Stability caps that
     * protect the server (the hard script deadline, chunk and command caps, rules' self-disable) are not here; they are
     * listed in docs/reference/policy.md. The live values are read where they act ({@link #live}).
     *
     * @param scriptMsBelowOwner      how long a script call below the owner may run, ms (the owner's own run up to 10 s)
     * @param ruleBudgetMsBelowOwner  a rule's per-tick time budget below the owner, ms
     * @param ruleTtlDaysBelowOwner   how long a rule made below the owner lives at most, days
     * @param maxRules                rules on the server at once
     * @param maxAreasPerAgent        prepared areas one agent may hold at once
     * @param conversationSeconds     how long a player's chat stays addressed after the GM addressed or answered them
     * @param adminAsksPerHour        requests put to the admins per hour (all players)
     * @param adminAskMinutes         one admin request per player in this many minutes
     * @param directAsksPerAdmin      direct chat questions to one admin per {@code adminAskMinutes}
     * @param ownerAsksPerHour        the owner's one-line asks per decider per hour
     * @param digestMinutes           the admins' quiet digest line at most every so many minutes
     * @param lagMarginMs             the lag guard trips this many ms above the target tick length (G3)
     * @param lagHoldSeconds          how long the average stays past it before the guard changes
     * @param lagPausesRules          whether rules made below the owner pause (and their bots stop) while it is on
     * @param normsMaxChars           the house norms' length, characters (they go beside every addressed events page)
     * @param maxFiles                files the game masters may keep in the world's tree ({@code <world>/almighty/files/})
     */
    public record Defaults(int scriptMsBelowOwner, double ruleBudgetMsBelowOwner, int ruleTtlDaysBelowOwner, int maxRules,
                           int maxAreasPerAgent, int conversationSeconds, int adminAsksPerHour, int adminAskMinutes,
                           int directAsksPerAdmin, int ownerAsksPerHour, int digestMinutes, double lagMarginMs, int lagHoldSeconds,
                           boolean lagPausesRules, int normsMaxChars, int maxFiles) {
        public static final Defaults DEFAULT = new Defaults(50, 2.5, 7, 100, 16, 180, 20, 10, 3, 6, 10, 0, 10, true, 1000, 2000);
        public static final Set<String> KEYS = Set.of("script_ms_below_owner", "rule_budget_ms_below_owner", "rule_ttl_days_below_owner",
                "max_rules", "max_areas_per_agent", "conversation_seconds", "admin_asks_per_hour", "admin_ask_minutes",
                "direct_asks_per_admin", "owner_asks_per_hour", "digest_minutes", "lag_margin_ms", "lag_hold_seconds", "lag_pauses_rules",
                "norms_max_chars", "max_files");

        private static volatile Defaults live = DEFAULT;

        /** The server's defaults now (set with the policy; unit tests and pure classes read {@link #DEFAULT}). */
        public static Defaults live() {
            return live;
        }

        static void use(Defaults d) {
            live = d;
        }

        /** Whether any default here lets agents or players do more than {@code old} (a grant, PolicyEdits). */
        boolean wider(Defaults old) {
            return scriptMsBelowOwner > old.scriptMsBelowOwner || ruleBudgetMsBelowOwner > old.ruleBudgetMsBelowOwner
                    || ruleTtlDaysBelowOwner > old.ruleTtlDaysBelowOwner || maxRules > old.maxRules || maxAreasPerAgent > old.maxAreasPerAgent
                    || conversationSeconds > old.conversationSeconds || adminAsksPerHour > old.adminAsksPerHour
                    || adminAskMinutes < old.adminAskMinutes || directAsksPerAdmin > old.directAsksPerAdmin
                    || ownerAsksPerHour > old.ownerAsksPerHour || digestMinutes < old.digestMinutes
                    // A lag guard that trips later or never pauses rules lets rules made below the owner run on.
                    || lagMarginMs > old.lagMarginMs || lagHoldSeconds > old.lagHoldSeconds || (!lagPausesRules && old.lagPausesRules)
                    // Longer norms and more files: more of the agent's context and the world's disk (G56).
                    || normsMaxChars > old.normsMaxChars || maxFiles > old.maxFiles;
        }

        public long conversationMs() {
            return conversationSeconds * 1000L;
        }

        public long ruleTtlMs() {
            return ruleTtlDaysBelowOwner * 24L * 3_600_000L;
        }

        public long adminAskMs() {
            return adminAskMinutes * 60_000L;
        }
    }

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

        public static final Set<String> KEYS = Set.of("build_blocks", "give_items", "calls_per_minute", "bot_minutes", "summons",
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
    /**
     * E2.11 (layer 4: several GMs, each with its own rights): {@code deny} kinds or nodes refused through this agent for
     * every role below the owner; {@code grant} kinds given through it to a role and up; {@code denyIn} kinds refused
     * through it where a named zone meets the call. Rows of the rights table with the agent as {@code who}.
     */
    /*
     * E7.3 (layer 4: several GMs, each with its own name): {@code names} the words that address this agent in public
     * chat, {@code typoNames} the longer ones also heard with one typo, {@code displayName} its name in its own lines;
     * empty/null: the default agent's built-in names ({@code GmConfig.addressBook}), others only by {@code /gm @name}.
     */
    public record AgentRules(Role ceiling, Role floor, String profile, Boolean images, List<AddressRange> allowFrom,
                             Set<String> deny, Map<Role, Set<String>> grant, Map<String, Set<String>> denyIn,
                             List<String> names, List<String> typoNames, String displayName, Map<String, MindRules> minds) {
        public AgentRules(Role ceiling, Role floor, String profile, Boolean images, List<AddressRange> allowFrom,
                          Set<String> deny, Map<Role, Set<String>> grant, Map<String, Set<String>> denyIn) {
            this(ceiling, floor, profile, images, allowFrom, deny, grant, denyIn, List.of(), List.of(), null, Map.of());
        }

        public AgentRules(Role ceiling, Role floor) {
            this(ceiling, floor, null, null, List.of());
        }

        public AgentRules(Role ceiling, Role floor, String profile, Boolean images) {
            this(ceiling, floor, profile, images, List.of());
        }

        public AgentRules(Role ceiling, Role floor, String profile, Boolean images, List<AddressRange> allowFrom) {
            this(ceiling, floor, profile, images, allowFrom, Set.of(), Map.of(), Map.of());
        }

        /** Whether the agent's token is accepted from {@code address}. */
        public boolean allows(String address) {
            if (allowFrom.isEmpty()) return true;
            for (AddressRange r : allowFrom) if (r.contains(address)) return true;
            return false;
        }
    }

    /**
     * {@code [agents.<agent>.minds.<mind>]} (06.12 P1): rows that hold only for calls through that one mind of the agent
     * (all minds run under the host's agent, so an agent's rows cannot single one out): {@code deny}, {@code grant} and
     * {@code deny_in} as an agent's own, and {@code until} (epoch milliseconds; 0: no end) after which they are gone.
     * "Players may ask the event's mind for explosives until 23:00" is one such section.
     */
    public record MindRules(Set<String> deny, Map<Role, Set<String>> grant, Map<String, Set<String>> denyIn, long until) {
        /** Whether its rows still hold at {@code now}. */
        public boolean live(long now) {
            return until == 0 || now < until;
        }
    }

    /**
     * Whether any zone guards places (a command's coordinates are then checked and a moving execute refused): a zone's
     * own deny or agent_may of kinds or build/command, or an agent's {@code deny_in} naming it (E2.11).
     */
    public boolean guardsPlaces() {
        if (Zone.guards(zones.values())) return true;
        for (AgentRules a : agents.values()) {
            if (!a.denyIn().isEmpty()) return true;
            for (MindRules m : a.minds().values()) if (!m.denyIn().isEmpty()) return true;
        }
        return false;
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
        return new Policy(Preset.PUBLIC, Set.of(), Identity.Mode.AUTO, Map.of(), Safety.NONE, Map.of(), Limits.DEFAULT, java.time.ZoneId.systemDefault(),
                Defaults.DEFAULT);
    }

    /** The policy when the file has nothing to say: private, no owners, every agent at its default ceiling. */
    public static Policy defaults() {
        return new Policy(Preset.PRIVATE, Set.of(), Identity.Mode.AUTO, Map.of(), Safety.NONE, Map.of(), Limits.DEFAULT, java.time.ZoneId.systemDefault(),
                Defaults.DEFAULT);
    }

    public static final class Invalid extends Exception {
        public Invalid(String message) {
            super(message);
        }
    }

    /**
     * The keys the parser accepts, per table ({@link Defaults#KEYS} and {@link Limits#KEYS} beside their tables); every
     * one has its row in docs/reference/policy.md ({@code ReferenceCoverageTest}).
     */
    public static final Set<String> TOP_KEYS = Set.of("preset", "owners", "identity", "timezone", "agents", "safety", "zones", "quotas", "defaults");
    public static final Set<String> AGENT_KEYS = Set.of("ceiling", "floor", "profile", "images", "allow_from", "deny", "grant", "deny_in", "names",
            "typo_names", "display_name", "minds");
    public static final Set<String> MIND_KEYS = Set.of("deny", "grant", "deny_in", "until");
    public static final Set<String> SAFETY_KEYS = Set.of("ask_admin", "confirm_first", "privacy_notice");
    public static final Set<String> ZONE_KEYS = Set.of("dim", "from", "to", "deny", "agent_may");

    /** Parse the file's text; every error names its key. */
    public static Policy parse(String toml) throws Invalid {
        Config c;
        try {
            c = new TomlParser().parse(toml);
        } catch (RuntimeException e) {
            throw new Invalid("not valid TOML: " + e.getMessage());
        }
        List<String> errors = new ArrayList<>();
        for (Config.Entry entry : c.entrySet()) if (!TOP_KEYS.contains(entry.getKey())) errors.add("unknown key " + entry.getKey());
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
                UUID owner = ua.zentix.almighty.platform.Uuids.parse(String.valueOf(x));
                if (owner != null) owners.add(owner);
                else errors.add("owners: not a UUID: " + x + " (owners are UUIDs, not names: names can be taken by others)");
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
        java.time.ZoneId zone = java.time.ZoneId.systemDefault();
        Object tz = c.get("timezone");
        if (tz != null) {
            try {
                zone = java.time.ZoneId.of(String.valueOf(tz));
            } catch (java.time.DateTimeException e) {
                errors.add("timezone: a zone such as \"Europe/Warsaw\" or \"UTC\", not " + tz);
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
                    if (!AGENT_KEYS.contains(k.getKey())) {
                        errors.add("agents." + name + ": unknown key " + k.getKey());
                    }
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
                // E2.11: the agent's own rows.
                Set<String> deny = agentKinds(t.get("deny"), "agents." + name + ".deny", errors);
                Map<Role, Set<String>> grant = grants(t.get("grant"), "agents." + name, errors);
                Map<String, Set<String>> denyIn = denyIn(t.get("deny_in"), "agents." + name, errors);
                // 06.12 P1: rows through one of its minds.
                Map<String, MindRules> minds = new LinkedHashMap<>();
                Object ms = t.get("minds");
                if (ms instanceof Config mt) {
                    for (Config.Entry me : mt.entrySet()) {
                        String at = "agents." + name + ".minds." + me.getKey();
                        // A mind's name as Minds.NAME takes it (that class is not loaded to read a policy).
                        if (!me.getKey().matches("[a-z0-9_-]{1,48}")) {
                            errors.add(at + ": a mind's name: 1 to 48 lowercase letters, digits, _ or -");
                            continue;
                        }
                        if (!(me.getValue() instanceof Config m)) {
                            errors.add(at + ": a table such as [" + at + "]");
                            continue;
                        }
                        for (Config.Entry k : m.entrySet()) {
                            if (!MIND_KEYS.contains(k.getKey())) errors.add(at + ": unknown key " + k.getKey());
                        }
                        minds.put(me.getKey(), new MindRules(agentKinds(m.get("deny"), at + ".deny", errors), grants(m.get("grant"), at, errors),
                                denyIn(m.get("deny_in"), at, errors), until(m.get("until"), at + ".until", zone, errors)));
                    }
                } else if (ms != null) {
                    errors.add("agents." + name + ".minds: tables such as [agents." + name + ".minds.event-god]");
                }
                // E7.3: what players call this agent in chat, and its name in its own lines.
                List<String> names = words(t.get("names"), "agents." + name + ".names", errors);
                List<String> typoNames = words(t.get("typo_names"), "agents." + name + ".typo_names", errors);
                String display = null;
                Object dn = t.get("display_name");
                if (dn != null) {
                    if (dn instanceof String d && ua.zentix.almighty.GmConfig.validName(d.strip())) display = d.strip();
                    else errors.add("agents." + name + ".display_name: 2 to 24 letters, digits, spaces, _ ' or -, starting with a letter or digit");
                }
                agents.put(name, new AgentRules(ceiling, floor, profile, images, List.copyOf(allowFrom), deny, Map.copyOf(grant), Map.copyOf(denyIn),
                        names, typoNames, display, Map.copyOf(minds)));
            }
        } else if (a != null) {
            errors.add("agents: tables such as [agents.gm]");
        }
        Safety safety = Safety.NONE;
        Object sf = c.get("safety");
        if (sf instanceof Config t) {
            for (Config.Entry k : t.entrySet()) {
                if (!SAFETY_KEYS.contains(k.getKey())) errors.add("safety: unknown key " + k.getKey());
            }
            Object notice = t.get("privacy_notice");
            if (notice != null && !(notice instanceof Boolean)) errors.add("safety.privacy_notice: true or false");
            Set<String> confirmFirst = kinds(t.get("confirm_first"), "safety.confirm_first", errors);
            Set<String> askAdmin = kinds(t.get("ask_admin"), "safety.ask_admin", errors);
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
                    if (!ZONE_KEYS.contains(k.getKey())) errors.add(key + ": unknown key " + k.getKey());
                }
                String dim = t.get("dim") == null ? "minecraft:overworld" : String.valueOf(t.<Object>get("dim"));
                dim = ua.zentix.almighty.world.Dims.id(dim);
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
        Defaults defaults = Defaults.DEFAULT;
        Object df = c.get("defaults");
        if (df instanceof Config t) {
            for (Config.Entry k : t.entrySet()) {
                if (!Defaults.KEYS.contains(k.getKey())) errors.add("defaults: unknown key " + k.getKey());
            }
            Defaults d = Defaults.DEFAULT;
            defaults = new Defaults(
                    bounded(t.get("script_ms_below_owner"), "defaults.script_ms_below_owner", d.scriptMsBelowOwner(), 1, 10_000, errors),
                    decimal(t.get("rule_budget_ms_below_owner"), "defaults.rule_budget_ms_below_owner", d.ruleBudgetMsBelowOwner(), 0.1, 50, errors),
                    bounded(t.get("rule_ttl_days_below_owner"), "defaults.rule_ttl_days_below_owner", d.ruleTtlDaysBelowOwner(), 1, 365, errors),
                    bounded(t.get("max_rules"), "defaults.max_rules", d.maxRules(), 1, 1000, errors),
                    bounded(t.get("max_areas_per_agent"), "defaults.max_areas_per_agent", d.maxAreasPerAgent(), 1, 256, errors),
                    bounded(t.get("conversation_seconds"), "defaults.conversation_seconds", d.conversationSeconds(), 0, 3600, errors),
                    bounded(t.get("admin_asks_per_hour"), "defaults.admin_asks_per_hour", d.adminAsksPerHour(), 0, 1000, errors),
                    bounded(t.get("admin_ask_minutes"), "defaults.admin_ask_minutes", d.adminAskMinutes(), 0, 1440, errors),
                    bounded(t.get("direct_asks_per_admin"), "defaults.direct_asks_per_admin", d.directAsksPerAdmin(), 0, 100, errors),
                    bounded(t.get("owner_asks_per_hour"), "defaults.owner_asks_per_hour", d.ownerAsksPerHour(), 0, 100, errors),
                    bounded(t.get("digest_minutes"), "defaults.digest_minutes", d.digestMinutes(), 1, 1440, errors),
                    decimal(t.get("lag_margin_ms"), "defaults.lag_margin_ms", d.lagMarginMs(), 0, 1000, errors),
                    bounded(t.get("lag_hold_seconds"), "defaults.lag_hold_seconds", d.lagHoldSeconds(), 1, 600, errors),
                    flag(t.get("lag_pauses_rules"), "defaults.lag_pauses_rules", d.lagPausesRules(), errors),
                    bounded(t.get("norms_max_chars"), "defaults.norms_max_chars", d.normsMaxChars(), 100, 8000, errors),
                    bounded(t.get("max_files"), "defaults.max_files", d.maxFiles(), 1, 100_000, errors));
        } else if (df != null) {
            errors.add("defaults: a table [defaults]");
        }
        for (Map.Entry<String, AgentRules> e : agents.entrySet()) {
            for (Map.Entry<String, MindRules> m : e.getValue().minds().entrySet()) {
                for (String named : m.getValue().denyIn().keySet()) {
                    if (!zones.containsKey(named)) errors.add("agents." + e.getKey() + ".minds." + m.getKey() + ".deny_in: no zone " + named + " (define it as [zones." + named + "])");
                }
            }
            for (String named : e.getValue().denyIn().keySet()) {
                if (!zones.containsKey(named)) errors.add("agents." + e.getKey() + ".deny_in: no zone " + named + " (define it as [zones." + named + "])");
            }
        }
        if (!errors.isEmpty()) throw new Invalid(String.join("; ", errors));
        return new Policy(preset, Set.copyOf(owners), identity, Map.copyOf(agents), safety, Map.copyOf(zones), limits, zone, defaults);
    }

    /** A list of words that address an agent (E7.3): each 2 to 32 characters with a letter; absent: none. */
    private static List<String> words(Object v, String key, List<String> errors) {
        if (v == null) return List.of();
        List<String> out = new ArrayList<>();
        if (v instanceof List<?> list) {
            for (Object x : list) {
                String w = x instanceof String s ? s.strip() : "";
                if (w.length() < 2 || w.length() > 32 || w.codePoints().noneMatch(Character::isLetter)) {
                    errors.add(key + ": words of 2 to 32 characters with a letter, not " + x);
                } else {
                    out.add(w);
                }
            }
        } else {
            errors.add(key + ": a list of words such as [\"chaos\", \"хаос\"]");
        }
        return List.copyOf(out);
    }

    /** A true/false default; anything else is named in {@code errors} and the default kept. */
    private static boolean flag(Object v, String key, boolean d, List<String> errors) {
        if (v == null) return d;
        if (v instanceof Boolean b) return b;
        errors.add(key + ": true or false");
        return d;
    }

    /** A whole number from {@code lo} to {@code hi}; absent: the default. */
    private static int bounded(Object v, String key, int fallback, int lo, int hi, List<String> errors) {
        if (v == null) return fallback;
        if (!(v instanceof Number n) || n.doubleValue() != n.longValue() || n.longValue() < lo || n.longValue() > hi) {
            errors.add(key + ": a whole number from " + lo + " to " + hi);
            return fallback;
        }
        return n.intValue();
    }

    /** A number from {@code lo} to {@code hi}; absent: the default. */
    private static double decimal(Object v, String key, double fallback, double lo, double hi, List<String> errors) {
        if (v == null) return fallback;
        if (!(v instanceof Number n) || n.doubleValue() < lo || n.doubleValue() > hi) {
            errors.add(key + ": a number from " + lo + " to " + hi);
            return fallback;
        }
        return n.doubleValue();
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

    /** {@code grant} of an agent or one of its minds: kinds given through it to a role and up. */
    private static Map<Role, Set<String>> grants(Object g, String at, List<String> errors) {
        Map<Role, Set<String>> grant = new java.util.EnumMap<>(Role.class);
        if (g instanceof Config gt) {
            for (Config.Entry ge : gt.entrySet()) {
                Role r = role(ge.getKey(), at + ".grant", errors);
                if (r == null) continue;
                if (r == Role.OWNER) {
                    errors.add(at + ".grant.owner: the owner holds every kind already");
                    continue;
                }
                grant.put(r, agentKinds(ge.getValue(), at + ".grant." + ge.getKey(), errors));
            }
        } else if (g != null) {
            errors.add(at + ".grant: a table such as [" + at + ".grant] member = [\"others.give\"]");
        }
        return Map.copyOf(grant);
    }

    /** {@code deny_in} of an agent or one of its minds: kinds refused through it where a named zone meets the call. */
    private static Map<String, Set<String>> denyIn(Object di, String at, List<String> errors) {
        Map<String, Set<String>> denyIn = new LinkedHashMap<>();
        if (di instanceof Config dt) {
            for (Config.Entry de : dt.entrySet()) denyIn.put(de.getKey(), agentKinds(de.getValue(), at + ".deny_in." + de.getKey(), errors));
        } else if (di != null) {
            errors.add(at + ".deny_in: a table such as [" + at + ".deny_in] spawn = [\"world.explosive\"]");
        }
        return Map.copyOf(denyIn);
    }

    /**
     * An {@code until}: a TOML date-time ({@code 2026-12-07T23:00:00}, in the policy's {@code timezone} unless it names
     * an offset) or the same as a string; epoch milliseconds, 0 when absent.
     */
    private static long until(Object v, String key, java.time.ZoneId zone, List<String> errors) {
        if (v == null) return 0;
        try {
            if (v instanceof java.time.OffsetDateTime o) return o.toInstant().toEpochMilli();
            if (v instanceof java.time.LocalDateTime l) return l.atZone(zone).toInstant().toEpochMilli();
            String s = String.valueOf(v).strip();
            try {
                return java.time.OffsetDateTime.parse(s).toInstant().toEpochMilli();
            } catch (java.time.format.DateTimeParseException local) {
                return java.time.LocalDateTime.parse(s).atZone(zone).toInstant().toEpochMilli();
            }
        } catch (java.time.DateTimeException e) {
            errors.add(key + ": a date and time such as 2026-12-07T23:00:00, not " + v);
            return 0;
        }
    }

    /** An agent's row keys (E2.11): effect kinds, content kinds, or node names. */
    private static Set<String> agentKinds(Object v, String key, List<String> errors) {
        if (v == null) return Set.of();
        if (!(v instanceof List<?> l)) {
            errors.add(key + ": a list of effect kinds or node names such as [\"world.explosive\", \"bots\"]");
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object x : l) {
            String n = String.valueOf(x).strip().toLowerCase(Locale.ROOT).replaceFirst("^almighty\\.", "");
            boolean known = Profiles.KINDS.contains(n) || ua.zentix.almighty.policy.rights.RightsTable.CONTENT.contains(n);
            for (Node node : Node.values()) if (node.id().equals(n)) known = true;
            if (n.equals("mods")) errors.add(key + ": mods is never refused by kind (an unclassified mod command runs at the player's own level); name its effect kind in an effect table");
            else if (!known) errors.add(key + ": no effect kind or node " + x);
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

    private static boolean isMethod(String k) {
        try {
            return MethodNodes.node(k, new com.google.gson.JsonObject(), n -> false) != null;
        } catch (ua.zentix.almighty.bridge.RpcException | RuntimeException e) {
            return false;
        }
    }

    private static Set<String> kinds(Object v, String key, List<String> errors) {
        if (v == null) return Set.of();
        if (!(v instanceof List<?> list)) {
            errors.add(key + ": a list of effect kinds or methods");
            return Set.of();
        }
        Set<String> out = new LinkedHashSet<>();
        for (Object x : list) {
            String k = String.valueOf(x).strip().toLowerCase(Locale.ROOT);
            // An effect kind says what a command does wherever it comes from (/almighty check <player> <command> shows a
            // command's kinds); a method (build, give) is the call itself. A command name is neither.
            if (!ua.zentix.almighty.policy.effect.EffectTable.KINDS.contains(k) && !isMethod(k)) {
                errors.add(key + ": not an effect kind or method: " + x + " (a command's kinds: /almighty check <player> <command>)");
            } else out.add(k);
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
    public static String template(Preset preset) {
        return """
                # Almighty policy: who may make the game master do what. Edit by hand and run /almighty reload, or ask
                # the game master to change it (when you, the owner, ask, it applies at once). A file with a mistake is
                # refused with the exact error, and the previous policy stays.

                # private: only owners talk to the agents; they may do everything their ceiling allows.
                # friends: verified players' text reaches the agents (unverified names and guests do not); unasked, they act as a member would.
                # public:  unasked, the agents act as a guest would; players' requests run with the player's rights.
                preset = "%s"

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
                # the right (effect kinds such as "others.harm", or methods such as "build"); batched into one quiet line every digest_minutes
                # ([defaults]); owners are told each decision. Empty: none ever.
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

                # Product defaults (each line shows today's value; uncomment to change it). Below the owner: how long a
                # script may run (ms), a rule's time per tick (ms) and life (days); rules on the server; areas one agent
                # may keep loaded; how long a player's chat stays addressed after the GM spoke to them (s); requests put
                # to admins (per hour, one per player per admin_ask_minutes, direct questions per admin); the owner's
                # one-line asks per hour; the admins' digest line at most every digest_minutes.
                [defaults]
                # script_ms_below_owner = 50
                # rule_budget_ms_below_owner = 2.5
                # rule_ttl_days_below_owner = 7
                # max_rules = 100
                # max_areas_per_agent = 16
                # conversation_seconds = 180
                # admin_asks_per_hour = 20
                # admin_ask_minutes = 10
                # direct_asks_per_admin = 3
                # owner_asks_per_hour = 6
                # digest_minutes = 10
                # The lag guard (GM work cut to a quarter while the average tick runs long): how far above the target
                # tick length it trips (ms), how long it must last (s), and whether rules made below the owner pause.
                # lag_margin_ms = 0
                # lag_hold_seconds = 10
                # lag_pauses_rules = true
                # The house norms' length (characters) and the files the game masters may keep (<world>/almighty/files/).
                # norms_max_chars = 1000
                # max_files = 2000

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
