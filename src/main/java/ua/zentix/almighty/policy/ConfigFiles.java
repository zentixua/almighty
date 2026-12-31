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
import java.util.List;
import java.util.regex.Pattern;

/**
 * Almighty's own files, read and written by the agent when asked (step 10): {@code policy.toml} and
 * {@code scripts/<name>.groovy}, nothing else. Files stay the single source of truth; every policy write is
 * validated (the old file stays on any error), written through the config root's document store (the old text
 * in {@code policy.history/}, an undo refused after a hand edit) and applied live. Friction
 * follows origin:
 * <ul>
 * <li>the owner (an owner's request, the console, an owner client) — applied at once; only host-level changes
 * (an agent raised to an owner ceiling) need the console;</li>
 * <li>a player's request — only for an area whose row the player's rights hold ({@code almighty.file.<area>}:
 * {@link #area}; every area is the owner's by default, and the owner's {@code config/almighty/rights/} lowers one);
 * a holder who is not the owner gets the agent's friction for grants (policy.toml asks the owner, a granting
 * profile needs the owner's click);</li>
 * <li>the agent's own initiative — a change that only restricts applies at once; one that grants anything waits
 * for one owner's approval (the admin digest, decided by a holder of {@code almighty.policy.approve}).</li>
 * </ul>
 */
public final class ConfigFiles implements ua.zentix.almighty.documents.FileTree.Tables {
    private static final Pattern SCRIPT = Pattern.compile("scripts/[a-z0-9_-]{1,40}\\.groovy");
    /** A game master's role in the owner's words ({@code roles/<agent>.md}; none: the Companion). */
    private static final Pattern ROLE = Pattern.compile("roles/[a-z0-9_-]{1,40}\\.md");
    /**
     * The owner's rights, effect and profile tables (principle 6): {@code rights/<name>.json} (method defaults),
     * {@code effects/<name>.json} (effect kinds), {@code profiles/<name>.toml} (the owner's copy of a profile). They
     * decide rights, so the owner's alone: validated, kept with history and undo by the store, read again by their own
     * readers within seconds; empty text removes one.
     */
    static final Pattern TABLE = Pattern.compile("(rights|effects)/[a-z0-9_-]{1,40}\\.json|profiles/[a-z0-9_-]{1,40}\\.toml");

    private final Path dir;
    private final Policies policies;
    private final Gate gate;
    private final Asker asker;
    private final ScriptApprovals scripts;

    /** Asks an owner to approve a granting change; returns the 202 for the agent (the admin digest in game). */
    public interface Asker {
        RpcException ask(Args a, String grants);

        /** Put a server-rendered proposal to the owner (setup); the exact call runs when they apply it. */
        default RpcException propose(Args a, String display, String details, String who) {
            return RpcException.hard("No one can apply this here");
        }

        /** Tell the owners a change the agent made on its own (restricting, so it applied at once). */
        default void told(String text) {}

        /** The receipt of a grant the owner's request applied at once: the server's words, with [Undo]. */
        default void receipt(java.util.UUID to, String words, String by) {}
    }

    /** The policy text a granting proposal was made against (set by the server at ask time, never by the agent). */
    static final String BASE = "_policy_base";

    /** The history entry an undo of the policy goes back to (set by the server, kept in a proposal until it is allowed). */
    static final String UNDO_OF = "_undo_of";

    /** Almighty's config folder ({@code config/almighty}). */
    public Path dir() {
        return dir;
    }

    public ConfigFiles(Path dir, Policies policies, Gate gate, Asker asker) {
        this.dir = dir;
        this.policies = policies;
        this.gate = gate;
        this.asker = asker;
        this.scripts = new ScriptApprovals(ua.zentix.almighty.documents.DocumentStore.at(dir));
    }

    /** Which scripts the owner approved to run by name. */
    public ScriptApprovals scripts() {
        return scripts;
    }

    /**
     * What the owner says the server is: {@code norms.md} (the house norms) and {@code world.toml} (the
     * profile), the server's; under {@code world/} this world's own, which win here.
     */
    private ua.zentix.almighty.knowledge.Norms norms;
    private Profiles.Loaded profiles;

