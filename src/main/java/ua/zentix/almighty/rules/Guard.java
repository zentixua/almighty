package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.RpcException;

/**
 * What a declarative rule's creator may do, asked again at every fire, so a rule stops working when its
 * creator loses the right; and what its actions do in the world. Implemented by {@code RuleActions} over the gate,
 * zones, claims, the streams, the minds and the file tree; the default (no server: unit tests) allows everything and
 * does nothing.
 */
public interface Guard {
    /**
     * A refusal from {@link #command} whose details carry this key (true) is about the creator's rights (a kind or
     * level they no longer hold): the rule turns off at that fire, as when they lose {@code almighty.rules}.
     */
    String TURNS_OFF = "turns_off";

    /**
     * Why a claimed line, or a note to a companion, found nobody (a detail of a {@link #deliver} refusal): {@code host} (no host agent connected),
     * {@code mind} (no mind may be opened for the person: a limit) or absent (another error).
     */
    String NOBODY = "nobody";

    /** Null if the creator still holds {@code node} (rules, engine for script rules, command); else why the rule turns off. */
    String lacks(Declarative.Creator c, ua.zentix.almighty.policy.Node node);

    /** Why a rule that gives events values stops: the mind that made it is kept from a kind of effect; null: it is not. */
    default String kept(Declarative.Creator c) {
        return null;
    }

    /** Null if the creator may cancel this event: where they may build, or anywhere for the owner. */
    String cancel(Declarative.Creator c, Object event);

    /** Whose authority what a rule of {@code c} says carries: its creator's, with what bounds the mind or agent that made it; none for the server's own. */
    default java.util.List<ua.zentix.almighty.policy.Gate.Actor> authors(Declarative.Creator c) {
        return java.util.List.of();
    }

    /** Counts the changes to a file {@link #read} gives (its path as {@code FileTree#clean} writes it): while it stands, the file reads as it did. */
    default long fileVersion(String path) {
        return 0;
    }

    /** Say as rule {@code rule}: {@code deliveries} as in {@code say}, already filled in. */
    void say(Declarative.Creator c, String rule, JsonArray deliveries, JsonObject fields) throws RpcException;

    /**
     * Run a command as the creator (deny list, zones, the creator's own permission level): a person's from where they stand
     * or left, nobody's at the event's place ({@code event} a loader event, or null: the place in {@code fields}, else
     * the world's spawn). {@code rule} names
     * the rule: its block writes go to that rule's journal change, so they can be undone. Whether it ran.
     */
    boolean command(Declarative.Creator c, Object event, JsonObject fields, String command, String rule) throws RpcException;

    /** Whether what an {@code if} asks of the world ({@link Asks}) is so as {@code event} happens, for the creator; thrown when that cannot be known. */
    default boolean ask(Declarative.Creator c, Object event, String question) throws RpcException {
        throw RpcException.unavailable("no world here");
    }

    /** A question read and allowed, to be asked of many. */
    interface Asker {
        /** Whether it says {@code @s}: it is asked of each player. */
        boolean ofEach();

        /** Whether it is so of {@code who} where they stand, or, null, of nobody at the world's spawn; refused (403) where the creator may not ask. */
        boolean is(net.minecraft.server.level.ServerPlayer who) throws RpcException;
    }

    /** {@code question} for the creator, this tick; refused when they may not ask it. */
    default Asker asker(Declarative.Creator c, String question) throws RpcException {
        throw RpcException.unavailable("no world here");
    }

    /**
     * What a fire has to know before its {@code commands} are decided (the players they name, {@code act/ProfileNames}): done
     * once it does, failed when it cannot be known or the creator's scope was stopped meanwhile; null: nothing. The default: nothing.
     */
    default java.util.concurrent.CompletableFuture<?> waits(Declarative.Creator c, java.util.List<String> commands) {
        return null;
    }

    /** Calls a tool as the creator ({@code RuleCalls}); it ends once the answer is there. */
    default ua.zentix.almighty.flow.Run.Doing call(Declarative.Creator c, String rule, String tool, JsonObject args) throws RpcException {
        throw RpcException.unavailable("no tools here");
    }

