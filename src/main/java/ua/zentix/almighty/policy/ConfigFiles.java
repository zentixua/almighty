package ua.zentix.almighty.policy;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.DirectoryStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/**
 * Almighty's own files, read and written by the agent when asked (plan 4.10, step 10): {@code policy.toml} and
 * {@code scripts/<name>.groovy}, nothing else. Files stay the single source of truth; every policy write is
 * validated (the old file stays on any error), written through the config root's document store (E4.1: the old text
 * in {@code policy.history/}, an undo refused after a hand edit) and applied live. Friction
 * follows origin:
 * <ul>
 * <li>the owner (an owner's request, the console, an owner client) — applied at once; only host-level changes
 * (an agent raised to an owner ceiling) need the console;</li>
 * <li>a player's request — only for an area whose row the player's rights hold ({@code almighty.file.<area>}, E4.5:
 * {@link #area}; every area is the owner's by default, and the owner's {@code config/almighty/rights/} lowers one);
 * a holder who is not the owner gets the agent's friction for grants (policy.toml asks the owner, a granting
 * profile needs the owner's click);</li>
 * <li>the agent's own initiative — a change that only restricts applies at once; one that grants anything waits
 * for one owner's approval (the admin digest, decided by a holder of {@code almighty.policy.approve}).</li>
 * </ul>
 */
public final class ConfigFiles implements ua.zentix.almighty.documents.FileTree.Tables {
    private static final Pattern SCRIPT = Pattern.compile("scripts/[a-z0-9_-]{1,40}\\.groovy");
    /** A game master's role in the owner's words ({@code roles/<agent>.md}, E7.2; none: the Companion). */
    private static final Pattern ROLE = Pattern.compile("roles/[a-z0-9_-]{1,40}\\.md");
    /**
     * The owner's rights, effect and profile tables (G15, principle 6): {@code rights/<name>.json} (method defaults),
     * {@code effects/<name>.json} (effect kinds), {@code profiles/<name>.toml} (the owner's copy of a profile). They
     * decide rights, so the owner's alone: validated, kept with history and undo by the store, read again by their own
     * readers within seconds; empty text removes one.
     */
    static final Pattern TABLE = Pattern.compile("(rights|effects)/[a-z0-9_-]{1,40}\\.json|profiles/[a-z0-9_-]{1,40}\\.toml");

    private final Path dir;
    private final Policies policies;
    private final Gate gate;
    private final Asker asker;

    /** Asks an owner to approve a granting change; returns the 202 for the agent (the admin digest in game). */
    public interface Asker {
        RpcException ask(Args a, String grants);

        /** Put a server-rendered proposal to the owner (setup, F16); the exact call runs when they apply it. */
        default RpcException propose(Args a, String display, String details, String who) {
            return RpcException.hard("No one can apply this here");
        }

        /** Tell the owners a change the agent made on its own (restricting, so it applied at once; plan 4.10 receipt). */
        default void told(String text) {}

        /** G52: the receipt of a grant the owner's request applied at once: the server's words, with [Undo]. */
        default void receipt(java.util.UUID to, String words, String by) {}
    }

    /** The policy text a granting proposal was made against (set by the server at ask time, never by the agent). */
    static final String BASE = "_policy_base";

    /** Almighty's config folder ({@code config/almighty}). */
    public Path dir() {
        return dir;
    }

    public ConfigFiles(Path dir, Policies policies, Gate gate, Asker asker) {
        this.dir = dir;
        this.policies = policies;
        this.gate = gate;
        this.asker = asker;
    }

    /**
     * What the owner says the server is (feedback F11): {@code norms.md} (the house norms) and {@code world.toml} (the
     * profile), the server's; under {@code world/} this world's own, which win here.
     */
    private ua.zentix.almighty.knowledge.Norms norms;
    private Profiles.Loaded profiles;

    public ConfigFiles world(ua.zentix.almighty.knowledge.Norms norms, Profiles.Loaded profiles) {
        this.norms = norms;
        this.profiles = profiles;
        return this;
    }

    /** The game master's datapacks (E6.3): {@code datapacks/<name>} under {@code file}, written only with {@code packs.write}. */
    private ua.zentix.almighty.packs.DataPacks dataPacks;

    public ConfigFiles datapacks(ua.zentix.almighty.packs.DataPacks packs) {
        this.dataPacks = packs;
        return this;
    }

    /** One file of the pack {@code text} from {@code offset} on, at most a file's length, with the pack's version. */
    static JsonObject part(JsonObject out, String text, String inside, int offset) throws RpcException {
        JsonObject files = com.google.gson.JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("files");
        if (files == null || !files.has(inside)) throw RpcException.notFound("No " + inside + " in this pack; read the pack for its files");
        String all = files.get(inside).getAsString();
        if (offset > all.length()) throw RpcException.badRequest("offset: the file has " + all.length() + " characters");
        int end = Math.min(all.length(), offset + ua.zentix.almighty.documents.FileTree.MAX_CHARS);
        // Never between the halves of one character.
        if (end < all.length() && Character.isHighSurrogate(all.charAt(end - 1))) end--;
        out.addProperty("version", ua.zentix.almighty.documents.FileTree.version(text));
        out.addProperty("chars", all.length());
        if (end < all.length()) out.addProperty("next_offset", end);
        out.addProperty("text", all.substring(offset, end));
        return out;
    }

