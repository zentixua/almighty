package ua.zentix.almighty.policy;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import net.minecraft.resources.ResourceLocation;
import net.minecraft.server.packs.resources.Resource;
import net.minecraft.server.packs.resources.ResourceManager;

import java.io.BufferedReader;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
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
import java.util.stream.Collectors;

/**
 * Profiles (feedback F11, design 9.2): the rights frame per kind of server, as templates a datapack or modpack may
 * override ({@code data/<namespace>/almighty/profiles/<name>.toml}, the top pack wins, like notes) and the owner may
 * copy and edit ({@code config/almighty/profiles/<name>.toml}, which wins over data). A profile holds no people: no
 * UUIDs, names, tokens or coordinates; people live in {@code policy.toml}. A world picks its profile in
 * {@code <world>/almighty/world.toml} ({@code profile = "<name>"}); a world without one is {@link #DEFAULT} (the server
 * writes setup's suggestion at start, {@code GmServer.setupFresh}).
 * <p>
 * What a profile decides today: the reply place the server renders ({@code [style]}) and what {@code status} names.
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
     * The effect kinds (design 2.2), the whole vocabulary of what a request does. {@code *} in a role means every
     * kind (singleplayer's owner).
     */
    public static final List<String> KINDS = List.of("read", "chat.reply", "chat.all", "blocks", "self.move", "self.state",
            "self.creative", "self.items", "spawn", "world.shared", "world.explosive", "others.give", "others.move",
            "others.prank", "others.take", "others.harm", "world.rules", "server.admin", "code", "mods");
    /** Roles, lowest first (the ladder of {@link Role}). */
    static final List<String> ROLES = List.of("guest", "member", "builder", "admin", "owner");
    static final List<String> LIMITS = List.of("explosives", "explosive_size", "blocks", "summons", "live_mobs", "live_mobs_area");
    static final Pattern NAME = Pattern.compile("[a-z0-9_-]{1,40}");
    private static final Pattern UUID_TEXT = Pattern.compile("(?i)[0-9a-f]{8}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{4}-?[0-9a-f]{12}");
    private static final Set<String> KEYS = Set.of("version", "description", "reach", "floor", "above_rights", "owner_decides_unrestorable",
            "notify_victim", "norms_example", "roles", "limits", "style");

    private Profiles() {}

    /** A profile that cannot be read: the exact mistake, named. */
    public static final class Invalid extends Exception {
        public Invalid(String message) {
            super(message);
        }
    }

    /** Where the server puts the GM's reply to a request when the agent names no recipients. */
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

    /** What the server renders itself (design 9.3): the reply place. Tone is the house norms' business, not a setting. */
    public record Style(Replies replies, int publicFallbackAt) {
        /** Whether a reply to a request without recipients goes to the requester alone, with {@code online} players on. */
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
    public record Profile(String name, String source, String description, String reach, String floor, String aboveRights,
                          boolean ownerDecidesUnrestorable, String notifyVictim, String normsExample, Map<String, RoleKinds> roles,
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
            out.addProperty("reach", reach);
            out.addProperty("floor", floor);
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
            out.addProperty("notify_victim", notifyVictim);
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
        String reach = oneOf(name, c, "reach", List.of("friends", "public", "owner"));
        String floor = oneOf(name, c, "floor", ROLES);
        String above = oneOf(name, c, "above_rights", List.of("ask_owner_now", "refuse"));
        String notify = oneOf(name, c, "notify_victim", List.of("never", "immediately"));
        Object unrestorable = c.get("owner_decides_unrestorable");
        if (!(unrestorable instanceof Boolean ownerDecidesUnrestorable)) throw new Invalid(name + ": owner_decides_unrestorable = true or false");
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
        return new Profile(name, source, description, reach, floor, above, ownerDecidesUnrestorable, notify, example, Map.copyOf(roles),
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
        Map<ResourceLocation, Resource> found = new TreeMap<>(resources.listResources(DIR, f -> f.getPath().endsWith(EXT)));
        found.forEach((file, resource) -> {
            String path = file.getPath();
            String name = path.substring(DIR.length() + 1, path.length() - EXT.length());
            try (BufferedReader reader = resource.openAsReader()) {
                String text = reader.lines().collect(Collectors.joining("\n"));
                Profile p = parse(name, ua.zentix.almighty.knowledge.Notes.source(resource.sourcePackId()), text);
                // Namespaces may each ship a profile of one name: the first namespace in order wins (almighty sorts first).
                out.putIfAbsent(name, p);
            } catch (IOException | Invalid | RuntimeException e) {
                errors.add(file + ": " + e.getMessage());
            }
        });
        return out;
    }

    /** The owner's copies in {@code config/almighty/profiles/} win over data. */
    public static Map<String, Profile> withOwnerCopies(Map<String, Profile> data, Path dir, List<String> errors) {
        Map<String, Profile> out = new TreeMap<>(data);
        if (dir == null || !Files.isDirectory(dir)) return out;
        try (var files = Files.list(dir)) {
            for (Path f : files.filter(p -> p.getFileName().toString().endsWith(EXT)).sorted().toList()) {
                String file = f.getFileName().toString();
                String name = file.substring(0, file.length() - EXT.length());
                try {
                    out.put(name, parse(name, "config", Files.readString(f, StandardCharsets.UTF_8)));
                } catch (IOException | Invalid e) {
                    errors.add("config/almighty/profiles/" + file + ": " + e.getMessage());
                }
            }
        } catch (IOException e) {
            errors.add("config/almighty/profiles: " + e.getMessage());
        }
        return out;
    }

    /** The profile a world chose ({@code <world>/almighty/world.toml}, key {@code profile}); {@link #DEFAULT} without one. */
    public static String chosen(Path worldToml) throws Invalid {
        return Setup.world(worldToml).profile();
    }

    /**
     * A world's built-in fallback when its profile cannot be read (a datapack removed or broke it): nobody but the owner
     * may do anything until the owner fixes it, never more than a template would give.
     */
    static final Profile LOCKED = new Profile("locked", "almighty", "No readable profile: only the owner acts until world.toml names one",
            "owner", "guest", "refuse", false, "never", "", Map.of(), Map.of(), new Style(Replies.PUBLIC, 0));

    /**
     * The profiles of one server run and the world's choice: data profiles read again when {@code /reload} replaces
     * the resource manager, the owner's copies and {@code world.toml} at most every {@value #REREAD_MS} ms. Server
     * thread for {@link #refresh}; {@link #exists} and {@link #active} read a snapshot from any thread.
     */
    public static final class Loaded {
        static final long REREAD_MS = 5_000;
        private final Path ownerDir;
        private final Path worldToml;
        private Object seen;
        private Map<String, Profile> data = Map.of();
        private long readAt = Long.MIN_VALUE;
        private volatile Map<String, Profile> all = Map.of();
        private volatile Profile active = LOCKED;
        private volatile List<String> errors = List.of();

        public Loaded(Path ownerDir, Path worldToml) {
            this.ownerDir = ownerDir;
            this.worldToml = worldToml;
            // A write or an undo of world.toml through the store is read at the next refresh (E4.2).
            if (worldToml != null) {
                ua.zentix.almighty.documents.DocumentStore.at(worldToml.toAbsolutePath().getParent())
                        .register(worldToml.getFileName().toString(), Setup::invalid, () -> {
                            reread();
                            return null;
                        }, false);
            }
        }

        public Path worldToml() {
            return worldToml;
        }

        /** The owner's own profiles ({@code config/almighty/profiles/}), which win over data. */
        public Path ownerDir() {
            return ownerDir;
        }

        /** Re-reads what changed; server thread (the resource manager is replaced by {@code /reload} there). */
        public synchronized void refresh(ResourceManager resources, long now) {
            List<String> errs = new ArrayList<>();
            boolean reloaded = resources != seen;
            if (reloaded) {
                data = fromData(resources, errs);
                seen = resources;
            }
            if (!reloaded && readAt != Long.MIN_VALUE && now >= readAt && now - readAt < REREAD_MS) return;
            readAt = now;
            Map<String, Profile> merged = withOwnerCopies(data, ownerDir, errs);
            String name;
            try {
                name = chosen(worldToml);
            } catch (Invalid e) {
                // A broken file never falls back to a template's rights (review): only the owner acts until it is fixed.
                errs.add(e.getMessage() + ": only the owner acts until world.toml reads");
                name = null;
            }
            Profile p = name == null ? LOCKED : merged.get(name);
            if (p == null) {
                errs.add("world.toml names profile " + name + ", which no pack or config provides: only the owner acts until it names one");
                p = LOCKED;
            }
            all = Map.copyOf(merged);
            active = p;
            errors = List.copyOf(errs);
        }

        public Profile active() {
            return active;
        }

        /** Read the files again at the next refresh (a write just changed world.toml). */
        public synchronized void reread() {
            readAt = Long.MIN_VALUE;
        }

        /** The world's own settings now (setup state, LAN question); a broken file reads as locked, done. */
        public Setup.World world() {
            try {
                return Setup.world(worldToml);
            } catch (Invalid e) {
                return new Setup.World(LOCKED.name(), false, false);
            }
        }

        /** The owner answered (norms or a profile): setup is done, the profile stays. */
        public void setupDone() {
            synchronized (this) {
                Setup.World w = world();
                if (!w.setupPending()) return;
                try {
                    Setup.write(worldToml, new Setup.World(w.profile(), false, w.lanAsked()));
                } catch (IOException e) {
                    errors = List.of("world.toml: " + e.getMessage());
                }
            }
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
