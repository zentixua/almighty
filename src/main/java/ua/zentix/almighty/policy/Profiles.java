package ua.zentix.almighty.policy;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.server.packs.resources.ResourceManager;
import ua.zentix.almighty.platform.DataFiles;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.regex.Pattern;

/**
 * Profiles (feedback F11, design 9.2): the rights frame per kind of server, as templates a datapack or modpack may
 * override ({@code data/<namespace>/almighty/profiles/<name>.toml}, the top pack wins, like notes) and the owner may
 * copy and edit ({@code config/almighty/profiles/<name>.toml}, which wins over data). A profile holds no people: no
 * UUIDs, names, tokens or coordinates; people live in {@code policy.toml}. The owner picks one for the server in
 * {@code config/almighty/world.toml} ({@code profile = "<name>"}), or for one world in
 * {@code <world>/almighty/world.toml}, which wins there ({@link Setup.World#over}); without either it is
 * {@link #DEFAULT} (the server writes setup's suggestion at start, {@code GmServer.setupFresh}).
 * <p>
 * What a profile decides today: where replies belong ({@code [style]}, told to the agent in {@code status}: {@code say}
 * names every audience itself) and what {@code status} names.
 * The effect kinds per role are the vocabulary the rights-by-effect decision (F5) reads; until it lands they are
 * parsed and validated, not enforced. Each role adds its kinds to those of the roles below it.
 * <p>
 * Prior art: the same TOML (NightConfig, which the loader ships) and the same data-pack override as the notes; a
 * loader config spec ({@code ModConfigSpec}) does not fit, since templates are data that packs override.
 */