    /**
     * {@code file} on {@code datapacks/<name>} (E6.3): the pack as one document ({@code {"files": {"data/<ns>/…": text}}}),
     * read by any agent, written and walked back only by a holder of {@code almighty.packs.write} (the owner by
     * default: a pack's functions run every tick at level 2); the fence refuses Almighty's own data. {@code read} of
     * {@code datapacks/<name>/data/<ns>/…} is one file of it, in parts from {@code offset}: a pack may be too long for
     * one answer.
     */
    private JsonObject packFile(Args a, String action, String path) throws IOException, RpcException {
        if (dataPacks == null) throw RpcException.notFound("No datapacks on this server");
        String name = path.substring(ua.zentix.almighty.packs.DataPacks.DIR.length());
        int slash = action.equals("read") ? name.indexOf('/') : -1;
        String inside = slash < 0 ? null : name.substring(slash + 1);
        if (slash >= 0) name = name.substring(0, slash);
        if (inside == null && a.has("offset")) throw RpcException.badRequest("offset: for a file inside the pack (" + path + "/data/<namespace>/…)");
        String doc;
        try {
            doc = ua.zentix.almighty.packs.DataPacks.doc(name);
        } catch (IllegalArgumentException e) {
            throw RpcException.badRequest("path: datapacks/<name>: " + e.getMessage());
        }
        var store = dataPacks.declared(name);
        Path file = store.root().resolve(doc);
        try {
            switch (action) {
                case "read" -> {
                    if (!Files.isRegularFile(file)) throw RpcException.notFound("No pack " + name);
                    JsonObject out = new JsonObject();
                    out.addProperty("path", path);
                    String text = Files.readString(file, StandardCharsets.UTF_8);
                    if (inside != null) return part(out, text, inside, a.integer("offset", 0, 0, Integer.MAX_VALUE));
                    out.addProperty("text", text);
                    JsonObject kinds = dataPacks.kinds(name);
                    if (kinds != null) out.add("classified", kinds);
                    return out;
                }
                case "write" -> {
                    if (!may(a, Node.PACKS_WRITE)) throw new RpcException(403, "policy", "Datapacks are written only when the owner asks ("
                            + Node.PACKS_WRITE.key() + "): their functions run on the server at level 2");
                    // G91: below the owner, what the pack defines is decided by kind as the writer's own calls are.
                    if (a.caller().agent() != null && kindCheck != null) {
                        Gate.Rights rights = gate.rights(a.caller(), a.raw());
                        if (!rights.owner()) {
                            JsonObject k = dataPacks.classify(a.string("text"));
                            java.util.Set<String> kinds = new java.util.TreeSet<>();
                            if (k != null && k.get("kinds") instanceof com.google.gson.JsonArray arr) arr.forEach(x -> kinds.add(x.getAsString()));
                            if (k != null && (k.has("cut_short") || k.has("error"))) kinds.add(ContentLimits.UNCHECKED);
                            kindCheck.check(rights, kinds);
                        }
                    }
                    var r = store.write(doc, a.string("text"));
                    if (r.reload() != null) throw new RpcException(500, "reload", r.reload());
                    JsonObject out = done(path, "write", "written to datapacks/" + ua.zentix.almighty.packs.DataPacks.PREFIX + name
                            + "; enable it with the command datapack enable \"" + ua.zentix.almighty.packs.DataPacks.packId(name) + "\"");
                    out.addProperty("pack", ua.zentix.almighty.packs.DataPacks.packId(name));
                    // G99: start-up data (worldgen, dimension types …) acts only from the next start.
                    com.google.gson.JsonArray later = new com.google.gson.JsonArray();
                    if (com.google.gson.JsonParser.parseString(a.string("text")) instanceof JsonObject packText
                            && packText.get("files") instanceof JsonObject packFiles) {
                        for (String f : packFiles.keySet()) if (ua.zentix.almighty.packs.DataPacks.startUp(f)) later.add(f);
                    }
                    if (!later.isEmpty()) {
                        out.add("at_next_start", later);
                        out.addProperty("note", "start-up data (worldgen, dimension types and the like) may act only from the next start (on 1.21.1 their tags reload at once)"
                                + " of an enabled pack (restart); a start it breaks stops with the game's message, and removing"
                                + " the pack's folder from <world>/datapacks recovers it");
                    }
                    // E6.4: the kinds of what it defines, so lifting the pack row later has kinds to decide.
                    JsonObject kinds = dataPacks.kinds(name);
                    if (kinds != null) out.add("classified", kinds);
                    return out;
                }
                case "undo" -> {
                    if (!may(a, Node.PACKS_WRITE)) throw new RpcException(403, "policy", "Datapacks are walked back only when the owner asks");
                    // An earlier version is restored without its kinds decided again (a write's G91 check): below the
                    // owner it could bring back what only the owner may hold (start-up data, the code kind), so only the
                    // owner walks a pack back, as undo {change} does (walksBack).
                    if (a.caller().agent() != null && !gate.rights(a.caller(), a.raw()).owner()) {
                        throw new RpcException(403, "policy", "A datapack's earlier version is restored only by the owner: its kinds are not decided again");
                    }
                    var r = store.undo(doc);
                    if (r == null) throw RpcException.notFound("No earlier " + path + " saved");
                    if (r.reload() != null) throw new RpcException(500, "reload", r.reload());
                    return done(path, "undo", "the earlier pack is back");
                }
                default -> throw RpcException.badRequest("action: read, write or undo (" + path + ")");
            }
        } catch (ua.zentix.almighty.documents.DocumentStore.Invalid e) {
            throw RpcException.badRequest(e.getMessage());
        } catch (ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        }
    }

    static final String NORMS = "norms.md";
    static final String WORLD = "world.toml";

    /** The document a path of {@code file} names at either level ({@code world/norms.md} is {@code norms.md}). */
    private static String document(String path) {
        return path.equals(Setup.path(NORMS, true)) ? NORMS : path.equals(Setup.path(WORLD, true)) ? WORLD : path;
    }

    /** Norms and profile of either level, served under {@code file} beside the config ones; the same owner-origin rule. */
    private JsonObject setupFile(Args a, String action, String path) throws IOException, RpcException {
        if (norms == null) throw RpcException.notFound("No world files on this server");
        boolean world = !path.equals(document(path));
        if (document(path).equals(NORMS)) {
            boolean may = may(a, Node.FILE_NORMS);
            return switch (action) {
                case "read" -> {
                    JsonObject out = new JsonObject();
                    out.addProperty("path", path);
                    out.addProperty("text", norms.text(world));
                    if (!world && norms.worldsOwn()) out.addProperty("in_force_here", Setup.path(NORMS, true));
                    yield out;
                }
                case "write" -> {
                    JsonObject done = norms.write(a.string("text"), may, world);
                    String setup = profiles.setupAfterNorms();
                    if (setup != null) done.addProperty("setup", setup);
                    yield done;
                }
                case "undo" -> norms.undo(may, world);
                default -> throw RpcException.badRequest("action: read, write or undo");
            };
        }
        Path p = world ? profiles.worldToml() : profiles.serverToml();
        switch (action) {
            case "read" -> {
                JsonObject out = new JsonObject();
                out.addProperty("path", path);
                out.addProperty("text", Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : "");
                out.addProperty("in_force_here", profiles.world().profile());
                return out;
            }
            case "write" -> {
                return chooseProfile(a, may(a, Node.FILE_WORLD), owner(a), world);
            }
            default -> throw RpcException.badRequest("action: read or write (" + path + ")");
        }
    }

