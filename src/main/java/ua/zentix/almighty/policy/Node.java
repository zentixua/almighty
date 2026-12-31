package ua.zentix.almighty.policy;

import java.util.Arrays;
import java.util.Locale;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Capabilities as permission nodes: {@code almighty.<id>}, registered with the server's permission API
 * ({@link Nodes}), so a permission plugin (LuckPerms) can grant them; without one each answers from the role ladder
 * at its default role, which is data ({@link #defaultRole}).
 */
public enum Node {
    KNOWLEDGE("knowledge", "read files (the manual, the catalog, the game masters' files) and the event feed"),
    // The game masters' file tree (memory, games, skills, notes, world facts); who reads and writes one file is its own list.
    FILES_WRITE("files.write", "write, undo and purge the game masters' files (memory, games, skills, notes)"),
    OBSERVE_WORLD("observe.world", "look at the world: status, maps, views, blocks, entities, jobs"),
    OBSERVE_PLAYERS("observe.players", "look at other players: where they are and what they see"),
    // People's lines, what they were shown and how their game ran, beyond those delivered to the reader (events, player/<p>, to/<p> and seen/<p>).
    OBSERVE_LINES("observe.lines", "read people's lines to the game master, what they were shown and how their game ran, beyond the lines delivered to you"),
    // The requester's own state is theirs to read; only a ticket's own player maps here (MethodNodes.selfScoped).
    OBSERVE_SELF("observe.self", "look at the requester themself: status, position, inventory, view"),
    // #618: powers the GM host enforces, not bridge methods (Gate.powers: computed per mind like every right, sent to
    // the host as the mind's powers). A mind lends them to everyone it serves; drop takes them away.
    WORKSPACE("workspace", "run the full Claude Code toolset (shell, files, subagents) inside a box holding only the mind's own workspace"),
    WEB("web", "reach the web from the harness (WebSearch, WebFetch, curl) or have the server read a web address, from the server owner's IP: outside actions are audited, not undone"),
    SPEAK_REPLY("speak.reply", "answer players privately"),
    SPEAK_ALL("speak.all", "speak to everyone, titles"),
    BUILD("build", "build and undo own builds"),
    BOTS("bots", "bots in survival or adventure"),
    BOTS_ADMIN("bots.admin", "creative or spectator bots, mods' client packets, skins"),
    // Principle 7: bots are labelled. A bot that looks like a player (no marker, or the name or skin of a
    // player this server knows) is a row the owner lifts; players see it lifted when they join.
    BOTS_DISGUISE("bots.disguise", "bots that look like players: without the marker, or with the name or skin of a player this server knows"),
    AREA("area", "keep areas loaded"),
    RULES("rules", "rules without scripts (declarative: when/then)"),
    RULES_TIMER("rules.timer", "timers: a mind's note to itself at one moment"),
    // #590: an event with no place in the world (chat, a command) canceled by a rule is canceled server-wide.
    RULES_EVERYWHERE("rules.everywhere", "rules that cancel an event with no place in the world (chat, commands) for everyone"),
    // #851: what is kept for the server outlives the world its asker knows, as the norms do.
    RULES_SERVER("rules.server", "keep rules for the server, on every map (persist: \"server\")"),
    SCRIPTS_RUN("scripts.run", "run scripts the owner approved (script {name})"),
    // A mind acts with its opener's rights minus what the opener drops; how many each may have open is
    // the minds.open row (RightsCompiler).
    MINDS("minds", "open, change and close minds: separate game master sessions with the opener's rights minus what it drops"),
    UNDO_ANY("undo.any", "undo changes, cancel jobs, stop or pause scopes, close minds and remove bots and rules made for others"),
    AUDIT("audit", "read the audit log"),
    // Every player's words and address and every mod's own messages: more than the audit tells.
    LOGS("logs", "read the server's log files"),
    APPROVE("approve", "approve players' commands above their rights (ask_admin)"),
    // Commands run as the requester (or at the floor's permission level): vanilla's own checks decide what runs.
    POLICY("policy", "read and propose changes to Almighty's own files (friction follows who asked)"),
    COMMAND("command", "run commands and functions with the requester's own permission level"),
    ENGINE("engine", "scripts and rules with scripts (code in the server JVM)"),
    // Allowing the agent's own policy and role changes is its own right, apart from writing code.
    POLICY_APPROVE("policy.approve", "allow the game master's own changes to Almighty's policy and roles"),
    // Resource packs on players (what everyone sees and hears); a required one disconnects a player who declines.
    PACKS("packs", "put resource packs on players (optional ones: a player may decline)"),
    PACKS_REQUIRED("packs.required", "put required resource packs on players (declining one disconnects them)"),
    // The client part's programs: what they may do there is the client's own guard; whose client is the row.
    CLIENT("client", "run programs on other players' clients (those with the client part): their screens, settings and view"),
    CLIENT_SELF("client.self", "run programs on the asking player's own client"),
    // A datapack's functions run on the server every tick at level 2, so writing one is code-equivalent.
    PACKS_WRITE("packs.write", "write the game master's datapacks (their functions run on the server at level 2)"),
    // Who may change which of Almighty's files is a row of the same table; all owner by default.
    // A request holding one writes that area through file; the agent unasked keeps its friction (ConfigFiles).
    FILE_POLICY("file.policy", "ask for policy.toml changes (one that grants still waits for the owner's approval)"),
    FILE_WORLD("file.world", "choose the profile, world.toml (one that grants still waits for the owner's click)"),
    FILE_NORMS("file.norms", "write the house norms, norms.md"),
    FILE_ROLES("file.roles", "write a game master's role, roles/<agent>.md"),
    FILE_SETTINGS("file.settings", "change the mod's settings file, settings.toml (the owner's defaults)"),
    FILE_SCRIPTS("file.scripts", "read and write scripts (they run only after the owner approves them)"),
    // A player's own right, not an agent's: the client part's voice to the game master (the owner's speech minutes).
    VOICE("voice", "speak to the game master by voice (the owner's speech-to-text minutes)");

    /** What the rights table's kinds of nodes start with, beside the effect kinds. */
    public static final String KIND = "node:";
    private static final Map<String, Node> BY_KIND = Arrays.stream(values()).collect(Collectors.toUnmodifiableMap(Node::kind, n -> n));

    private final String id;
    private final String kind;
    private final String description;

    Node(String id, String description) {
        this.id = id;
        this.kind = KIND + id;
        this.description = description;
    }

    /** The node of this {@link #id}, or null. */
    public static Node byId(String id) {
        return BY_KIND.get(KIND + id);
    }

    /** The node of this {@link #kind}, or null (an effect kind, no such node). */
    public static Node byKind(String kind) {
        return BY_KIND.get(kind);
    }

    /** The node's name after {@code almighty.}. */
    public String id() {
        return id;
    }

    /** Its key in the rights table: {@code node:<id>}. */
    public String kind() {
        return kind;
    }

    /** The node as LuckPerms and the permission API see it. */
    public String key() {
        return "almighty." + id;
    }

    /** NeoForge node names allow lowercase letters, digits, {@code _} and dots. */
    public String nodeName() {
        return id.toLowerCase(Locale.ROOT);
    }

    /**
     * The lowest role that holds this node by default: a rights-table row from data
     * ({@code data/almighty/almighty/rights/methods.json}, changed by datapacks and the owner's
     * {@code config/almighty/rights/}; {@link ua.zentix.almighty.policy.rights.MethodDefaults}).
     */
    public Role defaultRole() {
        return ua.zentix.almighty.policy.rights.MethodDefaults.role(this);
    }

    public String description() {
        return description;
    }

    /**
     * A right only players use for themselves ({@link #VOICE}): never part of an agent's rights, so it neither decides
     * who an agent hears ({@link Nodes#covers}) nor shows in an agent's {@code status} rights.
     */
    public boolean playerOnly() {
        return this == VOICE;
    }
}