public final class Profiles {
    public static final String DIR = "almighty/profiles";
    private static final String EXT = ".toml";
    /** The shipped templates, one per kind of server. */
    public static final List<String> TEMPLATES = List.of("creative-friends", "survival-friends", "rp", "minigames", "public",
            "skyblock", "singleplayer");
    /** A world without a choice (its world.toml missing or unreadable). */
    public static final String DEFAULT = "survival-friends";
    /**
     * The effect kinds (design 2.2) a role may hold, the whole vocabulary of what a request does
     * ({@link ua.zentix.almighty.policy.effect.Kinds}, their one source). {@code *} in a role means every kind
     * (singleplayer's owner).
     */
    public static final List<String> KINDS = ua.zentix.almighty.policy.effect.Kinds.PROFILE;
    /** Roles, lowest first (the ladder of {@link Role}). */
    static final List<String> ROLES = List.of("guest", "member", "builder", "admin", "owner");
    static final List<String> LIMITS = List.of("explosives", "explosive_size", "blocks", "summons", "live_mobs", "live_mobs_area", "live_scripts");
    static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,40}");
    private static final Pattern UUID_TEXT = Pattern.compile("(?i)[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}");
    private static final Set<String> KEYS = Set.of("version", "description", "above_rights", "owner_decides_unrestorable", "norms_example",
            "roles", "limits", "style");

    private Profiles() {}

    /** A profile that cannot be read: the exact mistake, named. */
    public static final class Invalid extends Exception {
        public Invalid(String message) {
            super(message);
        }
    }

    /** Where the owner wants the GM's replies to a request ({@code status.style}; the agent addresses its say by it). */
    public enum Replies {
        /** In public chat (as before profiles). */
        PUBLIC,
        /** To the requester alone. */
        PRIVATE,
        /** Public while at most {@code public_fallback_at} players are online, then to the requester alone. */
        AUTO;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    /** The reply place (design 9.3). Tone is the house norms' business, not a setting. */
    public record Style(Replies replies, int publicFallbackAt) {
        /** Whether a reply to a request belongs to the requester alone, with {@code online} players on. */
        public boolean replyPrivately(int online) {
            return switch (replies) {
                case PUBLIC -> false;
                case PRIVATE -> true;
                case AUTO -> online > publicFallbackAt;
            };
        }
    }

    /** One role's own kinds (added to the roles below) and the highest vanilla command level it runs at. */
    public record RoleKinds(Set<String> kinds, int maxLevel) {}

    /** A parsed profile. {@code source}: mod:x, datapack:x or config (the owner's copy). */
    public record Profile(String name, String source, String description, String aboveRights,
                          boolean ownerDecidesUnrestorable, String normsExample, Map<String, RoleKinds> roles,
                          Map<String, Integer> limits, Style style) {
        /** Every kind a role holds: its own and those of the roles below it. */
        public Set<String> kinds(String role) {
            Set<String> out = new LinkedHashSet<>();
            for (String r : ROLES) {
                RoleKinds k = roles.get(r);
                if (k != null) out.addAll(k.kinds());
                if (r.equals(role)) break;
            }
            return out;
        }

        public JsonObject json() {
            JsonObject out = new JsonObject();
            out.addProperty("name", name);
            out.addProperty("source", source);
            out.addProperty("description", description);
            JsonObject r = new JsonObject();
            for (String role : ROLES) {
                if (!roles.containsKey(role)) continue;
                JsonObject one = new JsonObject();
                JsonArray k = new JsonArray();
                kinds(role).forEach(k::add);
                one.add("kinds", k);
                one.addProperty("max_level", roles.get(role).maxLevel());
                r.add(role, one);
            }
            out.add("roles", r);
            JsonObject l = new JsonObject();
            limits.forEach(l::addProperty);
            out.add("limits", l);
            out.add("style", styleJson(style));
            out.addProperty("owner_decides_unrestorable", ownerDecidesUnrestorable);
            return out;
        }
    }

    public static JsonObject styleJson(Style s) {
        JsonObject out = new JsonObject();
        out.addProperty("replies", s.replies().id());
        out.addProperty("public_fallback_at", s.publicFallbackAt());
        return out;
    }

    /** Parses one profile; every mistake is named with its key. */
    public static Profile parse(String name, String source, String toml) throws Invalid {
        if (!NAME.matcher(name).matches()) throw new Invalid(name + ": a profile name is lowercase a-z, 0-9, _ and -");
        if (UUID_TEXT.matcher(toml).find()) throw new Invalid(name + ": a profile holds no people (UUIDs go in policy.toml)");
        Config c;
        try {
            c = new TomlParser().parse(toml);
        } catch (RuntimeException e) {
            throw new Invalid(name + ": not TOML: " + e.getMessage());
        }
        for (String key : keys(c)) if (!KEYS.contains(key)) throw new Invalid(name + ": unknown key " + key);
        Object v = c.get("version");
        if (!(v instanceof Number ver) || ver.intValue() != 2) throw new Invalid(name + ": version = 2");
        String above = oneOf(name, c, "above_rights", List.of("ask_owner_now", "refuse"));
        Object reset = c.get("owner_decides_unrestorable");
        if (!(reset instanceof Boolean ownerDecidesUnrestorable)) throw new Invalid(name + ": owner_decides_unrestorable = true or false");
        Map<String, RoleKinds> roles = new LinkedHashMap<>();
        Object rs = c.get("roles");
        if (rs != null) {
            if (!(rs instanceof Config rc)) throw new Invalid(name + ": [roles.<role>] tables");
            int last = -1;
            for (String role : ROLES) {
                Object o = rc.get(role);
                if (o == null) continue;
                if (!(o instanceof Config one)) throw new Invalid(name + ": [roles." + role + "] is a table");
                for (String key : keys(one)) {
                    if (!key.equals("kinds") && !key.equals("max_level")) throw new Invalid(name + ": roles." + role + ": unknown key " + key);
                }
                Set<String> kinds = new LinkedHashSet<>();
                Object k = one.get("kinds");
                if (!(k instanceof List<?> list)) throw new Invalid(name + ": roles." + role + ".kinds is a list");
                for (Object kind : list) {
                    // A content kind (E2.6) is named to lift that content limit for the role.
                    if (!(kind instanceof String s) || !(KINDS.contains(s) || s.equals("*") || ua.zentix.almighty.policy.rights.RightsTable.CONTENT.contains(s))) {
                        throw new Invalid(name + ": roles." + role + ": unknown kind " + kind + " (kinds: " + String.join(", ", KINDS)
                                + "; content: " + String.join(", ", new java.util.TreeSet<>(ua.zentix.almighty.policy.rights.RightsTable.CONTENT)) + ")");
                    }
                    kinds.add(s);
                }
                Object ml = one.get("max_level");
                if (!(ml instanceof Number m) || m.intValue() < 0 || m.intValue() > 4) throw new Invalid(name + ": roles." + role + ".max_level is 0 to 4");
                if (m.intValue() < last) throw new Invalid(name + ": roles." + role + ".max_level is below a lower role's");
                last = m.intValue();
                roles.put(role, new RoleKinds(Set.copyOf(kinds), m.intValue()));
            }
            for (String key : keys(rc)) if (!ROLES.contains(key)) throw new Invalid(name + ": unknown role " + key);
        }
        Map<String, Integer> limits = new LinkedHashMap<>();
        Object ls = c.get("limits");
        if (ls != null) {
            if (!(ls instanceof Config lc)) throw new Invalid(name + ": [limits] is a table");
            for (Config.Entry e : lc.entrySet()) {
                if (!LIMITS.contains(e.getKey())) throw new Invalid(name + ": limits: unknown " + e.getKey() + " (" + String.join(", ", LIMITS) + ")");
                if (!(e.<Object>getValue() instanceof Number n) || n.longValue() < 0 || n.longValue() > Integer.MAX_VALUE) {
                    throw new Invalid(name + ": limits." + e.getKey() + " is a whole number, 0 or more");
                }
                limits.put(e.getKey(), n.intValue());
            }
        }
        Style style = new Style(Replies.PUBLIC, 0);
        Object st = c.get("style");
        if (st != null) {
            if (!(st instanceof Config sc)) throw new Invalid(name + ": [style] is a table");
            for (String key : keys(sc)) {
                if (!key.equals("replies") && !key.equals("public_fallback_at")) throw new Invalid(name + ": style: unknown key " + key);
            }
            String replies = oneOf(name, sc, "replies", List.of("auto", "public", "private"));
            Object at = sc.get("public_fallback_at");
            if (!(at instanceof Number n) || n.intValue() < 0) throw new Invalid(name + ": style.public_fallback_at is 0 or more");
            style = new Style(Replies.valueOf(replies.toUpperCase(Locale.ROOT)), n.intValue());
        }
        String description = c.get("description") instanceof String d ? d : "";
        String example = c.get("norms_example") instanceof String e ? e : "";
        return new Profile(name, source, description, above, ownerDecidesUnrestorable, example, Map.copyOf(roles),
                Map.copyOf(limits), style);
    }

    static List<String> keys(Config c) {
        List<String> out = new ArrayList<>();
        for (Config.Entry e : c.entrySet()) out.add(e.getKey());
        return out;
    }

    private static String oneOf(String name, Config c, String key, List<String> allowed) throws Invalid {
        Object v = c.get(key);
        if (!(v instanceof String s) || !allowed.contains(s)) throw new Invalid(name + ": " + key + " is one of " + String.join(", ", allowed));
        return s;
    }

    /** Profiles in server data, one per name, the top pack wins; a broken one is reported, not served. */
    public static Map<String, Profile> fromData(ResourceManager resources, List<String> errors) {
        Map<String, Profile> out = new TreeMap<>();
        for (var f : DataFiles.packs(resources, DIR, EXT, (file, e) -> errors.add(file.source() + ": " + e.getMessage()))) {
            try {
                // Namespaces may each ship a profile of one name: the first namespace in order wins (almighty sorts first).
                out.putIfAbsent(f.name(), parse(f.name(), ua.zentix.almighty.knowledge.Notes.source(f.pack()), f.text()));
            } catch (Invalid | RuntimeException e) {
                errors.add(f.source() + ": " + e.getMessage());
            }
        }
        return out;
    }

    /**
     * The owner's copies in {@code config/almighty/profiles/} win over data: one that is broken or cannot be read takes its
     * profile away, since the template under it may give more than the owner's copy did. {@code unread}: told when a file
     * could not be read, which may pass without the file changing.
     */
    static Map<String, Profile> withOwnerCopies(Map<String, Profile> data, Path dir, List<String> errors, Runnable unread) {
        Map<String, Profile> out = new TreeMap<>(data);
        var files = DataFiles.owners(dir, EXT, (file, e) -> {
            errors.add(file.source() + ": " + e);
            // The folder itself (no name): any of them may have a copy there.
            if (file.name().isEmpty()) out.clear();
            else out.remove(file.name());
            unread.run();
        });
        for (var f : files) {
            try {
                out.put(f.name(), parse(f.name(), "config", f.text()));
            } catch (Invalid e) {
                errors.add("config/almighty/profiles/" + f.name() + EXT + ": " + e.getMessage());
                out.remove(f.name());
            }
        }
        return out;
    }

    /**
     * A world's built-in fallback when its profile cannot be read (a datapack removed or broke it): nobody but the owner
     * may do anything until the owner fixes it, never more than a template would give.
     */
    static final Profile LOCKED = new Profile("locked", "almighty", "No readable profile: only the owner acts until world.toml names one",
            "refuse", false, "", Map.of(), Map.of(), new Style(Replies.PUBLIC, 0));

    /**
     * The profiles of one server run and the world's choice: data profiles read again when {@code /reload} replaces
     * the resource manager, the owner's copies and {@code world.toml} at most every {@value #REREAD_MS} ms. Server
     * thread for {@link #refresh}; {@link #exists} and {@link #active} read a snapshot from any thread.
     */
    public static final class Loaded {
        static final long REREAD_MS = 5_000;
        private final Path ownerDir;
        private final Path serverToml;
        private final Path worldToml;
        private Object seen;
        private Map<String, Profile> data = Map.of();
        private List<String> dataErrors = List.of();
        private DataFiles.Watch watch = new DataFiles.Watch(EXT);
        /** What is wrong with the owner's copies as last read. */
        private List<String> ownerErrors = List.of();
        private long readAt = Long.MIN_VALUE;
        private volatile Map<String, Profile> all = Map.of();
        private volatile Profile active = LOCKED;
        private volatile List<String> errors = List.of();
        private volatile String suggested = DEFAULT;

        /** {@code serverToml}: the owner's choice for the server; {@code worldToml}: this world's own, which wins here. */
        public Loaded(Path ownerDir, Path serverToml, Path worldToml) {
            this.ownerDir = ownerDir;
            this.serverToml = serverToml;
            this.worldToml = worldToml;
            // A write or an undo of world.toml through the store is read at the next refresh (E4.2).
            for (Path toml : List.of(serverToml, worldToml)) {
                ua.zentix.almighty.documents.DocumentStore.at(toml.toAbsolutePath().getParent())
                        .register(toml.getFileName().toString(), Setup::invalid, () -> {
                            reread();
                            return null;
                        }, true);
            }
        }

        public Path serverToml() {
            return serverToml;
        }

        public Path worldToml() {
            return worldToml;
        }

        /** The template this server's facts suggest ({@link Setup#suggest}): what a world gets while nobody chose for the server. */
        public void suggested(String profile) {
            suggested = profile;
        }

        /** What a world without a choice of its own gets: the server's choice, else the suggestion; a broken choice locks. */
        Profile others() {
            String name;
            try {
                name = Setup.world(serverToml).profile();
            } catch (Invalid e) {
                return LOCKED;
            }
            // A server file naming none still ends setup (fresh): its worlds are on the default, not on the suggestion.
            if (name == null) name = Files.isRegularFile(serverToml) ? DEFAULT : suggested;
            return all.getOrDefault(name, LOCKED);
        }

        /** Whether nobody has chosen or suggested a profile yet, for the server or this world: setup starts here. */
        public boolean fresh() {
            return !Files.isRegularFile(worldToml) && !Files.isRegularFile(serverToml);
        }

        /** What the files say now; a broken one that would decide is {@link Invalid}. */
        private Setup.World read() throws Invalid {
            Setup.World own = Setup.world(worldToml);
            // The world's own choice needs nothing of the server's file.
            return own.profile() != null && !own.setupPending() ? own : own.over(Setup.world(serverToml));
        }

        /** The owner's own profiles ({@code config/almighty/profiles/}), which win over data. */
        public Path ownerDir() {
            return ownerDir;
        }

        /** Re-reads what changed; server thread (the resource manager is replaced by {@code /reload} there). */
        public synchronized void refresh(ResourceManager resources, long now) {
            if (resources == seen && readAt != Long.MIN_VALUE && now >= readAt && now - readAt < REREAD_MS) return;
            // A clock that went back: the watch would wait until it is where it was.
            if (now < readAt) watch = new DataFiles.Watch(EXT);
            if (resources != seen) {
                List<String> bad = new ArrayList<>();
                data = fromData(resources, bad);
                dataErrors = bad;
                seen = resources;
            }
            readAt = now;
            // Parsed only when a file changed: a new object of the active profile makes the whole rights table anew.
            watch.ifChanged(resources, ownerDir, now, () -> {
                List<String> bad = new ArrayList<>();
                all = Map.copyOf(withOwnerCopies(data, ownerDir, bad, () -> watch = new DataFiles.Watch(EXT)));
                ownerErrors = bad;
                return all;
            });
            List<String> errs = new ArrayList<>(dataErrors);
            errs.addAll(ownerErrors);
            String name;
            try {
                name = read().profile();
            } catch (Invalid e) {
                // A broken file never falls back to a template's rights (review): only the owner acts until it is fixed.
                errs.add(e.getMessage() + ": only the owner acts until world.toml reads");
                name = null;
            }
            Profile p = name == null ? LOCKED : all.get(name);
            if (p == null) {
                errs.add("world.toml names profile " + name + ", which no pack or config provides: only the owner acts until it names one");
                p = LOCKED;
            }
            active = p;
            errors = List.copyOf(errs);
        }

        public Profile active() {
            return active;
        }

        /** Read the files again at the next refresh (a write just changed world.toml). */
        public synchronized void reread() {
            readAt = Long.MIN_VALUE;
            watch = new DataFiles.Watch(EXT);
        }

        /** What holds in this world now (profile, setup state, LAN question); a broken file reads as locked, done. */
        public Setup.World world() {
            try {
                return read();
            } catch (Invalid e) {
                return new Setup.World(LOCKED.name(), false, false);
            }
        }

        /**
         * What a norms write answers while setup is open (G45): norms describe the server but choose no rights, so setup
         * ends only with the profile choice (world.toml, the same profile too); null once setup is done.
         */
        public String setupAfterNorms() {
            Setup.World w = world();
            if (!w.setupPending()) return null;
            return "Norms written; setup is still open: choose the profile that fits what the owner said (file write world.toml, "
                    + "with the owner's ticket; profile = \"" + w.profile() + "\" keeps the current one). Setup ends with that choice.";
        }

        public Map<String, Profile> all() {
            return all;
        }

        public boolean exists(String name) {
            return all.containsKey(name);
        }

        public List<String> errors() {
            return errors;
        }
    }
}