    /** Server-set on a setup proposal's second question (offline identity): never taken from the agent's parameters. */
    static final String SECOND = "_setup_second";

    /**
     * The profile, the server's or this {@code world}'s own (feedback F16): only an owner origin chooses it. The server's
     * holds in this world too (its own choice goes); an empty text for the world's own returns to the server's. A choice that only restricts applies at
     * once; one that grants anything (more kinds for a role, a wider reach, larger limits) is put to the owner as a
     * summary the server renders from the parsed profiles, applied by their click, even when the owner asked for it
     * in words (the agent may have misread them). The console applies at once. On a server that verifies nobody
     * (identity offline: anyone can join with a friend's name) a granting choice needs a second click.
     */
    private JsonObject chooseProfile(Args a, boolean may, boolean owner, boolean world) throws IOException, RpcException {
        if (!may) throw new RpcException(403, "policy", "The world's profile is chosen only when the owner asks (or a role holding "
                + Node.FILE_WORLD.key() + ")");
        Setup.World asked;
        try {
            asked = Setup.world(a.string("text"));
        } catch (Profiles.Invalid e) {
            throw RpcException.badRequest("world.toml refused, the current one stays: " + e.getMessage());
        }
        String path = Setup.path(WORLD, world);
        Profiles.Profile others = profiles.others();
        boolean back = world && asked.profile() == null && Files.isRegularFile(profiles.serverToml());
        if (asked.profile() == null && !back) throw RpcException.badRequest(path + " refused: profile = \"<name>\"");
        if (!back && !profiles.exists(asked.profile())) {
            throw RpcException.badRequest("world.toml refused: no profile " + asked.profile() + " (" + String.join(", ", profiles.all().keySet()) + ")");
        }
        // One lock with the LAN mark: read, decide and write the world file together.
        synchronized (profiles) {
            // The profile on disk now (the cached one may be up to a few seconds old). An unreadable file is the locked
            // profile: any choice from it grants, so it waits for the owner's click.
            Setup.World now = profiles.world();
            Profiles.Profile old = profiles.all().getOrDefault(now.profile(), Profiles.LOCKED);
            Profiles.Profile neu = back ? others : profiles.all().getOrDefault(asked.profile(), Profiles.LOCKED);
            String grants = Setup.grants(old, neu);
            if (grants == null && !world) {
                // Nothing more here, but perhaps more than every other world has now.
                grants = Setup.grants(others, neu);
                if (grants != null) old = others;
            }
            boolean console = a.caller().agent() == null;
            boolean clicked = applied(path);
            if (grants != null && !console) {
                // A holder of file.world who is not the owner narrows at once; the owner's click is the owner's (E4.5).
                if (!owner) throw new RpcException(403, "policy", "This profile grants " + grants + ": only the owner chooses it");
                JsonObject proposal = a.raw().deepCopy();
                proposal.remove(SECOND);
                // Only the server's words reach the owner here: no agent summary beside the rendered grants.
                proposal.remove(Summary.PARAM);
                if (!clicked) {
                    throw asker.propose(new Args(proposal, a.caller()), "Apply the " + neu.name() + " profile to " + (world ? "this world" : "this server") + " (from " + old.name()
                            + ")", grants, "the owner (setup: the " + neu.name() + " profile)");
                }
                if (policies.current().identity() == Identity.Mode.OFFLINE && !a.raw().has(SECOND)) {
                    proposal.addProperty(SECOND, true);
                    throw asker.propose(new Args(proposal, a.caller()), "Second check: apply the " + neu.name() + " profile although this "
                            + "server does not verify who players are", "This server does not verify who players are (identity offline): anyone "
                            + "can join with a friend's name and get these rights.\n" + grants, "the owner (second check: offline identity)");
                }
            }
            if (!world) Setup.write(profiles.serverToml(), new Setup.World(neu.name(), false, false));
            // The server's choice, or the way back to it, leaves this world without one of its own.
            boolean replaced = !world && Files.isRegularFile(profiles.worldToml()) && !now.setupPending();
            Setup.write(profiles.worldToml(), new Setup.World(world && !back ? neu.name() : null, false, now.lanAsked()));
            profiles.reread();
            JsonObject out = done(path, "write", grants == null ? "applied (it only restricts)" : console ? "applied (the console)"
                    : "applied (the owner clicked Apply)");
            out.addProperty("profile", neu.name());
            out.addProperty("summary", Setup.summary(neu));
            out.addProperty("kept", Setup.kept(WORLD, world && !back));
            if (replaced) out.addProperty("replaced", "this world's own choice (" + now.profile() + ")");
            out.addProperty("undo", Setup.undo());
            return out;
        }
    }

