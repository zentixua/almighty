package ua.zentix.almighty.policy;

import com.electronwill.nightconfig.core.Config;
import com.electronwill.nightconfig.toml.TomlParser;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static ua.zentix.almighty.policy.Profiles.DEFAULT;
import static ua.zentix.almighty.policy.Profiles.NAME;
import static ua.zentix.almighty.policy.Profiles.ROLES;
import static ua.zentix.almighty.policy.Profiles.keys;

/**
 * Setup by conversation (feedback F16, design 9.1): a world's own file ({@code <world>/almighty/world.toml}), the
 * template a fresh world's facts suggest, and the server-rendered summary of what a profile change grants, which
 * the owner applies with a click (restrictions and norms apply at once). The summary is built from the parsed
 * profiles only: nothing the agent writes reaches it.
 */
public final class Setup {
    private Setup() {}

    /**
     * A world's own settings ({@code <world>/almighty/world.toml}, feedback F16): its profile; whether setup by
     * conversation is still open (a fresh world starts with the template its facts suggest and {@code setup =
     * "pending"} until the owner has answered or applied one); whether the LAN host was asked about guests.
     */
    public record World(String profile, boolean setupPending, boolean lanAsked) {
        public String render() {
            return "# This world's Almighty settings (feedback F16): its profile and setup state.\n"
                    + "profile = \"" + profile + "\"\n"
                    + "setup = \"" + (setupPending ? "pending" : "done") + "\"\n"
                    + (lanAsked ? "lan = \"asked\"\n" : "");
        }
    }

    /** A world file as the agent proposes it: unknown keys are mistakes, named. */
    public static World world(String text) throws Profiles.Invalid {
        return world(text, true);
    }

    /** {@code strict}: refuse unknown keys (a proposal); a file on disk is read leniently (keys a later version adds). */
    static World world(String text, boolean strict) throws Profiles.Invalid {
        Config c;
        try {
            c = new TomlParser().parse(text);
        } catch (RuntimeException e) {
            throw new Profiles.Invalid("world.toml: not TOML: " + e.getMessage());
        }
        for (String key : keys(c)) {
            if (strict && !Set.of("profile", "setup", "lan").contains(key)) throw new Profiles.Invalid("world.toml: unknown key " + key + " (profile, setup, lan)");
        }
        Object p = c.get("profile");
        String profile = DEFAULT;
        if (p != null) {
            if (!(p instanceof String s) || !NAME.matcher(s).matches()) throw new Profiles.Invalid("world.toml: profile = \"<name>\"");
            profile = s;
        }
        Object s = c.get("setup");
        if (s != null && !"pending".equals(s) && !"done".equals(s)) throw new Profiles.Invalid("world.toml: setup = \"pending\" or \"done\"");
        Object l = c.get("lan");
        if (l != null && !"asked".equals(l)) throw new Profiles.Invalid("world.toml: lan = \"asked\"");
        return new World(profile, "pending".equals(s), l != null);
    }

    public static World world(Path worldToml) throws Profiles.Invalid {
        if (worldToml == null || !Files.isRegularFile(worldToml)) return new World(DEFAULT, false, false);
        try {
            return world(Files.readString(worldToml, StandardCharsets.UTF_8), false);
        } catch (IOException e) {
            throw new Profiles.Invalid("world.toml: " + e.getMessage());
        }
    }

    /** Writes world.toml through the world's document store (E4.2): validated, atomic, the old text kept in history. */
    public static void write(Path worldToml, World w) throws IOException {
        try {
            store(worldToml).write(worldToml.getFileName().toString(), w.render());
        } catch (ua.zentix.almighty.documents.DocumentStore.Invalid | ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            throw new IOException(e.getMessage());
        }
    }

    /** The store holding world.toml, the document declared with its parser (a write that would not read is refused). */
    public static ua.zentix.almighty.documents.DocumentStore store(Path worldToml) {
        var st = ua.zentix.almighty.documents.DocumentStore.at(worldToml.toAbsolutePath().getParent());
        String name = worldToml.getFileName().toString();
        if (!st.has(name)) st.register(name, Setup::invalid, null, false);
        return st;
    }

    static String invalid(String text) {
        try {
            world(text, false);
            return null;
        } catch (Profiles.Invalid e) {
            return e.getMessage();
        }
    }

    /**
     * The template a fresh world's facts suggest (design 9.1) while the owner has not answered: singleplayer for a
     * world played alone; public above 30 slots or without a whitelist; else creative-friends in creative and
     * survival-friends otherwise. The owner's two sentences replace it.
     */
    public static String suggest(boolean integrated, boolean creative, int maxPlayers, boolean whitelist) {
        if (integrated) return "singleplayer";
        if (maxPlayers > 30 || !whitelist) return "public";
        return creative ? "creative-friends" : "survival-friends";
    }

