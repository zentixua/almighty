package ua.zentix.almighty.rules;

import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Caller;

import java.util.HashMap;
import java.util.Map;
import java.util.function.BiPredicate;
import java.util.function.Predicate;

/**
 * The open journal change of each declarative rule: it collects the writes of the rule's fires for a while, so an undo takes
 * them back together. Server thread.
 */
public final class RuleChanges {
    private final GmServer gm;

    public RuleChanges(GmServer gm) {
        this.gm = gm;
    }

    /** How long one journal change collects a rule's writes before the next fire opens a new one. */
    private static final long TICKS = 1200;

    /** Open journal changes of declarative rules, by creator and rule; closed after {@link #TICKS}. */
    private final Map<String, Open> open = new HashMap<>();

    private record Open(Journal.Change change, long opened) {}

    /**
     * The open change for this rule's writes (server thread), opening one if none is open. Public for GameTests
     * ({@code GmJournalGameTests.undoSinceRevertsAnOpenMinuteChange}).
     */
    public Journal.Change of(Declarative.Creator c, String rule) {
        return of(c, rule, RULE + rule);
    }

    private static final String RULE = "rule ";
    /** What the journal calls the change that collects the files a program on a client hands up ({@code clients/MediaPuts}). */
    public static final String PUTS = "media.put";

    /** Whether a change the journal calls so is one of these: it stays open a while with nothing running. */
    public static boolean collects(String method) {
        return method.startsWith(RULE) || method.equals(PUTS);
    }

    /** The same for other work that comes in small steps by itself; {@code method}: what the journal calls it. */
    public Journal.Change of(Declarative.Creator c, String rule, String method) {
        String key = (c.agent() == null ? "" : c.agent()) + "/" + (c.player() == null ? "" : c.player()) + "/" + rule
                + "/" + (c.scope() == null ? "" : c.scope());
        Open now = open.get(key);
        if (now != null) return now.change();
        // In the rule's scope: what its fires make (jobs, bots driven, buttons) joins it, and scope undo finds its writes.
        long seq = gm.scopes().seq();
        Journal.Change change = gm.journal().begin(c.agent() == null ? Caller.INTERNAL.name() : c.agent(),
                method, c.player(), c.scope());
        change.scopeSeq = seq;
        gm.journal().bounds(change, gm.gate().dropped(c.mind()), c.via());
        change.fires = true;
        // A rule's commands meet other requests' holds (its creator owns what it writes); the owner's rules pass.
        change.guarded = c.agent() != null && !gm.ruleActions().owner(c);
        open.put(key, new Open(change, gm.server().getTickCount()));
        return change;
    }

    /** Close the open rule changes {@code which} accepts, by key and change. Server thread. */
    private void close(BiPredicate<String, Open> which) {
        open.entrySet().removeIf(e -> {
            if (!which.test(e.getKey(), e.getValue())) return false;
            e.getValue().change().release();
            return true;
        });
    }

    /** Close the open rule changes acting in a scope {@code in} accepts (its stop: scope undo reverts them at once). */
    public void close(Predicate<String> in) {
        close((key, o) -> in.test(o.change().scope));
    }

    /** Close every open rule change now, so it can be reverted at once (GameTest, server stop). */
    public void close() {
        close((key, o) -> true);
    }

    /** Each tick: those open long enough close. */
    public void tick() {
        if (open.isEmpty()) return;
        long now = gm.server().getTickCount();
        close((key, o) -> now - o.opened() >= TICKS);
    }

    /** {@code agent}'s close now (null: every agent's, not the owner's own rules'), so an undo reverts their work at once. */
    public void closeOf(String agent) {
        // A GM datapack's change (the owner's) closes with a stop of every agent, as its functions turn off.
        close((key, o) -> agent != null ? o.change().agent.equals(agent) : key.startsWith("pack/") || !o.change().agent.equals(Caller.INTERNAL.name()));
    }
}