    /** The game's asker: an admin confirmation of the exact call, decided by a holder of {@code almighty.policy.approve}. */
    public static Asker digest(Decisions decisions) {
        return new Asker() {
            @Override
            public void told(String text) {
                decisions.tellOwners(text);
            }

            @Override
            public void receipt(java.util.UUID to, String words, String by) {
                decisions.grantReceipt(List.of(to), words, by);
            }

            @Override
            public RpcException propose(Args a, String display, String details, String who) {
                try {
                    // The owner's own request: they answer it themself (no admin queue); the server's summary goes to
                    // them as its own line beside the question.
                    java.util.UUID owner = a.caller().requester();
                    if (owner == null) return new RpcException(403, "policy", "A profile that grants is proposed with the owner's ticket");
                    Confirmations.Pending pending = decisions.confirmations().ask(Confirmations.Kind.REQUESTER, a.caller(), "file", a.raw(),
                            owner, Node.POLICY_APPROVE, owner, ownerName(owner), display);
                    decisions.tellPlayer(owner, display + ":\n" + details);
                    decisions.prompt(pending);
                    return Confirmations.waiting(pending, who);
                } catch (RpcException e) {
                    return e;
                }
            }

            @Override
            public RpcException ask(Args a, String grants) {
            try {
                // The owner reads a summary (a whole file does not fit a chat line); the exact text runs when allowed.
                String text = a.raw().has("text") ? a.raw().get("text").getAsString() : "";
                String display = "file: the agent proposes policy.toml (" + text.lines().count() + " lines, sha256 " + sha(text)
                        + "), which grants " + grants;
                Confirmations.Pending pending = decisions.confirmations().ask(Confirmations.Kind.ADMIN, a.caller(), "file", a.raw(),
                        null, Node.POLICY_APPROVE, null, "the agent", display);
                // G128: a policy edit that grants (owners, presets, ceilings) is the owner's file: only an owner approves it.
                pending.needed = Role.OWNER;
                if (pending.count() == 1) decisions.prompt(pending);
                return Confirmations.waiting(pending, "the owner (it grants " + grants + ")");
            } catch (RpcException e) {
                return e;
            }
            }
        };
    }

    /**
     * The owner's real name for the confirmation they answer, so the re-run is recorded as them ("as ZentixUA
     * (owner)"), never as a second actor under a label; the label only where no name is known yet.
     */
    static String ownerName(java.util.UUID owner) {
        String name = Nodes.nameOf(owner);
        return name != null ? name : "the owner";
    }

    static String sha(String text) {
        try {
            byte[] d = java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8));
            return java.util.HexFormat.of().formatHex(d, 0, 6);
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    /** Why a rights, effect or profile table cannot be read (its own reader's words), or null. */
    static String tableError(String path, String text) {
        List<String> errs = new java.util.ArrayList<>();
        if (path.startsWith("rights/")) {
            ua.zentix.almighty.policy.rights.MethodDefaults.apply(new java.util.EnumMap<>(Node.class), null, path, text, true, errs);
        } else if (path.startsWith("effects/")) {
            ua.zentix.almighty.policy.effect.EffectTable.parse(java.util.Map.of(path, text), errs);
        } else {
            String name = path.substring("profiles/".length(), path.length() - ".toml".length());
            try {
                Profiles.parse(name, "config", text);
            } catch (Profiles.Invalid e) {
                errs.add(e.getMessage());
            }
        }
        return errs.isEmpty() ? null : String.join("; ", errs);
    }

    private String rel(Path p) {
        return dir.relativize(p).toString().replace('\\', '/');
    }

    private Path resolve(String path) throws RpcException {
        if (path.equals("policy.toml") || SCRIPT.matcher(path).matches() || ROLE.matcher(path).matches() || TABLE.matcher(path).matches()) {
            return dir.resolve(path);
        }
        throw RpcException.badRequest("path: policy.toml, scripts/<name>.groovy, roles/<agent>.md, rights/<name>.json, "
                + "effects/<name>.json, profiles/<name>.toml (lowercase letters, "
                + "digits, - and _), " + NORMS + " or " + WORLD + " (this world's own: " + Setup.path(NORMS, true) + ", "
                + Setup.path(WORLD, true) + ")");
    }

    static final String APPROVED = "scripts/approved.json";

    /** G63: the mod's settings file, {@code config/almighty-common.toml}, by the name {@code file} knows it. */
    public static final String SETTINGS = "settings.toml";
    /**
     * Where a refusal says a setting lives: the name the agent's file tree shows, then the file on disk for the owner
     * (game 07.12b: a refusal naming only config/almighty-common.toml cost an agent a file search).
     */
    public static final String SETTINGS_WHERE = SETTINGS + " (config/" + ua.zentix.almighty.documents.Portable.COMMON + ")";

