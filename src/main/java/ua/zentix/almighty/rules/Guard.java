package ua.zentix.almighty.rules;

import ua.zentix.almighty.bridge.RpcException;

/**
 * What a declarative rule's creator may do, asked again at every fire (plan 4.12), so a rule stops working when its
 * creator loses the right. Implemented by {@code GmServer} over the gate, zones and claims; the default (no bridge,
 * scripts and rules of the owner) allows everything.
 */
public interface Guard {
    /**
     * A refusal from {@link #command} whose details carry this key (true) is about the creator's rights (E1.2: a kind or
     * level they no longer hold): the rule turns off at that fire, as when they lose {@code almighty.rules}.
     */
    String TURNS_OFF = "turns_off";

    /** Null if the creator still holds {@code node} (rules, engine for script rules, command); else why the rule turns off. */
    String lacks(Declarative.Creator c, ua.zentix.almighty.policy.Node node);

    /** Null if the creator may cancel this event: where they may build, or anywhere for the owner. */
    String cancel(Declarative.Creator c, Object event);

    /** Say as the rule {@code rule} (text already filled in): to the player {@code to}, or everyone (null). */
    void say(Declarative.Creator c, String rule, String text, String to, String style) throws RpcException;

    /**
     * Run a command as the creator (deny list, zones, the creator's own permission level). {@code rule} names the
     * rule (its name, else {@code #id}): its block writes go to that rule's journal change, so they can be undone.
     */
    void command(Declarative.Creator c, Object event, String command, String rule) throws RpcException;

    /**
     * Runs one fire of rule {@code rule} recording into that rule's journal change (E3.5: a script rule's writes are
     * undoable as a declarative rule's commands are; one change per creator and rule, open up to a minute). The
     * default records nothing (no server: unit tests).
     */
    default <T> T recorded(Declarative.Creator c, String rule, java.util.function.Supplier<T> work) {
        return work.get();
    }

    /**
     * Wake the creator's agent to think (E5.3, ADR-5): a system request keyed by {@code rule} with the creator's rights
     * (a ticket minted for the creator player; none for the agent's own or the owner's rule: the agent acts unasked).
     * {@code note} is filled from the event; {@code key} is who and where ({@link Declarative#key}), kept for every
     * wake that merges into the open request; {@code used} of {@code perHour} wakes this hour (E5.4), told to the harness
     * so it can count them in the owner's budget. The default does nothing (no server).
     */
    default void wake(Declarative.Creator c, String rule, String note, String key, com.google.gson.JsonObject fields, int used, int perHour)
            throws RpcException {}

    /**
     * A rule canceled an event (G22, principle 7): the player it stopped is told, saying which rule and whose. The
     * default tells nobody (no server: unit tests).
     */
    default void canceled(Declarative.Creator c, Object event, String rule) {}

    /** Whether the creator is the owner (no TTL, no re-checks). */
    boolean owner(Declarative.Creator c);

    Guard OPEN = new Guard() {
        public String lacks(Declarative.Creator c, ua.zentix.almighty.policy.Node node) {
            return null;
        }

        public String cancel(Declarative.Creator c, Object event) {
            return null;
        }

        public void say(Declarative.Creator c, String rule, String text, String to, String style) {}

        public void command(Declarative.Creator c, Object event, String command, String rule) {}

        public boolean owner(Declarative.Creator c) {
            return true;
        }
    };
}