    public ConfigFiles world(ua.zentix.almighty.knowledge.Norms norms, Profiles.Loaded profiles) {
        this.norms = norms;
        this.profiles = profiles;
        return this;
    }

    /** The game master's datapacks: {@code datapacks/<name>} under {@code file}, written only with {@code packs.write}. */
    private ua.zentix.almighty.packs.DataPacks dataPacks;

    public ConfigFiles datapacks(ua.zentix.almighty.packs.DataPacks packs) {
        this.dataPacks = packs;
        return this;
    }

    /** One file of the pack {@code text} from {@code offset} on, at most a file's length, with the pack's version. */
    static JsonObject part(JsonObject out, String text, String inside, int offset) throws RpcException {
        JsonObject files = com.google.gson.JsonParser.parseString(text).getAsJsonObject().getAsJsonObject("files");
        if (files == null || !files.has(inside)) throw RpcException.notFound("No " + inside + " in this pack; read the pack for its files");
        out.add("text", files.get(inside));
        ua.zentix.almighty.documents.FileTree.part(out, offset);
        out.addProperty("version", ua.zentix.almighty.documents.FileTree.version(text));
        return out;
    }

    /**
     * {@code file} on {@code datapacks/<name>}: the pack as one document ({@code {"files": {"data/<ns>/…": text}}}),
     * read by any agent, written and walked back only by a holder of {@code almighty.packs.write} (the owner by
     * default: a pack's functions run every tick at level 2); the fence refuses Almighty's own data. {@code read} of
     * {@code datapacks/<name>/data/<ns>/…} is one file of it, in parts from {@code offset}: a pack may be too long for
     * one answer.
     */
    private JsonObject packFile(Args a, String action, String path) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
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
                // Below the owner, what the pack defines is decided by kind as the writer's own calls are.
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
                landed(store.write(doc, a.string("text"), madeFrom(a), null));
                JsonObject out = done(path, "write", "written to datapacks/" + ua.zentix.almighty.packs.DataPacks.PREFIX + name
                        + "; enable it with the command datapack enable \"" + ua.zentix.almighty.packs.DataPacks.packId(name) + "\"");
                out.addProperty("pack", ua.zentix.almighty.packs.DataPacks.packId(name));
                // Start-up data (worldgen, dimension types …) acts only from the next start.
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
                // The kinds of what it defines, so lifting the pack row later has kinds to decide.
                JsonObject kinds = dataPacks.kinds(name);
                if (kinds != null) out.add("classified", kinds);
                return out;
            }
            case "undo" -> {
                if (!may(a, Node.PACKS_WRITE)) throw new RpcException(403, "policy", "Datapacks are walked back only when the owner asks");
                // An earlier version is restored without its kinds decided again (a write's check): below the
                // owner it could bring back what only the owner may hold (start-up data, the code kind), so only the
                // owner walks a pack back, as undo {change} does (walksBack).
                if (a.caller().agent() != null && !gate.rights(a.caller(), a.raw()).owner()) {
                    throw new RpcException(403, "policy", "A datapack's earlier version is restored only by the owner: its kinds are not decided again");
                }
                walkedBack(store.undo(doc), path);
                return done(path, "undo", "the earlier pack is back");
            }
            default -> throw RpcException.badRequest("action: read, write or undo (" + path + ")");
        }
    }

    static final String NORMS = "norms.md";
    static final String WORLD = "world.toml";

    /** The document a path of {@code file} names at either level ({@code world/norms.md} is {@code norms.md}). */
    private static String document(String path) {
        return path.equals(Setup.path(NORMS, true)) ? NORMS : path.equals(Setup.path(WORLD, true)) ? WORLD : path;
    }

    /** Norms and profile of either level, served under {@code file} beside the config ones; the same owner-origin rule. */
    private JsonObject setupFile(Args a, String action, String path) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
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
                    JsonObject done = norms.write(a.string("text"), may, world, madeFrom(a));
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
     * The profile, the server's or this {@code world}'s own: only an owner origin chooses it. The server's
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
                // A holder of file.world who is not the owner narrows at once; the owner's click is the owner's.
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
                // A policy edit that grants (owners, presets, ceilings) is the owner's file: only an owner approves it.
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
        return ua.zentix.almighty.documents.DocumentStore.sha(text).substring(0, 12);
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

    /** The mod's settings file, {@code config/almighty-common.toml}, by the name {@code file} knows it. */
    public static final String SETTINGS = "settings.toml";
    /**
     * Where a refusal says a setting lives: the name the agent's file tree shows, then the file on disk for the owner
     * (game 07.12b: a refusal naming only config/almighty-common.toml cost an agent a file search).
     */
    public static final String SETTINGS_WHERE = SETTINGS + " (config/" + ua.zentix.almighty.documents.Portable.COMMON + ")";

    /**
     * {@code file} on {@code settings.toml} (principle 6): the mod's settings in words, with history and undo through
     * the document store beside the file. Read by any agent; written and walked back only when the owner asks (a
     * request holding {@code almighty.file.settings}, the owner's by default: owner defaults such as the journal's size, the
     * journal's bounds and message limits live here). Checked against the declared settings; one the mod does not have is named and passed over; the machine's own keys
     * keep their current values. Both loaders read the file again when it changes.
     */
    private JsonObject writeSettings(Args a) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
        if (!owner(a) && !may(a, Node.FILE_SETTINGS)) {
            throw new RpcException(403, "policy", SETTINGS + " holds the owner's defaults: written only when the owner asks (or a role holding "
                    + Node.FILE_SETTINGS.key() + ")");
        }
        var at = stored(SETTINGS);
        String current = at.store().read(at.path()), text;
        // What is merged below is the caller's whole text: made from an older one it would take the newer back.
        if (madeFrom(a) != null && !madeFrom(a).equals(ua.zentix.almighty.documents.DocumentStore.sha(current))) {
            throw RpcException.conflict(SETTINGS + " changed after it was read: not written; read it again");
        }
        List<ua.zentix.almighty.platform.Setting<?>> declared = ua.zentix.almighty.voice.VoiceConfig.with(ua.zentix.almighty.GmConfig.ALL);
        List<String> unknown;
        try {
            unknown = ua.zentix.almighty.documents.Settings.unknown(a.string("text"), declared);
            text = ua.zentix.almighty.documents.Settings.applied(a.string("text"), current.isEmpty() ? null : current, declared);
        } catch (RuntimeException e) {
            throw RpcException.badRequest(SETTINGS + " refused, the current one stays: not TOML: " + e.getMessage());
        }
        if (!unknown.isEmpty() && !ua.zentix.almighty.documents.Settings.anyKnown(a.string("text"), declared)) {
            throw RpcException.badRequest(SETTINGS + ": nothing to set in this text: " + String.join("; ", unknown));
        }
        // What the text sets, and not what else the file holds: that stands in nobody's way.
        String why = ua.zentix.almighty.documents.Settings.error(a.string("text"), declared);
        if (why != null) throw RpcException.badRequest(SETTINGS + " refused, the current one stays: " + why);
        List<String> changed = ua.zentix.almighty.documents.Settings.changes(current, text);
        List<String> kept = ua.zentix.almighty.documents.Settings.machineKeys(a.string("text"));
        if (!changed.isEmpty()) at.store().write(at.path(), text, ua.zentix.almighty.documents.DocumentStore.sha(current), null);
        JsonObject out = done(SETTINGS, "write", (changed.isEmpty() ? "nothing changed (a setting the text leaves out keeps its value)" : "applied (the loader reads it again within seconds)")
                + (kept.isEmpty() ? "" : "; the machine's own keys change only by hand, kept as they were: " + String.join(", ", kept)));
        JsonArray list = new JsonArray();
        changed.forEach(list::add);
        out.add("changed", list);
        if (!unknown.isEmpty()) {
            JsonArray passed = new JsonArray();
            unknown.forEach(passed::add);
            out.add("passed_over", passed);
        }
        return out;
    }

    /**
     * One example of every path this class writes into {@code config/almighty} through the store, and the path
     * patterns {@code file} accepts there; {@code PortableTest} checks each pattern has an example here and each example
     * travels with {@code /almighty export} unless {@link #STAYS} says why not. A new writer adds its example.
     */
    public static final List<String> WRITES = List.of("policy.toml", "scripts/x.groovy", "roles/x.md",
            "rights/x.json", "effects/x.json", "profiles/x.toml", ScriptApprovals.FILE, "roles.json", "kind-grants.json", NORMS, WORLD);
    public static final List<Pattern> PATHS = List.of(SCRIPT, ROLE, TABLE);
    /** What never travels: approvals pin code to this server's owner (imported scripts wait for the new owner). */
    public static final java.util.Set<String> STAYS = java.util.Set.of(ScriptApprovals.FILE);

    /** Null for the script approvals too: nobody reads or writes them through {@code file}, it only walks them back. */
    @Override
    public ua.zentix.almighty.documents.FileTree.StoredAt stored(String path) {
        return path.equals(ScriptApprovals.FILE) ? null : place(path);
    }

    /**
     * Where a table's text and its earlier ones are, the document declared; null for what is no table of a store here (the
     * profile choice, whose undo is its call's, and datapacks).
     */
    private ua.zentix.almighty.documents.FileTree.StoredAt place(String path) {
        if (path.equals("policy.toml")) return new ua.zentix.almighty.documents.FileTree.StoredAt(PolicyFile.store(dir.resolve(path)), path);
        Path root = dir;
        String doc = path;
        if (document(path).equals(NORMS)) {
            if (norms == null) return null;
            root = norms.file(!path.equals(NORMS)).getParent();
            doc = NORMS;
        } else if (path.equals(SETTINGS)) {
            root = dir.getParent();
            doc = ua.zentix.almighty.documents.Settings.FILE;
        } else if (!path.equals(ScriptApprovals.FILE) && PATHS.stream().noneMatch(p -> p.matcher(path).matches())) {
            return null;
        }
        // A role or a table without a text is none; a script, the settings and the approvals stay as files.
        boolean emptyDeletes = ROLE.matcher(path).matches() || TABLE.matcher(path).matches();
        return new ua.zentix.almighty.documents.FileTree.StoredAt(ua.zentix.almighty.documents.DocumentStore.at(root).declare(doc, emptyDeletes), doc);
    }

    /** The path {@code file} knows the document {@code doc} of {@code store} by, or null when it is none of the owner's tables. */
    public String table(ua.zentix.almighty.documents.DocumentStore store, String doc) {
        Path root = store.root();
        if (root.equals(root(dir))) return doc.equals("policy.toml") || doc.equals(NORMS) || doc.equals(WORLD)
                || PATHS.stream().anyMatch(p -> p.matcher(doc).matches()) ? doc : null;
        if (root.equals(root(dir.getParent()))) return doc.equals(ua.zentix.almighty.documents.Settings.FILE) ? SETTINGS : null;
        if (norms == null || !root.equals(root(norms.file(true).getParent()))) return null;
        String pack = ua.zentix.almighty.packs.DataPacks.DIR + ua.zentix.almighty.packs.DataPacks.PREFIX;
        if (doc.startsWith(pack) && doc.endsWith(".json")) {
            return ua.zentix.almighty.packs.DataPacks.DIR + doc.substring(pack.length(), doc.length() - ".json".length());
        }
        return doc.equals(NORMS) || doc.equals(WORLD) ? Setup.path(doc, true) : null;
    }

    private static Path root(Path folder) {
        return folder.toAbsolutePath().normalize();
    }

    /** {@code at}, or why {@code file} knows no such table (null). */
    private static ua.zentix.almighty.documents.FileTree.StoredAt known(ua.zentix.almighty.documents.FileTree.StoredAt at) throws RpcException {
        if (at == null) throw RpcException.badRequest("path: policy.toml, " + SETTINGS + ", scripts/<name>.groovy, roles/<agent>.md, rights/<name>.json, "
                + "effects/<name>.json, profiles/<name>.toml (lowercase letters, digits, - and _), " + NORMS + " or " + WORLD
                + " (this world's own: " + Setup.path(NORMS, true) + ", " + Setup.path(WORLD, true) + ")");
        return at;
    }

    /**
     * The hash of the text a write was made from ({@code base}, which {@code documents/FileTables} gives whole), for the store
     * to compare as it writes; null: none named.
     */
    private static String madeFrom(Args a) throws RpcException {
        String base = a.string("base", null);
        if (base == null) return null;
        return base.equals(ua.zentix.almighty.documents.FileTree.NEW) ? ua.zentix.almighty.documents.DocumentStore.sha("") : base;
    }

    /** What a write or an undo of a store came to: 500 when the live state did not follow. */
    private static void landed(ua.zentix.almighty.documents.DocumentStore.Result r) throws RpcException {
        if (r.reload() != null) throw new RpcException(500, "reload", r.reload());
    }

    private static void walkedBack(ua.zentix.almighty.documents.DocumentStore.Result r, String path) throws RpcException {
        if (r == null) throw RpcException.notFound("No earlier " + path + " saved");
        landed(r);
    }

    /**
     * The owner's tables under {@code file} ({@code documents/FileTree} hands them here): {@code {action: list | read |
     * write | undo, path?, text?}}. Bridge thread (small files).
     */
    @Override
    public JsonObject call(Args a) throws RpcException {
        String action = a.string("action");
        try {
            if (action.equals("list")) return list();
            String path = action.equals("undo") && !a.has("path") ? "policy.toml" : a.string("path");
            if (document(path).equals(NORMS) || document(path).equals(WORLD)) return setupFile(a, action, path);
            if (path.startsWith(ua.zentix.almighty.packs.DataPacks.DIR)) return packFile(a, action, path);
            return switch (action) {
                case "read" -> read(a, path);
                case "write" -> path.equals(SETTINGS) ? writeSettings(a) : path.equals("policy.toml") ? writePolicy(a, a.string("text"), "write")
                        : write(a, path, a.string("text"));
                case "undo" -> path.equals("policy.toml") ? undoPolicy(a) : undo(a, path);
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
        // The mod's settings file first: every setting of the mod is a table of this list (game 07.12: the GM looked
        // for a setting and found no file holding it).
        listed(files, SETTINGS, dir.getParent().resolve(ua.zentix.almighty.documents.Settings.FILE), false);
        listed(files, "policy.toml", dir.resolve("policy.toml"), false);
        for (String sub : List.of("scripts", "roles", "rights", "effects", "profiles")) {
            if (!Files.isDirectory(dir.resolve(sub))) continue;
            try (DirectoryStream<Path> s = Files.newDirectoryStream(dir.resolve(sub))) {
                for (Path p : s) {
                    String path = sub + "/" + p.getFileName();
                    if (PATHS.stream().anyMatch(x -> x.matcher(path).matches())) listed(files, path, p, false);
                }
            }
        }
        if (norms != null) {
            for (boolean world : new boolean[] {false, true}) {
                listed(files, Setup.path(NORMS, world), norms.file(world), world);
                listed(files, Setup.path(WORLD, world), world ? profiles.worldToml() : profiles.serverToml(), world);
            }
        }
        // The GM's datapacks: listed under the path file reads and writes them by, datapacks/<name>.
        if (dataPacks != null) {
            for (String name : dataPacks.names()) {
                listed(files, ua.zentix.almighty.packs.DataPacks.DIR + name,
                        dataPacks.declared(name).root().resolve(ua.zentix.almighty.packs.DataPacks.doc(name)), true);
            }
        }
        JsonObject out = new JsonObject();
        out.add("files", files);
        return out;
    }

    private static void listed(JsonArray files, String path, Path file, boolean world) throws IOException {
        if (!Files.isRegularFile(file)) return;
        JsonObject f = new JsonObject();
        f.addProperty("path", path);
        f.addProperty("bytes", Files.size(file));
        if (world) f.addProperty("world", true);
        files.add(f);
    }

    private JsonObject read(Args a, String path) throws IOException, RpcException {
        var at = known(stored(path));
        // Scripts are the owner's code (they may hold anything the owner wrote): only the owner reads them here.
        if (SCRIPT.matcher(path).matches() && !may(a, Node.FILE_SCRIPTS)) throw new RpcException(403, "policy", "Scripts are read only when the owner asks");
        // No settings file yet is one that says nothing: every default holds.
        if (!Files.isRegularFile(at.store().file(at.path())) && !path.equals(SETTINGS)) throw RpcException.notFound("No " + path);
        JsonObject out = new JsonObject();
        out.addProperty("path", path);
        out.addProperty("text", at.store().read(at.path()));
        return out;
    }

    /**
     * {@code file {action: "undo", path}} for a table other than policy.toml, and for the script approvals
     *. A step back may grant (a revoked approval), so it is the owner's alone but
     * where {@link #walksBack} names the area's row. Refused (409) after a hand edit since.
     */
    private JsonObject undo(Args a, String path) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
        var at = known(place(path));
        Node row = walksBack(path);
        if (row == null ? !owner(a) : !may(a, row)) throw new RpcException(403, "policy", path + " is walked back only when the owner asks");
        walkedBack(at.store().undo(at.path()), path);
        return done(path, "undo", "the earlier text is back");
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

    /** Decides a set of effect and content kinds with a caller's rights (the server's decision by kind). */
    public interface KindCheck {
        void check(Gate.Rights rights, java.util.Set<String> kinds) throws RpcException;
    }

    private volatile KindCheck kindCheck;

    public void kindCheck(KindCheck k) {
        this.kindCheck = k;
    }

    /**
     * Whether this call may change the area {@code n} names (principle 6: the same rights table decides): the
     * console or an internal caller always; a request whose player's rights hold the node (the owner always, the
     * table's owner short-circuit; others only where the owner's rights files lowered its row), capped by the agent's
     * ceiling; the agent unasked never (its own initiative gets the friction instead).
     */
    private boolean may(Args a, Node n) throws RpcException {
        if (a.caller().agent() == null) return true;
        Gate.Rights r = gate.rights(a.caller(), a.raw());
        return r.ticket() != null && gate.holds(r, n, null);
    }

    /**
     * The row that decides who may put back an earlier text of {@code path} (#590): its area's, or null where
     * only the owner may, because a step back may grant and cannot wait for the owner as a write that grants does: the
     * policy, the world's profile, approvals, granted roles, grants to roles and the rights, effect and profile tables.
     * One rule for {@code file {action: undo}} and an undo of a change that wrote the file ({@code audit/Undo}).
     */
    public static Node walksBack(String path) {
        // Only the areas named here; anything else (the policy, the profile, approvals, grants, the rights tables,
        // settings, the GM's datapacks, a path this list does not know) is the owner's.
        if (path.equals(NORMS)) return Node.FILE_NORMS;
        if (ROLE.matcher(path).matches()) return Node.FILE_ROLES;
        if (SCRIPT.matcher(path).matches()) return Node.FILE_SCRIPTS;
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

    /** A proposal for {@code path} the owner applied with their own click (also for the active profile's table). */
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
     * is bound to that text), with the same friction. The restored entry leaves the history; the undone version comes
     * back with an undo of this change.
     */
    private JsonObject undoPolicy(Args a) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
        synchronized (PolicyFile.LOCK) {
            List<Path> h = history();
            if (h.isEmpty()) throw RpcException.notFound("No earlier policy saved");
            Path last = h.get(h.size() - 1);
            JsonObject p = new JsonObject();
            p.addProperty("action", "write");
            p.addProperty("path", "policy.toml");
            p.addProperty("text", Files.readString(last, StandardCharsets.UTF_8));
            p.addProperty(UNDO_OF, last.getFileName().toString());
            if (a.raw().has("for")) p.add("for", a.raw().get("for"));
            return writePolicy(new Args(p, a.caller()), p.get("text").getAsString(), "undo");
        }
    }

    /** Writes a script, a role or a rights, effect or profile table; empty text removes any but a script. */
    private JsonObject write(Args a, String path, String text) throws IOException, RpcException,
            ua.zentix.almighty.documents.DocumentStore.Invalid, ua.zentix.almighty.documents.DocumentStore.Conflict {
        var at = known(stored(path));
        boolean table = TABLE.matcher(path).matches(), role = ROLE.matcher(path).matches();
        // A table decides rights, so no row lowers it; a role is who a game master is here, a script runs in the server's JVM.
        if (table ? !owner(a) : !may(a, area(path))) {
            throw new RpcException(403, "policy", path + (table ? " decides rights: written only when the owner asks"
                    : " is written only when the owner asks (or a role holding " + area(path).key() + ")"));
        }
        if (table && !text.isEmpty()) {
            String why = tableError(path, text);
            if (why != null) throw RpcException.badRequest(path + " refused, the current one stays: " + why);
        }
        if (path.startsWith("profiles/")) activeProfile(a, path, text);
        boolean removes = text.isEmpty() && (table || role);
        if (!removes || Files.exists(at.store().file(at.path()))) at.store().write(at.path(), text, madeFrom(a), null);
        return done(path, "write", table ? removes ? "removed; the mod's or datapacks' table applies again" : "written; read again within seconds"
                : role ? removes ? "removed; this game master is the Companion again" : "written; it is that game master's role from its next request"
                : "written; it runs only after the owner approves it (/almighty script approve)");
    }

    /**
     * The world's active profile edited so that it grants: the same owner's click a granting profile choice needs (the
     * owner's words may be misread), with the server's own rendered summary. Another profile grants nothing until chosen,
     * and choosing it is decided then.
     */
    private void activeProfile(Args a, String path, String text) throws RpcException {
        if (profiles == null || a.caller().agent() == null) return;
        String name = path.substring("profiles/".length(), path.length() - ".toml".length());
        // The profile the world names, not the one in force: while its copy is broken that is the locked one, and mending it grants.
        if (!name.equals(profiles.world().profile())) return;
        Profiles.Profile old = profiles.all().getOrDefault(name, Profiles.LOCKED);
        String grants;
        try {
            // Removing the owner's copy brings the template back, which may grant too: asked the same way.
            grants = text.isEmpty() ? "the template's own rows instead of the owner's copy" : Setup.grants(old, Profiles.parse(name, "config", text));
        } catch (Profiles.Invalid e) {
            throw RpcException.badRequest(path + " refused: " + e.getMessage());
        }
        if (grants == null || applied(path)) return;
        JsonObject proposal = a.raw().deepCopy();
        proposal.remove(Summary.PARAM);
        throw asker.propose(new Args(proposal, a.caller()), "Change the " + name + " profile this world uses", grants,
                "the owner (the world's own profile)");
    }

    private JsonObject writePolicy(Args a, String text, String what) throws IOException, RpcException {
        String path = "policy.toml";
        Path p = dir.resolve(path);
        boolean owner = owner(a), approved = approved();
        if (!owner && a.caller().requester() != null && !approved && !may(a, Node.FILE_POLICY)) {
            throw new RpcException(403, "policy", "Players cannot change " + path + " (only the owner, a role holding " + Node.FILE_POLICY.key()
                    + ", or restricting changes by the agent)");
        }
        Policy neu;
        try {
            neu = Policy.parse(text);
        } catch (Policy.Invalid e) {
            throw RpcException.badRequest("policy.toml refused, the current one stays: " + e.getMessage());
        }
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
            if (madeFrom(a) != null && !madeFrom(a).equals(ua.zentix.almighty.documents.DocumentStore.sha(Files.isRegularFile(p) ? Files.readString(p, StandardCharsets.UTF_8) : ""))) {
                throw RpcException.conflict("policy.toml changed after it was read: not written; read it again");
            }
            if (Confirmations.running() != null && a.raw().has(BASE) && !a.raw().get(BASE).getAsString().equals(base)) {
                throw RpcException.conflict("policy.toml changed after this was proposed: not applied; the agent proposes it again against the current file");
            }
            // The owner's request applies a grant at once; what it grants, as the server reads the two files (never
            // the agent's summary), goes to them with [Undo], as grant's receipt.
            String ownerGrants = owner && a.caller().agent() != null && a.caller().requester() != null ? PolicyEdits.grants(old, neu) : null;
            apply(p, text, a.raw().has(UNDO_OF) ? a.raw().get(UNDO_OF).getAsString() : null);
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
            undoPolicy(new Args(p, ua.zentix.almighty.bridge.Caller.INTERNAL));
            return null;
        } catch (IOException | RpcException | ua.zentix.almighty.documents.DocumentStore.Invalid
                 | ua.zentix.almighty.documents.DocumentStore.Conflict e) {
            return e.getMessage();
        }
    }

    /**
     * Write the new text through the document store: the old text kept in history, or, with {@code undoOf} naming the
     * newest entry holding exactly this text, that entry's undo (it leaves the history; refused after a hand
     * edit since).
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