    /**
     * {@code file} on {@code settings.toml} (G63, principle 6): the mod's settings in words, with history and undo through
     * the document store beside the file. Read by any agent; written and walked back only when the owner asks (a
     * request holding {@code almighty.file.settings}, the owner's by default: owner defaults such as the journal's size, the
     * journal's bounds and message limits live here). Checked against the declared settings; the machine's own keys
     * keep their current values. Both loaders read the file again when it changes.
     */
    private JsonObject settingsFile(Args a, String action) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
        Path root = dir.getParent();
        var store = ua.zentix.almighty.documents.DocumentStore.at(root).declare(ua.zentix.almighty.documents.Settings.FILE, false);
        Path p = root.resolve(ua.zentix.almighty.documents.Settings.FILE);
        String current = Files.exists(p) ? Files.readString(p) : "";
        switch (action) {
            case "read" -> {
                JsonObject out = new JsonObject();
                out.addProperty("path", SETTINGS);
                out.addProperty("text", current);
                return out;
            }
            case "write" -> {
                if (!owner(a) && !may(a, Node.FILE_SETTINGS)) {
                    throw new RpcException(403, "policy", SETTINGS + " holds the owner's defaults: written only when the owner asks (or a role holding "
                            + Node.FILE_SETTINGS.key() + ")");
                }
                String text;
                try {
                    text = ua.zentix.almighty.documents.Settings.applied(a.string("text"), current.isEmpty() ? null : current);
                } catch (RuntimeException e) {
                    throw RpcException.badRequest(SETTINGS + " refused, the current one stays: not TOML: " + e.getMessage());
                }
                String why = ua.zentix.almighty.documents.Settings.error(text,
                        ua.zentix.almighty.voice.VoiceConfig.with(ua.zentix.almighty.GmConfig.ALL));
                if (why != null) throw RpcException.badRequest(SETTINGS + " refused, the current one stays: " + why);
                List<String> changed = ua.zentix.almighty.documents.Settings.changes(current, text);
                List<String> kept = ua.zentix.almighty.documents.Settings.machineKeys(a.string("text"));
                if (!changed.isEmpty()) store.write(ua.zentix.almighty.documents.Settings.FILE, text);
                JsonObject out = done(SETTINGS, "write", (changed.isEmpty() ? "nothing changed" : "applied (the loader reads it again within seconds)")
                        + (kept.isEmpty() ? "" : "; the machine's own keys change only by hand, kept as they were: " + String.join(", ", kept)));
                JsonArray list = new JsonArray();
                changed.forEach(list::add);
                out.add("changed", list);
                return out;
            }
            case "undo" -> {
                if (!owner(a)) throw new RpcException(403, "policy", SETTINGS + " is walked back only when the owner asks");
                if (store.undo(ua.zentix.almighty.documents.Settings.FILE) == null) throw RpcException.notFound("No earlier " + SETTINGS + " to go back to");
                return done(SETTINGS, "undo", "the text before the last write is back");
            }
            default -> throw RpcException.badRequest("action: read, write or undo");
        }
    }

    /**
     * G23: one example of every path this class writes into {@code config/almighty} through the store, and the path
     * patterns {@code file} accepts there; {@code PortableTest} checks each pattern has an example here and each example
     * travels with {@code /almighty export} unless {@link #STAYS} says why not. A new writer adds its example.
     */
    public static final List<String> WRITES = List.of("policy.toml", "scripts/x.groovy", "roles/x.md",
            "rights/x.json", "effects/x.json", "profiles/x.toml", APPROVED, "roles.json", "kind-grants.json", NORMS, WORLD);
    public static final List<Pattern> PATHS = List.of(SCRIPT, ROLE, TABLE);
    /** What never travels: approvals pin code to this server's owner (imported scripts wait for the new owner). */
    public static final java.util.Set<String> STAYS = java.util.Set.of(APPROVED);
    /** Documents only the owner undoes through {@code file} (their history is the store's, E4.2): a step back may grant. */
    private static final java.util.Set<String> OWNER_DOCUMENTS = java.util.Set.of(APPROVED, "roles.json", "kind-grants.json");

    private ua.zentix.almighty.documents.DocumentStore store(String path, boolean emptyDeletes) {
        return ua.zentix.almighty.documents.DocumentStore.at(dir).declare(path, emptyDeletes);
    }

    /**
     * {@code file {action: "undo", path}} for a document other than policy.toml (E4.2): scripts,
     * script approvals, granted roles and grants to roles. Only the owner: putting back an earlier text may grant
     * (a revoked approval, an expired role) and scripts are the owner's code. Refused (409) after a hand edit since.
     */
    private JsonObject undoDocument(Args a, String path) throws IOException, RpcException {
        // Approvals, granted roles, grants to roles, the profile and the rights tables: a step back may grant, so the
        // owner's alone whatever row is lowered (E4.5 review, G15); roles and scripts follow their area's row.
        Node row = walksBack(path);
        if (row == null ? !owner(a) : !may(a, row)) throw new RpcException(403, "policy", path + " is walked back only when the owner asks");
        try {
            var r = store(path, ROLE.matcher(path).matches() || TABLE.matcher(path).matches()).undo(path);
            if (r == null) throw RpcException.notFound("No earlier " + path + " saved");
            if (r.reload() != null) throw new RpcException(500, "reload", r.reload());
            return done(path, "undo", "the earlier text is back");
        } catch (ua.zentix.almighty.documents.DocumentStore.Invalid e) {
            throw RpcException.badRequest(e.getMessage());
        } catch (ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        }
    }

    /** Where {@code file {action: "history"}} finds a table's earlier texts (the profile choice and datapacks keep none here). */
    @Override
    public ua.zentix.almighty.documents.FileTree.StoredAt stored(String path) {
        if (document(path).equals(NORMS)) return norms == null ? null : new ua.zentix.almighty.documents.FileTree.StoredAt(
                ua.zentix.almighty.documents.DocumentStore.at(norms.file(!path.equals(NORMS)).getParent()), NORMS);
        if (path.equals(SETTINGS)) return new ua.zentix.almighty.documents.FileTree.StoredAt(
                ua.zentix.almighty.documents.DocumentStore.at(dir.getParent()), ua.zentix.almighty.documents.Settings.FILE);
        if (path.equals("policy.toml") || SCRIPT.matcher(path).matches() || ROLE.matcher(path).matches() || TABLE.matcher(path).matches()) {
            return new ua.zentix.almighty.documents.FileTree.StoredAt(ua.zentix.almighty.documents.DocumentStore.at(dir), path);
        }
        return null;
    }

    /**
     * The owner's tables under {@code file} ({@code documents/FileTree} hands them here): {@code {action: list | read |
     * write | undo, path?, text?}}. Bridge thread (small files).
     */
    @Override
    public JsonObject call(Args a) throws RpcException {
        String action = a.string("action");
        try {
            String path = a.has("path") ? a.string("path") : null;
            if (path != null && (document(path).equals(NORMS) || document(path).equals(WORLD))) return setupFile(a, action, path);
            if (path != null && path.startsWith(ua.zentix.almighty.packs.DataPacks.DIR)) return packFile(a, action, path);
            if (SETTINGS.equals(path)) return settingsFile(a, action);
            return switch (action) {
                case "list" -> list();
                case "read" -> read(a, a.string("path"));
                case "write" -> write(a, a.string("path"), a.string("text"), "write");
                case "undo" -> path == null || path.equals("policy.toml") ? undo(a)
                        : OWNER_DOCUMENTS.contains(path) ? undoDocument(a, path) : undoDocument(a, rel(resolve(path)));
                default -> throw RpcException.badRequest("action: list, read, write or undo");
            };
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        } catch (ua.zentix.almighty.documents.DocumentStore.Invalid e) {
            throw RpcException.badRequest(e.getMessage());
        } catch (ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        }
    }

    private JsonObject list() throws IOException {
        JsonArray files = new JsonArray();
        List<Path> paths = new ArrayList<>();
        paths.add(dir.resolve("policy.toml"));
        Path scripts = dir.resolve("scripts");
        if (Files.isDirectory(scripts)) {
            try (DirectoryStream<Path> s = Files.newDirectoryStream(scripts, "*.groovy")) {
                s.forEach(paths::add);
            }
        }
        Path roles = dir.resolve("roles");
        if (Files.isDirectory(roles)) {
            try (DirectoryStream<Path> s = Files.newDirectoryStream(roles, "*.md")) {
                s.forEach(paths::add);
            }
        }
        for (String sub : List.of("rights", "effects", "profiles")) {
            Path d = dir.resolve(sub);
            if (!Files.isDirectory(d)) continue;
            try (DirectoryStream<Path> st = Files.newDirectoryStream(d)) {
                st.forEach(x -> {
                    if (TABLE.matcher(dir.relativize(x).toString().replace('\\', '/')).matches()) paths.add(x);
                });
            }
        }
        // The mod's settings file first: every setting of the mod is a table of this list (game 07.12: the GM looked
        // for a setting and found no file holding it).
        Path settings = dir.getParent().resolve(ua.zentix.almighty.documents.Settings.FILE);
        if (Files.isRegularFile(settings)) {
            JsonObject f = new JsonObject();
            f.addProperty("path", SETTINGS);
            f.addProperty("bytes", Files.size(settings));
            files.add(f);
        }
        for (Path p : paths) {
            if (!Files.isRegularFile(p)) continue;
            JsonObject f = new JsonObject();
            f.addProperty("path", dir.relativize(p).toString().replace('\\', '/'));
            f.addProperty("bytes", Files.size(p));
            files.add(f);
        }
        if (norms != null) {
            for (boolean world : new boolean[] {false, true}) {
                for (Path p : List.of(norms.file(world), world ? profiles.worldToml() : profiles.serverToml())) {
                    if (!Files.isRegularFile(p)) continue;
                    JsonObject f = new JsonObject();
                    f.addProperty("path", Setup.path(p.getFileName().toString(), world));
                    f.addProperty("bytes", Files.size(p));
                    if (world) f.addProperty("world", true);
                    files.add(f);
                }
            }
        }
        // The GM's datapacks (E6.3, G27): listed under the path file reads and writes them by, datapacks/<name>.
        if (dataPacks != null) {
            for (String name : dataPacks.names()) {
                Path p = dataPacks.declared(name).root().resolve(ua.zentix.almighty.packs.DataPacks.doc(name));
                if (!Files.isRegularFile(p)) continue;
                JsonObject f = new JsonObject();
                f.addProperty("path", ua.zentix.almighty.packs.DataPacks.DIR + name);
                f.addProperty("bytes", Files.size(p));
                f.addProperty("world", true);
                files.add(f);
            }
        }
        JsonObject out = new JsonObject();
        out.add("files", files);
        out.addProperty("history", history().size());
        return out;
    }

    private JsonObject read(Args a, String path) throws IOException, RpcException {
        Path p = resolve(path);
        // Scripts are the owner's code (they may hold anything the owner wrote): only the owner reads them here.
        if (SCRIPT.matcher(path).matches() && !may(a, Node.FILE_SCRIPTS)) throw new RpcException(403, "policy", "Scripts are read only when the owner asks");
        if (!Files.isRegularFile(p)) throw RpcException.notFound("No " + path);
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("text", Files.readString(p, StandardCharsets.UTF_8));
        return out;
    }

    private List<Path> history() throws IOException {
        return PolicyFile.store(dir.resolve("policy.toml")).history("policy.toml");
    }

    /**
     * Whether the call comes from the owner: the console or an internal caller, or a request whose player is the
     * owner. The agent unasked is never the owner here, whatever its floor (on a private server too): its own
     * initiative gets the friction.
     */
    private boolean owner(Args a) throws RpcException {
        if (a.caller().agent() == null) return true;
        Gate.Rights r = gate.rights(a.caller(), a.raw());
        return r.ticket() != null && r.owner();
    }

    /**
     * Whether this call may change the area {@code n} names (E4.5, principle 6: the same rights table decides): the
     * console or an internal caller always; a request whose player's rights hold the node (the owner always, the
     * table's owner short-circuit; others only where the owner's rights files lowered its row), capped by the agent's
     * ceiling; the agent unasked never (its own initiative gets the friction instead).
     */
    /** Decides a set of effect and content kinds with a caller's rights (G91; the server's decision by kind). */
    public interface KindCheck {
        void check(Gate.Rights rights, java.util.Set<String> kinds) throws RpcException;
    }

    private volatile KindCheck kindCheck;

    public void kindCheck(KindCheck k) {
        this.kindCheck = k;
    }

    public boolean may(Args a, Node n) throws RpcException {
        if (a.caller().agent() == null) return true;
        Gate.Rights r = gate.rights(a.caller(), a.raw());
        return r.ticket() != null && gate.holds(r, n, null);
    }

    /**
     * The row that decides who may put back an earlier text of {@code path} (E4.5, #590): its area's, or null where
     * only the owner may, because a step back may grant and cannot wait for the owner as a write that grants does: the
     * policy, the world's profile, approvals, granted roles, grants to roles and the rights, effect and profile tables.
     * One rule for {@code file {action: undo}} and an undo of a change that wrote the file ({@code audit/Undo}).
     */
    public static Node walksBack(String path) {
        // Only the areas named here; anything else (the policy, the profile, approvals, grants, the rights tables,
        // settings, the GM's datapacks, a path this list does not know) is the owner's (review of #602).
        if (path.equals(NORMS)) return Node.FILE_NORMS;
        if (ROLE.matcher(path).matches()) return Node.FILE_ROLES;
        if (SCRIPT.matcher(path).matches() && !OWNER_DOCUMENTS.contains(path)) return Node.FILE_SCRIPTS;
        return null;
    }

    /** The area (its {@code almighty.file.<area>} row) a path of {@code file} belongs to. */
    static Node area(String path) {
        if (path.equals(NORMS)) return Node.FILE_NORMS;
        if (path.equals(WORLD)) return Node.FILE_WORLD;
        if (ROLE.matcher(path).matches()) return Node.FILE_ROLES;
        if (SCRIPT.matcher(path).matches()) return Node.FILE_SCRIPTS;
        return Node.FILE_POLICY;
    }

    /** A proposal for {@code path} the owner applied with their own click (F16; G15 for the active profile's table). */
    private static boolean applied(String path) {
        Confirmations.Pending running = Confirmations.running();
        return running != null && running.kind == Confirmations.Kind.REQUESTER && running.method.equals("file")
                && running.confirmer != null && running.confirmer.equals(running.requester)
                && path.equals(ua.zentix.almighty.platform.JsonFields.string(running.params(), "path", null));
    }

    /** This exact call was allowed in game by a holder of almighty.policy.approve (the owner's digest), not any admin ask. */
    private static boolean approved() {
        Confirmations.Pending running = Confirmations.running();
        return running != null && running.kind == Confirmations.Kind.ADMIN && running.method.equals("file")
                && running.node == Node.POLICY_APPROVE && running.decider != null;
    }

    /**
     * Undo the last policy change: a write of the newest saved version's exact text (so an approval, if it grants,
     * is bound to that text), with the same friction. The restored entry leaves the history; the undone version is
     * kept in {@code policy.history/undone/}.
     */
    private JsonObject undo(Args a) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
        synchronized (PolicyFile.LOCK) {
            List<Path> h = history();
            if (h.isEmpty()) throw RpcException.notFound("No earlier policy saved");
            Path last = h.get(h.size() - 1);
            JsonObject p = new JsonObject();
            p.addProperty("action", "write");
            p.addProperty("path", "policy.toml");
            p.addProperty("text", Files.readString(last, StandardCharsets.UTF_8));
            p.addProperty("undo_of", last.getFileName().toString());
            if (a.raw().has("for")) p.add("for", a.raw().get("for"));
            return write(new Args(p, a.caller()), "policy.toml", p.get("text").getAsString(), "undo");
        }
    }

    private JsonObject write(Args a, String path, String text, String what) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
        Path p = resolve(path);
        boolean owner = owner(a);
        Node area = area(path);
        if (!owner && a.caller().requester() != null && !approved() && !may(a, area)) {
            throw new RpcException(403, "policy", "Players cannot change " + path + " (only the owner, a role holding " + area.key()
                    + ", or restricting changes by the agent)");
        }
        if (TABLE.matcher(path).matches()) {
            if (!owner && a.caller().agent() != null) throw new RpcException(403, "policy", path + " decides rights: written only when the owner asks");
            if (!text.isEmpty()) {
                String why = tableError(path, text);
                if (why != null) throw RpcException.badRequest(path + " refused, the current one stays: " + why);
            }
            // The world's active profile edited so that it grants: the same owner's click a granting profile choice needs
            // (F16: the owner's words may be misread), with the server's own rendered summary. Another profile grants
            // nothing until chosen, and choosing it is decided then.
            if (path.startsWith("profiles/") && profiles != null && a.caller().agent() != null) {
                String name = path.substring("profiles/".length(), path.length() - ".toml".length());
                Profiles.Profile old = profiles.all().get(name);
                if (old != null && profiles.active() != null && name.equals(profiles.active().name())) {
                    Profiles.Profile neu;
                    try {
                        neu = text.isEmpty() ? null : Profiles.parse(name, "config", text);
                    } catch (Profiles.Invalid e) {
                        throw RpcException.badRequest(path + " refused: " + e.getMessage());
                    }
                    // Removing the owner's copy brings the template back, which may grant too: asked the same way.
                    String grants = neu == null ? "the template's own rows instead of the owner's copy" : Setup.grants(old, neu);
                    if (grants != null && !applied(path)) {
                        JsonObject proposal = a.raw().deepCopy();
                        proposal.remove(Summary.PARAM);
                        throw asker.propose(new Args(proposal, a.caller()), "Change the " + name + " profile this world uses", grants,
                                "the owner (the world's own profile)");
                    }
                }
            }
            if (text.isEmpty()) {
                if (Files.exists(p)) store(path, true).write(path, "");
                return done(path, what, "removed; the mod's or datapacks' table applies again");
            }
            store(path, true).write(path, text);
            return done(path, what, "written; read again within seconds");
        }
        if (ROLE.matcher(path).matches()) {
            // A game master's role is who it is on this server: the owner's words only (E7.2). Empty: back to the template.
            if (!may(a, Node.FILE_ROLES)) throw new RpcException(403, "policy", "A game master's role is written only when the owner asks");
            if (text.isEmpty()) {
                if (Files.exists(p)) store(path, true).write(path, "");
                return done(path, what, "removed; this game master is the Companion again");
            }
            store(path, true).write(path, text);
            return done(path, what, "written; it is that game master's role from its next request");
        }
        if (!path.equals("policy.toml")) {
            // Scripts run code in the server JVM: only the owner writes them (and approves them to run, step 11).
            if (!may(a, Node.FILE_SCRIPTS)) throw new RpcException(403, "policy", "Scripts are written only when the owner asks");
            store(path, false).write(path, text);
            return done(path, what, "written; it runs only after the owner approves it (/almighty script approve)");
        }
        Policy neu;
        try {
            neu = Policy.parse(text);
        } catch (Policy.Invalid e) {
            throw RpcException.badRequest("policy.toml refused, the current one stays: " + e.getMessage());
        }
        boolean approved = approved();
        synchronized (PolicyFile.LOCK) {
            // Compared with the policy as it is now, under the lock (another write may have just landed).
            Policy old = policies.current();
            if (!old.owners().isEmpty() && neu.owners().isEmpty()) throw RpcException.conflict("This would remove the last owner: refused");
            String host = PolicyEdits.hostLevel(old, neu);
            if (host != null && a.caller().agent() != null) {
                throw new RpcException(403, "policy", "Only the console can do this (" + host + "): the owner edits policy.toml there");
            }
            String base = sha(Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : "");
            if (!owner && !approved) {
                String grants = PolicyEdits.grants(old, neu);
                // The agent's own initiative, granting something: one owner's approval, through the quiet digest. The
                // proposal carries the file it was made against (rights audit m3), so an approval cannot silently
                // revert an edit made since, and the grants shown are the grants applied.
                if (grants != null) {
                    JsonObject proposal = a.raw().deepCopy();
                    proposal.addProperty(BASE, base);
                    throw asker.ask(new Args(proposal, a.caller()), grants);
                }
            }
            if (Confirmations.running() != null && a.raw().has(BASE) && !a.raw().get(BASE).getAsString().equals(base)) {
                throw RpcException.conflict("policy.toml changed after this was proposed: not applied; the agent proposes it again against the current file");
            }
            // G52: the owner's request applies a grant at once; what it grants, as the server reads the two files (never
            // the agent's summary), goes to them with [Undo], as grant's receipt.
            String ownerGrants = owner && a.caller().agent() != null && a.caller().requester() != null ? PolicyEdits.grants(old, neu) : null;
            apply(p, text, a.raw().has("undo_of") ? a.raw().get("undo_of").getAsString() : null);
            if (ownerGrants != null) {
                asker.receipt(a.caller().requester(), "policy.toml (sha256 " + sha(text) + ") grants " + ownerGrants,
                        gate.rights(a.caller(), a.raw()).ticket().name() + "'s words via " + a.caller().name());
            }
            if (!owner && !approved) {
                asker.told("The agent " + a.caller().name() + " changed policy.toml " + (a.caller().requester() != null
                        ? "at a request holding " + Node.FILE_POLICY.key() : "on its own") + " (only restricting; sha256 " + sha(text)
                        + "). Undo: /almighty policy undo");
            }
        }
        return done(path, what, owner ? "applied (asked by the owner)" : approved ? "applied (approved by the owner)" : "applied (it only restricts)");
    }

    /** {@code /almighty policy undo}: the owner at the console or in game; no friction beyond validation. */
    public String undoByOwner() {
        JsonObject p = new JsonObject();
        p.addProperty("action", "undo");
        try {
            undo(new Args(p, ua.zentix.almighty.bridge.Caller.INTERNAL));
            return null;
        } catch (IOException | RpcException | ua.zentix.almighty.documents.DocumentStore.Invalid
                 | ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            return e.getMessage();
        }
    }

    /**
     * Write the new text through the document store: the old text kept in history, or, with {@code undoOf} naming the
     * newest entry holding exactly this text, that entry's undo (it leaves the history; the undone text goes to
     * {@code policy.history/undone/}; refused after a hand edit since).
     */
    private void apply(Path p, String text, String undoOf) throws IOException, RpcException {
        try {
            PolicyFile.write(p, text, undoOf);
        } catch (ua.zentix.almighty.documents.DocumentStore.Invalid e) {
            throw RpcException.badRequest(e.getMessage());
        } catch (ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        }
        String reloaded = policies.reload();
        if (reloaded != null) throw new RpcException(500, "reload", reloaded);
    }

    /**
     * Owner-approved scripts (plan 4.12): {@code scripts/<name>.groovy} runs by name only while its SHA-256 matches
     * the one the owner pinned with {@code /almighty script approve <name>} ({@code scripts/approved.json}). Any edit
     * of the file (by the owner, or anyone with file access) needs a new approval.
     */
    public String approvedScript(String name) throws RpcException {
        Path p = resolve("scripts/" + name + ".groovy");
        try {
            if (!Files.isRegularFile(p)) throw RpcException.notFound("No script " + name + " in config/almighty/scripts");
            String code = Files.readString(p, StandardCharsets.UTF_8);
            String pinned = approvals().has(name) ? approvals().get(name).getAsString() : null;
            if (pinned == null) throw new RpcException(403, "policy", "Script " + name + " is not approved: the owner runs /almighty script approve " + name);
            if (!pinned.equals(fullSha(code))) throw new RpcException(403, "policy", "Script " + name + " changed since the owner approved it: /almighty script approve " + name + " again");
            return code;
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        }
    }

    /** {@code /almighty script approve|revoke <name>}: pin or drop the file's hash. Returns null, or why not. */
    public String approve(String name, boolean approve) {
        synchronized (PolicyFile.LOCK) {
            try {
                Path p = resolve("scripts/" + name + ".groovy");
                JsonObject all = approvals();
                if (approve) {
                    if (!Files.isRegularFile(p)) return "No script " + name + " in config/almighty/scripts";
                    all.addProperty(name, fullSha(Files.readString(p, StandardCharsets.UTF_8)));
                } else if (all.remove(name) == null) {
                    return "Script " + name + " was not approved";
                }
                // A document with history (E4.2): the pins an approval or a revoke replaced can be walked back.
                store(APPROVED, false).write(APPROVED, new com.google.gson.GsonBuilder().setPrettyPrinting().create().toJson(all));
                return null;
            } catch (IOException | RpcException | ua.zentix.almighty.documents.DocumentStore.Invalid
                     | ua.zentix.almighty.documents.DocumentStore.Conflict e) {
                return e.getMessage();
            }
        }
    }

    /** Approved names (and whether each file still matches). */
    public JsonObject approvedList() throws IOException {
        JsonObject out = new JsonObject();
        for (var e : approvals().entrySet()) {
            Path p = dir.resolve("scripts").resolve(e.getKey() + ".groovy");
            out.addProperty(e.getKey(), Files.isRegularFile(p) && e.getValue().getAsString().equals(fullSha(Files.readString(p, StandardCharsets.UTF_8)))
                    ? "approved" : "changed or missing: approve again");
        }
        return out;
    }

    private JsonObject approvals() throws IOException {
        Path f = dir.resolve("scripts").resolve("approved.json");
        if (!Files.isRegularFile(f)) return new JsonObject();
        try {
            return com.google.gson.JsonParser.parseString(Files.readString(f, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException e) {
            throw new IOException("scripts/approved.json is not readable: " + e.getMessage());
        }
    }

    static String fullSha(String text) {
        try {
            return java.util.HexFormat.of().formatHex(java.security.MessageDigest.getInstance("SHA-256").digest(text.getBytes(StandardCharsets.UTF_8)));
        } catch (java.security.NoSuchAlgorithmException e) {
            throw new IllegalStateException(e);
        }
    }

    private static JsonObject done(String path, String what, String how) {
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("done", what);
        out.addProperty("how", how);
        if (path.equals("policy.toml")) out.addProperty("undo", "file {action: \"undo\"} or /almighty policy undo");
        else out.addProperty("undo", "file {action: \"undo\", path: \"" + path + "\"} (the owner)");
        return out;
    }
}
