package ua.zentix.almighty.policy;

import java.util.Locale;

/**
 * Capabilities as permission nodes (plan 4.3): {@code almighty.<id>}, registered with the server's permission API
 * ({@link Nodes}), so a permission plugin (LuckPerms) can grant them; without one each answers from the role ladder
 * at its default role.
 */
public enum Node {
    KNOWLEDGE("knowledge", Role.GUEST, "read notes, the catalog and the event feed"),
    NOTES_WRITE("notes.write", Role.MEMBER, "write world notes"),
    OBSERVE_WORLD("observe.world", Role.GUEST, "look at the world: status, maps, views, blocks, entities, jobs"),
    OBSERVE_PLAYERS("observe.players", Role.ADMIN, "look at other players: where they are and what they see"),
    // F3: the requester's own state is theirs to read; only a ticket's own player maps here (Gate.selfScoped).
    OBSERVE_SELF("observe.self", Role.GUEST, "look at the requester themself: status, position, inventory, view"),
    // F20: the server reads public HTTPS pages for the GM (web.read): friends' members yes, a public server's guests no.
    WEB_READ("web.read", Role.MEMBER, "read public web pages (HTTPS, no private addresses)"),
    SPEAK_REPLY("speak.reply", Role.GUEST, "answer players privately"),
    SPEAK_ALL("speak.all", Role.MEMBER, "speak to everyone, titles"),
    BUILD("build", Role.MEMBER, "build and undo own builds"),
    GIVE_SELF("give.self", Role.MEMBER, "give items to the requester"),
    BOTS("bots", Role.MEMBER, "bots in survival or adventure"),
    BOTS_ADMIN("bots.admin", Role.ADMIN, "creative or spectator bots, client packets, skins"),
    AREA("area", Role.BUILDER, "keep areas loaded"),
    RULES("rules", Role.BUILDER, "rules without scripts (declarative: when/then)"),
    SCRIPTS_RUN("scripts.run", Role.BUILDER, "run scripts the owner approved (script {name})"),
    UNDO_ANY("undo.any", Role.ADMIN, "undo other agents' changes"),
    AUDIT("audit", Role.ADMIN, "read the audit log"),
    APPROVE("approve", Role.ADMIN, "approve players' commands above their rights (ask_admin)"),
    // Commands run as the requester (or at the floor's permission level): vanilla's own checks decide what runs.
    POLICY("policy", Role.GUEST, "read and propose changes to Almighty's own files (friction follows who asked)"),
    COMMAND("command", Role.GUEST, "run commands and functions with the requester's own permission level"),
    ENGINE("engine", Role.OWNER, "scripts and rules with scripts (code in the server JVM)"),
    // A player's own right, not an agent's: the client part's voice to the game master (the owner's speech minutes).
    VOICE("voice", Role.MEMBER, "speak to the game master by voice (the owner's speech-to-text minutes)");

    private final String id;
    private final Role defaultRole;
    private final String description;

    Node(String id, Role defaultRole, String description) {
        this.id = id;
        this.defaultRole = defaultRole;
        this.description = description;
    }

    /** The node's name after {@code almighty.}. */
    public String id() {
        return id;
    }

    /** The node as LuckPerms and the permission API see it. */
    public String key() {
        return "almighty." + id;
    }

    /** NeoForge node names allow lowercase letters, digits, {@code _} and dots. */
    public String nodeName() {
        return id.toLowerCase(Locale.ROOT);
    }

    public Role defaultRole() {
        return defaultRole;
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