    /** The mind a line of {@code person}, now called {@code name}, goes to when its rule delivers to {@code mind}. */
    default String taker(String mind, java.util.UUID person, String name) {
        return mind;
    }

    /** The same for a note about an event: the player it is about, when it names one. */
    default String taker(String mind, JsonObject fields) {
        String id = ua.zentix.almighty.platform.JsonFields.string(fields, "uuid"), name = ua.zentix.almighty.platform.JsonFields.string(fields, "player");
        if (id == null || name == null) return mind;
        try {
            return taker(mind, java.util.UUID.fromString(id), name);
        } catch (IllegalArgumentException notAPlayer) {
            return mind;
        }
    }

    /**
     * Hand the event to mind {@code mind}: a person's own line when {@code line} is the line this rule claimed
     * (origin human, with the person's ticket), else a note (origin note) carrying {@code note} and the event's fields.
     * Returns the delivery id. A refusal names, in {@link #NOBODY}, why nobody took it.
     */
    default String deliver(Declarative.Creator c, String rule, String mind, String note, JsonObject fields, LineClaims.Line line) throws RpcException {
        return null;
    }

    /** The text of a file of the game masters' tree, read as the creator; null when there is none, or it is not theirs to read. */
    default String read(Declarative.Creator c, String path) throws RpcException {
        return null;
    }

    /** Write a file of the game masters' tree as the creator ({@code mode} text or append; edit: {@code text} is the JSON object of fields), in the rule's change. */
    default void file(Declarative.Creator c, String rule, String path, String mode, String text) throws RpcException {}

    /** A stream event the creator may read, without what in it is not theirs (the result of somebody else's work); the default shows all of it. */
    default JsonObject shown(Declarative.Creator c, JsonObject event) {
        return event;
    }

    /**
     * Whether the creator may read this stream event (as {@code events} shows it): a person's line or what
     * they were shown only their own or with {@code observe.lines}, a mind's inbox only that mind's, a file's change only
     * a reader's; {@code claim}: the rule claims it, which a person's lines grant also covers. The default reads
     * everything (no server).
     */
    default boolean reads(Declarative.Creator c, JsonObject event, boolean claim) {
        return true;
    }

    /**
     * Runs one fire of rule {@code rule} recording into that rule's journal change (a script rule's writes are
     * undoable as a declarative rule's commands are; one change per creator and rule, open up to a minute). The
     * default records nothing (no server: unit tests).
     */
    default <T> T recorded(Declarative.Creator c, String rule, java.util.function.Supplier<T> work) {
        return work.get();
    }

    /**
     * A rule canceled an event: the player it stopped is told, saying which rule and whose.
     * {@code instead}: the rule then ran a command or script of its own in its place, so what happened is its doing (#774:
     * an item's rule), not a refusal. The default tells nobody (no server: unit tests).
     */
    default void canceled(Declarative.Creator c, Object event, String rule, boolean instead) {}

    /**
     * Whether {@code person} (a player's name) lets the creator take their lines now: a live {@code lines} grant of theirs
     * ({@code policy/Grants#LINES}, their join) reaches the creator's scope, its mind's tree or the scope that mind was
     * opened in. The default: nobody has (no server).
     */
    default boolean linesGranted(Declarative.Creator c, String person) {
        return false;
    }

    /** Whether the creator is the owner (no TTL, no re-checks). */
    boolean owner(Declarative.Creator c);

    Guard OPEN = new Guard() {
        public String lacks(Declarative.Creator c, ua.zentix.almighty.policy.Node node) {
            return null;
        }

        public String cancel(Declarative.Creator c, Object event) {
            return null;
        }

        public void say(Declarative.Creator c, String rule, JsonArray deliveries, JsonObject fields) {}

        public boolean command(Declarative.Creator c, Object event, JsonObject fields, String command, String rule) {
            return true;
        }

        public boolean owner(Declarative.Creator c) {
            return true;
        }
    };
}