    /** Plain words for each kind, as the owner reads them in a setup summary. */
    static final Map<String, String> PLAIN = Map.ofEntries(
            Map.entry("read", "look things up"), Map.entry("chat.reply", "get replies"), Map.entry("chat.all", "have the GM speak to everyone"),
            Map.entry("blocks", "build and change blocks"), Map.entry("self.move", "teleport themselves"),
            Map.entry("self.state", "get effects, XP, healing"), Map.entry("self.creative", "switch themselves to creative"),
            Map.entry("self.items", "get items"), Map.entry("spawn", "summon mobs"), Map.entry("world.shared", "change time and weather"),
            Map.entry("world.explosive", "use explosives and fire"), Map.entry("others.give", "give to others"),
            Map.entry("others.move", "teleport others"), Map.entry("others.prank", "prank others"),
            Map.entry("others.take", "take others' items"), Map.entry("others.observe", "look into others' places and inventories"), Map.entry("others.harm", "hurt or kill others"),
            Map.entry("world.rules", "change game rules"), Map.entry("server.admin", "op, ban, kick, whitelist"),
            Map.entry("code", "run code"), Map.entry("mods", "run unknown mod commands"), Map.entry("*", "everything"));

    /**
     * What the new profile lets people do that the old did not, in plain words, one line per role; null when it only
     * restricts (then it applies at once). Rendered by the server from the parsed profiles: the agent's words never
     * reach it (design 9.1, {@code SetupSummaryTest}).
     */
    public static String grants(Profiles.Profile old, Profiles.Profile neu) {
        List<String> out = new ArrayList<>();
        for (String role : ROLES) {
            Set<String> was = old.kinds(role);
            if (was.contains("*")) continue;
            Set<String> now = new LinkedHashSet<>(neu.kinds(role));
            now.removeAll(was);
            if (!now.isEmpty()) out.add(cap(role) + "s can now also: " + plain(now));
            // The command level a role runs at grants too.
            int before = level(old, role), after = level(neu, role);
            if (after > before) out.add(cap(role) + "s' command level: " + before + " → " + after);
        }
        // A limit raised grants; a limit where there was none only narrows (none: unlimited).
        for (var e : neu.limits().entrySet()) {
            Integer was = old.limits().get(e.getKey());
            if (was != null && e.getValue() > was) out.add("Limit " + e.getKey() + ": " + was + " → " + e.getValue());
        }
        for (var e : old.limits().entrySet()) {
            if (!neu.limits().containsKey(e.getKey())) out.add("Limit " + e.getKey() + ": " + e.getValue() + " → none");
        }
        // G32 (principle 5): what undo cannot restore no longer waits for the owner's word.
        if (old.ownerDecidesUnrestorable() && !neu.ownerDecidesUnrestorable()) {
            out.add("What undo cannot restore (hurting players, world rules) runs without asking the owner first");
        }
        // A request beyond a player's rights now goes to the owners and admins at once, whose one click runs it or
        // gives it to the whole role (above_rights = "ask_owner_now"); before, it was refused.
        if (!"ask_owner_now".equals(old.aboveRights()) && "ask_owner_now".equals(neu.aboveRights())) {
            out.add("Requests beyond a player's rights go to the owner at once, who may allow them with one click");
        }
        return out.isEmpty() ? null : String.join("\n", out);
    }

    /** The owner's whole picture of a profile, server-rendered: who may do what, and the limits. */
    public static String summary(Profiles.Profile p) {
        List<String> out = new ArrayList<>();
        out.add(p.name() + ": " + p.description());
        for (String role : ROLES) {
            if (p.roles().containsKey(role)) out.add(cap(role) + "s: " + plain(p.kinds(role)));
        }
        if (!p.limits().isEmpty()) {
            out.add("Limits: " + p.limits().entrySet().stream().sorted(Map.Entry.comparingByKey())
                    .map(e -> e.getKey() + " " + e.getValue()).collect(Collectors.joining(", ")));
        }
        return String.join("\n", out);
    }

    private static String plain(Set<String> kinds) {
        return kinds.stream().map(k -> PLAIN.getOrDefault(k, k)).collect(Collectors.joining(", "));
    }

    /** The vanilla level {@code role} runs at in {@code p}: the highest {@code max_level} up to it (4 for every kind). */
    private static int level(Profiles.Profile p, String role) {
        int max = 0;
        for (String r : ROLES) {
            Profiles.RoleKinds k = p.roles().get(r);
            if (k != null) max = Math.max(max, k.kinds().contains("*") ? 4 : k.maxLevel());
            if (r.equals(role)) break;
        }
        return max;
    }

    private static String cap(String s) {
        return Character.toUpperCase(s.charAt(0)) + s.substring(1);
    }

}
