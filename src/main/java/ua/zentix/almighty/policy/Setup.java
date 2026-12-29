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
 * Setup by conversation (feedback F16, design 9.1): the profile the owner chose, for the server
 * ({@code config/almighty/world.toml}, which every world starts with) or for one world ({@code <world>/almighty/world.toml},
 * which wins there), the
 * template a fresh world's facts suggest, and the server-rendered summary of what a profile change grants, which
 * the owner applies with a click (restrictions and norms apply at once). The summary is built from the parsed
 * profiles only: nothing the agent writes reaches it.
 */
public final class Setup {
    private Setup() {}

    /**
     * One {@code world.toml} (feedback F16): the profile it names (null: none, the other level decides); whether
     * setup by conversation is still open (a fresh world of a server without a choice starts with the template its
     * facts suggest and {@code setup = "pending"} until the owner has answered or applied one); whether the LAN host
     * was asked about guests.
     */
    public record World(String profile, boolean setupPending, boolean lanAsked) {
        /** The file's text; empty (no file) when it says nothing. */
        public String render() {
            if (profile == null && !lanAsked) return "";
            return "# Almighty's setup: the profile chosen, and whether the owner still has to choose.\n"
                    + (profile == null ? "" : "profile = \"" + profile + "\"\n"
                    + "setup = \"" + (setupPending ? "pending" : "done") + "\"\n")
                    + (lanAsked ? "lan = \"asked\"\n" : "");
        }

        /**
         * What holds in a world with this file on a server with {@code server}'s: the world's own choice, else the
         * server's, else {@link Profiles#DEFAULT}. A suggestion the owner never answered is no choice.
         */
        World over(World server) {
            if (server.profile != null && (profile == null || setupPending)) return new World(server.profile, false, lanAsked);
            return profile == null ? new World(DEFAULT, false, lanAsked) : this;
        }
    }

    /** The prefix of {@code file}'s paths for this world's own copy of a server document ({@code world/norms.md}). */
    static final String OWN = "world/";

    /** The path {@code file} knows a document by: the server's plain name, or this world's own under {@code world/}. */
    public static String path(String name, boolean world) {
        return world ? OWN + name : name;
    }

    /** How a write that may have changed both levels goes back whole: by the call's journal change, which holds both. */
    public static String undo() {
        var change = ua.zentix.almighty.audit.Journal.current();
        return "undo {change: " + (change == null ? "<this change>" : change.id) + "} with the owner's ticket: what it replaced comes back too";
    }

    /** How long a write lasts, in the answer to it: the server's outlives a world, a world's own ends with it. */
    public static String kept(String name, boolean world) {
        return world ? "with this world only, instead of the server's " + name + ": a new world starts with the server's"
                : "with the server: this world, and every new one (for this world alone: " + path(name, true) + ")";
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
        String profile = null;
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
        if (worldToml == null || !Files.isRegularFile(worldToml)) return new World(null, false, false);
        try {
            return world(Files.readString(worldToml, StandardCharsets.UTF_8), false);
        } catch (IOException e) {
            throw new Profiles.Invalid("world.toml: " + e.getMessage());
        }
    }

    /** Writes world.toml through its level's document store (E4.2): validated, atomic, the old text kept in history. */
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
        if (!st.has(name)) st.register(name, Setup::invalid, null, true);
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
        return kinds.stream().map(Setup::plain).collect(Collectors.joining(", "));
    }

    /** A kind in plain words, as the owner reads it in a setup summary ({@code Kinds}; the id when it has none). */
    static String plain(String kind) {
        if (kind.equals("*")) return "everything";
        var k = ua.zentix.almighty.policy.effect.Kinds.get(kind);
        return k != null && k.plain() != null ? k.plain() : kind;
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
