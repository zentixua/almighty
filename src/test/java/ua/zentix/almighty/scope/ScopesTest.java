package ua.zentix.almighty.scope;

import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Predicate;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * The ownership tree (the scope tool's description): roots per principal, children by path, the current
 * scope, what a stop removes (and only there), the fence on new and in-flight calls, pause, persistence and select.
 */
class ScopesTest {
    private static final Agents AGENTS = Agents.of(Map.of("gm", "g".repeat(32), "other", "o".repeat(32)));
    private static final Caller GM = new Caller(AGENTS.get("gm"), "test");
    private static final Caller MIND = GM.withMind("companion-Alex");
    private static final Caller OTHER = new Caller(AGENTS.get("other"), "test");

    /** A holder of one kind, by the scope each artifact carries, as the server's holders are. */
    private static final class Fake implements Scopes.Holder {
        final Map<String, String> live = new LinkedHashMap<>();

        @Override
        public Map<String, String> live() {
            return live;
        }

        @Override
        public List<String> stop(Predicate<String> in, String why) {
            List<String> gone = new ArrayList<>();
            live.entrySet().removeIf(e -> {
                if (!in.test(e.getValue())) return false;
                gone.add(e.getKey());
                return true;
            });
            return gone;
        }
    }

    private static Scopes scopes() {
        return new Scopes(null, () -> 1000L);
    }

    /** The first scope of {@code path} that is not {@code c}'s, by the rule every method shares ({@code Gate.own}). */
    private static String others(Scopes s, Caller c, String path) throws RpcException {
        Scopes.Served o = s.others(path, c.requester() == null ? c.name() : null, (person, at) -> ua.zentix.almighty.policy.Gate.own(c, c.name(), person, at));
        return o == null ? null : o.path();
    }

    /**
     * #755: a scope is whose it serves, with all that was opened below it; an agent's root passes nothing on, so nobody
     * ends the work of everyone at once; an adopter's work is theirs too; a mind's tree is its own.
     */
    @Test
    void whoseAScopeIs() throws RpcException {
        Scopes s = scopes();
        s.names(u -> null);
        UUID ann = UUID.randomUUID(), bob = UUID.randomUUID();
        Caller forAnn = GM.withRequester(ann), forBob = GM.withRequester(bob);
        s.open(GM, "agent:gm/omen", null, null);
        assertNull(others(s, GM, "agent:gm"), "its root, with nobody's work in it");
        assertEquals("agent:gm/omen", others(s, forAnn, "agent:gm/omen"), "what nobody asked for is not Ann's, as with cancel");
        s.open(GM, "agent:gm/war", ann, "Ann");
        String his = s.acting(forBob);
        assertEquals("agent:gm/war", ScopePaths.parent(his), "Bob's part of Ann's war");
        assertNull(others(s, forAnn, "agent:gm/war"), "she ends her game, Bob's part included");
        assertNull(others(s, forAnn, his), "and his part alone");
        assertNull(others(s, forBob, his), "which is his too");
        assertEquals("agent:gm/war", others(s, forBob, "agent:gm/war"));
        assertNull(others(s, GM, "agent:gm/war"), "the agent that opened it ends it when no ticket is left");
        s.open(GM, "agent:gm/raid/wave", ann, "Ann");
        assertNull(others(s, forAnn, "agent:gm/raid"), "what her open made on the way is hers");
        String sub = s.callScope(GM, "task", true);
        String part = s.acting(forAnn.withScope(sub));
        assertEquals(part, others(s, GM, "agent:gm"), "nobody ends them all through the root");
        assertEquals(part, others(s, GM, sub), "nor through a scope a call made");
        assertEquals(part, others(s, forBob, sub));
        assertNull(others(s, forAnn, sub), "all in it is hers");
        s.open(GM, part, null, null);
        assertEquals(part, others(s, GM, part), "opening her part does not take it over");
        s.stop(sub, ann, "Ann", false);
        s.stop("agent:gm/war", ann, "Ann", false);
        assertNull(others(s, GM, "agent:gm"), "stopped work is nobody's concern");
        s.open(GM, "agent:gm/duel", ann, "Ann");
        s.adopt("agent:gm/duel", bob);
        assertNull(others(s, forBob, "agent:gm/duel"), "adopted work is the adopter's too");
        assertNull(others(s, forAnn, "agent:gm/duel"));
        s.open(MIND, "mind:companion-Alex/war", ann, "Ann");
        assertNull(others(s, MIND.withRequester(bob), "mind:companion-Alex"), "a mind's own tree, whoever it works for");
        assertEquals(404, assertThrows(RpcException.class, () -> others(s, forBob, "agent:gm/typo")).status());
        Fake rules = new Fake();
        s.hold(Scopes.Kind.RULE, rules);
        rules.live.put("late", "agent:gm/duel/pruned");
        assertNull(others(s, forAnn, "agent:gm/duel/pruned"), "a pruned scope is whose the one above it is");
        assertEquals("agent:gm/omen/pruned", others(s, forAnn, rules.live.compute("late", (k, v) -> "agent:gm/omen/pruned")));
    }

    /** "Your root scope is mind:<you>; open makes a child and makes it your current scope; use switches it." */
    @Test
    void rootsChildrenAndTheCurrentScope() throws RpcException {
        Scopes s = scopes();
        assertEquals("mind:companion-Alex", s.current(MIND), "a mind's root is its principal");
        assertEquals("agent:gm", s.current(GM), "an agent's own token has its own root");
        s.open(MIND, ScopePaths.resolve("mind:companion-Alex", "war/battle"), null, null);
        assertEquals("mind:companion-Alex/war/battle", s.current(MIND), "open makes it current");
        assertTrue(s.exists("mind:companion-Alex/war"), "missing parents are made");
        assertEquals("agent:gm", s.current(GM), "another principal's current scope is its own");
        s.use(MIND, "mind:companion-Alex/war");
        assertEquals("mind:companion-Alex/war", s.current(MIND));
        s.use(MIND, "mind:companion-Alex");
        assertEquals("mind:companion-Alex", s.current(MIND), "use names the root by its full name");
        assertThrows(RpcException.class, () -> s.use(MIND, "agent:gm"), "the current scope is in one's own tree");
        assertThrows(RpcException.class, () -> s.use(MIND, "mind:companion-Alex/nothing"), "use needs an existing scope");
    }

    /**
     * "/gm stop stops the work done for that player": a call made for a person in a scope that does not serve them acts
     * in its child for-<name>, so the person's stop takes exactly that work and nobody else's.
     */
    @Test
    void workForAPersonGoesToTheirChildAndTheirStopTakesOnlyThat() throws RpcException {
        Scopes s = scopes();
        UUID alex = UUID.randomUUID(), bob = UUID.randomUUID();
        s.names(id -> id.equals(alex) ? "Alex" : null);
        Fake jobs = new Fake();
        s.hold(Scopes.Kind.JOB, jobs);
        String forAlex = s.acting(GM.withRequester(alex)), forBob = s.acting(GM.withRequester(bob));
        assertEquals("agent:gm/for-Alex", forAlex, "a call for Alex at the root acts in agent:gm/for-Alex");
        assertTrue(forBob.startsWith("agent:gm/for-") && !forBob.equals(forAlex), "a person without a known name gets their own child");
        assertEquals("agent:gm", s.acting(GM), "the agent's own calls stay at its root");
        jobs.live.put("a", forAlex);
        jobs.live.put("b", forBob);
        jobs.live.put("own", "agent:gm");
        assertEquals(List.of(forAlex), s.serving(alex), "Alex's /gm stop finds the scope serving them");
        s.stop(forAlex, alex, "Alex", true);
        assertEquals(Map.of("b", forBob, "own", "agent:gm"), jobs.live, "Bob's and the agent's own work go on");
        assertTrue(s.fenced(GM.withRequester(alex)), "more work for Alex is refused until they speak");
        assertFalse(s.fenced(GM.withRequester(bob)), "work for Bob goes on");
        s.heard(alex);
        assertFalse(s.fenced(GM.withRequester(alex)), "Alex spoke: work for them goes on");
        assertEquals(forAlex, s.acting(GM.withRequester(alex)), "in their child, live again");
        assertFalse(s.isStopped(forAlex));
        // A scope opened for Alex serves them: a call for Alex acts in it, one for Bob in its child.
        s.open(GM, ScopePaths.resolve("agent:gm", "game"), alex, "Alex");
        assertEquals("agent:gm/game", s.acting(GM.withRequester(alex)));
        assertTrue(s.acting(GM.withRequester(bob)).startsWith("agent:gm/game/for-"));
    }

    /** "/almighty stop <agent>" finds the agent's roots, also a root made by serve() before the agent's first call. */
    @Test
    void aRootMadeBeforeItsAgentGetsItsAgent() {
        Scopes s = scopes();
        s.serve("mind:companion-Alex", UUID.randomUUID(), "Alex");
        assertTrue(s.roots("gm").isEmpty());
        s.current(MIND);
        assertEquals(List.of("mind:companion-Alex"), s.roots("gm"));
    }

    @Test
    void pathsAreNamesBelowARoot() throws RpcException {
        assertEquals("agent:gm/war", ScopePaths.resolve("agent:gm", "war"));
        assertEquals("mind:x/war", ScopePaths.resolve("agent:gm", "mind:x/war"), "absolute");
        // Mind names are lowercase (the scope tool's examples name Pete's companion so): a capital reaches the same tree;
        // an agent's root and the names below a root keep their case.
        assertEquals("mind:companion-pete/War", ScopePaths.resolve("agent:gm", "mind:Companion-Pete/War"));
        assertEquals("agent:GM/war", ScopePaths.resolve("agent:gm", "agent:GM/war"));
        for (String bad : new String[] {"", "war//b", "../x", "war/b c", "evil:x/war", "a/b/c/d/e/f/g"}) {
            assertThrows(RpcException.class, () -> ScopePaths.resolve("agent:gm", bad), bad);
        }
        assertTrue(ScopePaths.within("a:x/war/b", "a:x/war"));
        assertFalse(ScopePaths.within("a:x/war-2", "a:x/war"), "a sibling with a longer name is not below");
        assertFalse(ScopePaths.within(null, "a:x"), "no stamp is in no scope");
    }

    /** The person a scope serves: the for person at open, inherited by its children; a root's is set by {@code serve}. */
    @Test
    void servesIsTheForPersonAtOpenAndInherited() throws RpcException {
        Scopes s = scopes();
        UUID alex = UUID.randomUUID();
        s.open(GM, "agent:gm/alex", alex, "Alex");
        s.open(GM, "agent:gm/alex/house", null, null);
        s.open(GM, "agent:gm/other", null, null);
        assertEquals(List.of("agent:gm/alex"), s.serving(alex), "the top scope serving Alex, not each below it");
        s.serve("mind:companion-Alex", alex, "Alex");
        assertEquals(List.of("agent:gm/alex", "mind:companion-Alex"), s.serving(alex));
    }

    /**
     * "stop is the hard off: a fence refuses new effects in that scope at once, then its rules, jobs, bots ... are
     * removed; what it already changed stays." Only the subtree: a sibling and the parent keep theirs.
     */
    @Test
    void stopRemovesOnlyTheSubtreesArtifactsAndFences() throws RpcException {
        Scopes s = scopes();
        Fake rules = new Fake(), jobs = new Fake();
        s.hold(Scopes.Kind.RULE, rules);
        s.hold(Scopes.Kind.JOB, jobs);
        s.open(GM, "agent:gm/war/battle", null, null);
        s.open(GM, "agent:gm/war-2", null, null);
        s.open(GM, "agent:gm/war", null, null);
        rules.live.put("in-battle", "agent:gm/war/battle");
        rules.live.put("in-war", "agent:gm/war");
        rules.live.put("sibling", "agent:gm/war-2");
        rules.live.put("root", "agent:gm");
        jobs.live.put("7", "agent:gm/war/battle");
        long before = s.seq();
        JsonObject r = s.stop("agent:gm/war", UUID.randomUUID(), "Alex", true);
        assertEquals(List.of("sibling", "root"), List.copyOf(rules.live.keySet()), "the sibling's and the parent's stay");
        assertTrue(jobs.live.isEmpty());
        assertEquals("[\"in-battle\",\"in-war\"]", r.getAsJsonObject("removed").get("rule").toString());
        assertTrue(s.fenced(GM), "the caller acting in the stopped scope meets the fence");
        assertFalse(s.fenced(OTHER), "another principal does not");
        assertTrue(s.stoppedSince("agent:gm/war/battle", before), "a call in flight since before the stop is refused");
        assertFalse(s.stoppedSince("agent:gm/war-2", before), "a sibling's is not");
        assertFalse(s.stoppedSince("agent:gm/war", s.seq()), "a call begun after the stop is not");
        assertThrows(RpcException.class, () -> s.use(GM, "agent:gm/war"), "a stopped scope is not used, it is opened again");
    }

    /** The fence lifts (the host read the stop, or the person spoke again): the caller moves to the live scope above. */
    @Test
    void liftMovesTheCallerToTheLiveScopeAbove() throws RpcException {
        Scopes s = scopes();
        UUID alex = UUID.randomUUID();
        s.open(GM, "agent:gm/war/battle", null, null);
        s.stop("agent:gm/war", alex, "Alex", true);
        s.heard(UUID.randomUUID());
        assertTrue(s.fenced(GM), "someone else's line lifts nothing");
        s.heard(alex);
        assertFalse(s.fenced(GM), "the stopper's next line lifts it");
        assertEquals("agent:gm", s.current(GM));
        assertTrue(s.stoppedSince("agent:gm/war/battle", 0), "calls in flight from before stay refused after the lift");
        s.open(GM, "agent:gm/war", null, null);
        assertEquals("agent:gm/war", s.current(GM), "open starts a stopped scope anew");
        assertFalse(s.isStopped("agent:gm/war"));
    }

    /** A stop without a held fence (the stopper knows): new calls go on in the scope above at once. */
    @Test
    void ownStopLiftsAtOnceAndARootLivesOn() throws RpcException {
        Scopes s = scopes();
        s.open(GM, "agent:gm/task", null, null);
        s.stop("agent:gm/task", null, "agent:gm", false);
        assertFalse(s.fenced(GM));
        assertEquals("agent:gm", s.current(GM));
        s.stop("agent:gm", null, "the owner", false);
        assertFalse(s.isStopped("agent:gm"), "a principal always has its root: live again, empty");
    }

    /** A mind opened in a stopped scope closes with it, and its own tree stops too. */
    @Test
    void aStoppedMindsTreeStopsToo() throws RpcException {
        Scopes s = scopes();
        Fake rules = new Fake();
        s.hold(Scopes.Kind.RULE, rules);
        s.open(GM, "agent:gm/bb", null, null);
        Fake minds = new Fake();
        s.hold(Scopes.Kind.MIND, minds);
        minds.live.put("judge", "agent:gm/bb");
        Caller judge = GM.withMind("judge");
        s.open(judge, "mind:judge/round", null, null);
        rules.live.put("judge-rule", "mind:judge/round");
        JsonObject r = s.stop("agent:gm/bb", null, "agent:gm", false);
        assertEquals("[\"judge\"]", r.getAsJsonObject("removed").get("mind").toString());
        assertTrue(rules.live.isEmpty(), "the judge's own rule went with it");
        assertTrue(s.isStopped("mind:judge/round"));
    }

    /** "pause freezes ... (resume continues)": below a paused scope everything is paused; a stopped one cannot be. */
    @Test
    void pauseCoversTheSubtree() throws RpcException {
        Scopes s = scopes();
        s.open(GM, "agent:gm/game/round", null, null);
        assertFalse(s.paused("agent:gm/game/round"));
        s.pause("agent:gm/game");
        assertTrue(s.paused("agent:gm/game/round"));
        assertFalse(s.paused("agent:gm"), "not above");
        s.resume("agent:gm/game");
        assertFalse(s.paused("agent:gm/game/round"));
        s.stop("agent:gm/game", null, null, false);
        assertThrows(RpcException.class, () -> s.pause("agent:gm/game"));
    }

    /** "list shows the tree with what each scope holds, what is running, its spend": spend and ticks roll up. */
    @Test
    void listShowsItemsAndRollsUpSpend() throws RpcException {
        Scopes s = scopes();
        Fake jobs = new Fake();
        s.hold(Scopes.Kind.JOB, jobs);
        s.open(MIND, "mind:companion-Alex/war/battle", null, null);
        jobs.live.put("12", "mind:companion-Alex/war/battle");
        s.spend("mind:companion-Alex/war", 0.25);
        s.spend("mind:companion-Alex/war/battle", 0.5);
        s.ticks("mind:companion-Alex/war/battle", 3_000_000);
        Map<String, JsonObject> byPath = new HashMap<>();
        for (var e : s.list(p -> true, p -> null)) byPath.put(e.getAsJsonObject().get("path").getAsString(), e.getAsJsonObject());
        JsonObject war = byPath.get("mind:companion-Alex/war"), battle = byPath.get("mind:companion-Alex/war/battle");
        assertEquals(0.75, war.get("usd_total").getAsDouble(), 1e-9);
        assertEquals(3.0, war.get("tick_ms_total").getAsDouble(), 1e-9);
        assertEquals("[\"12\"]", battle.getAsJsonObject("items").get("job").toString());
        assertEquals(1, battle.get("running").getAsInt());
        assertEquals(0, war.get("running").getAsInt(), "items are listed where they joined");
        assertTrue(battle.has("current_of"), "who acts there now");
    }

    /** scopes.json keeps the tree, states, totals and current scopes. */
    @Test
    void theTreeSurvivesARestart(@TempDir Path dir) throws RpcException {
        Path file = dir.resolve("almighty").resolve("scopes.json");
        Scopes s = new Scopes(file, () -> 1000L);
        UUID alex = UUID.randomUUID();
        s.open(MIND, "mind:companion-Alex/war", alex, "Alex");
        s.open(MIND, "mind:companion-Alex/build", null, null);
        s.pause("mind:companion-Alex/war");
        s.spend("mind:companion-Alex/war", 1.5);
        s.close();
        Scopes again = new Scopes(file, () -> 2000L);
        assertEquals("mind:companion-Alex/build", again.current(MIND));
        assertTrue(again.paused("mind:companion-Alex/war"));
        assertEquals(List.of("mind:companion-Alex/war"), again.serving(alex));
        JsonObject war = null;
        for (var e : again.list(p -> true, p -> null)) if (e.getAsJsonObject().get("path").getAsString().endsWith("/war")) war = e.getAsJsonObject();
        assertEquals(1.5, war.get("usd").getAsDouble(), 1e-9);
    }

    /**
     * {@code /gm adopt}: the adopted piece's own scope serves the adopter too; the person it served keeps
     * their stop, and the rest of their tree stays theirs alone. It survives a restart.
     */
    @Test
    void anAdopterGetsTheAdoptedScopeOnly(@TempDir Path dir) throws RpcException {
        Path file = dir.resolve("almighty").resolve("scopes.json");
        Scopes s = new Scopes(file, () -> 1000L);
        UUID alex = UUID.randomUUID(), bob = UUID.randomUUID();
        s.open(MIND, "mind:companion-Alex/war", alex, "Alex");
        s.open(MIND, "mind:companion-Alex/build", alex, "Alex");
        s.adopt("mind:companion-Alex/build", bob);
        assertEquals(List.of("mind:companion-Alex/build"), s.serving(bob), "Bob's /gm stop reaches what he adopted, nothing else");
        assertTrue(s.serving(alex).contains("mind:companion-Alex/war") && s.serving(alex).contains("mind:companion-Alex/build")
                || s.serving(alex).contains("mind:companion-Alex"), "Alex keeps the hard off for all of it: " + s.serving(alex));
        s.close();
        assertEquals(List.of("mind:companion-Alex/build"), new Scopes(file, () -> 2000L).serving(bob), "kept across a restart");
    }

    /** scope undo's select: kind is the change's method (any rule's fires are rule), since is epoch ms. */
    @Test
    void selectNarrowsUndoByKindAndTime() throws RpcException {
        Predicate<JsonObject> p = ScopeMethods.select(new Args(com.google.gson.JsonParser.parseString(
                "{\"select\":{\"kind\":\"rule\",\"since\":500}}").getAsJsonObject()));
        assertTrue(p.test(change("rule guard", 600)));
        assertFalse(p.test(change("rule guard", 400)), "older");
        assertFalse(p.test(change("build", 600)), "another kind");
        assertTrue(ScopeMethods.select(new Args(new JsonObject())).test(change("build", 1)), "no select: all");
        assertThrows(RpcException.class, () -> ScopeMethods.select(new Args(com.google.gson.JsonParser.parseString(
                "{\"select\":{\"agent\":\"x\"}}").getAsJsonObject())));
    }

    private static JsonObject change(String method, long time) {
        JsonObject o = new JsonObject();
        o.addProperty("method", method);
        o.addProperty("time", time);
        return o;
    }

    /**
     * A call carrying its own scope (a mind's subagent, set by its host) acts there, made on first use as an
     * implicit child that is nobody's current scope; two workers of one mind act in two scopes, and neither moves the
     * mind's current scope, not even by opening one. A stopped one refuses calls with effects; another principal's tree is
     * 400; a call for a person still lands in their for- child.
     */
    @Test
    void aCallsOwnScopeIsWhereItActs() throws RpcException {
        Scopes s = scopes();
        s.names(u -> "Alex");
        Caller m = GM.withMind("companion-alex");
        s.open(m, "mind:companion-alex/game", null, null);
        String a = s.callScope(m, "mind:companion-alex/game/worker-aaaaaaaa", true);
        String b = s.callScope(m, "game/worker-bbbbbbbb", true);
        assertEquals("mind:companion-alex/game/worker-aaaaaaaa", a);
        assertEquals("mind:companion-alex/game/worker-bbbbbbbb", b, "a relative path resolves below the root");
        assertEquals(a, s.acting(m.withScope(a)));
        assertEquals(b, s.acting(m.withScope(b)));
        assertEquals("mind:companion-alex/game", s.acting(m), "the mind's own calls act in its current scope");
        s.open(m.withScope(a), "mind:companion-alex/game/worker-aaaaaaaa/wave", null, null);
        s.use(m.withScope(a), "mind:companion-alex/game/worker-aaaaaaaa");
        assertEquals("mind:companion-alex/game", s.current(m), "a worker's open and use do not move the mind's current scope");
        // for a person: the for- child of the call's own scope
        assertEquals(a + "/for-Alex", s.acting(m.withScope(a).withRequester(UUID.randomUUID())));
        // another principal's tree
        RpcException other = assertThrows(RpcException.class, () -> s.callScope(m, "agent:other/x", true));
        assertEquals(400, other.status());
        // stopped: refused for effects, a read still reads
        s.stop(b, null, "mind:companion-alex", false);
        RpcException stopped = assertThrows(RpcException.class, () -> s.callScope(m, b, true));
        assertEquals(409, stopped.status());
        assertEquals(b, s.callScope(m, b, false), "a read in a stopped scope reads");
        assertEquals(a, s.callScope(m, a, true), "the other worker's scope goes on");
    }

    /**
     * What a person's line names ({@code in:}): scopes somebody opened. A subagent's own and the for- children are told as
     * the scope above them, unless one is paused and the other not; an opened scope whose name only looks alike stays.
     */
    @Test
    void whatTheServerMadeIsNamedByTheOpenedScopeAbove() throws RpcException {
        Scopes s = scopes();
        UUID bob = UUID.randomUUID(), nameless = UUID.randomUUID();
        s.names(u -> u.equals(bob) ? "Bob" : null);
        Caller m = GM.withMind("host");
        s.open(m, "mind:host/war", null, null);
        String worker = s.callScope(m, "mind:host/war/worker-aaaaaaaa", true);
        String forBob = s.acting(m.withScope(worker).withRequester(bob));
        assertEquals(worker + "/for-Bob", forBob);
        assertEquals("mind:host/war", s.opened(forBob));
        assertEquals("mind:host/war", s.opened(s.acting(m.withRequester(nameless))), "a person without a known name too");
        assertEquals("mind:host/war", s.opened("mind:host/war"));
        assertEquals("mind:host", s.opened(s.callScope(m, "mind:host/worker-bbbbbbbb", true)), "no game: the mind");
        s.open(m, "mind:host/for-fun", bob, "Bob");
        assertEquals("mind:host/for-fun", s.opened("mind:host/for-fun"));
        s.open(m, "mind:host/for-Bob", bob, "Bob");
        assertEquals("mind:host/for-Bob", s.opened("mind:host/for-Bob"), "opened by name: a game like any other");
        s.pause(forBob);
        assertEquals(forBob, s.opened(forBob), "paused in a live game: told by itself");
        s.pause("mind:host/war");
        assertEquals("mind:host/war", s.opened(forBob));
    }

    /** An implicit scope that is idle, empty, a leaf and nobody's current is pruned; a used one or one with a child stays. */
    @Test
    void anIdleImplicitLeafIsPruned() throws RpcException {
        long[] now = {1000L};
        Scopes s = new Scopes(null, () -> now[0]);
        Fake rules = new Fake();
        s.hold(Scopes.Kind.RULE, rules);
        Caller m = GM.withMind("judge");
        assertEquals("mind:judge/peek", s.callScope(m, "peek", false));
        assertFalse(s.exists("mind:judge/peek"), "a read makes no scope");
        s.callScope(m, "w1", true);
        rules.live.put("waves", "mind:judge/w1");
        s.callScope(m, "w2/inner", true);
        now[0] += Scopes.IDLE_MS + 1;
        s.callScope(m, "w3", true);
        assertTrue(s.prune(), "an idle implicit leaf goes");
        assertTrue(s.prune(), "and the next");
        assertFalse(s.exists("mind:judge/w1") || s.exists("mind:judge/w2/inner"), "both idle leaves went first");
        assertTrue(s.exists("mind:judge/w2") && s.exists("mind:judge/w3"), "a parent waits for its leaf to go, a used one stays");
        s.open(m, "mind:judge/kept", null, null);
        now[0] += Scopes.IDLE_MS + 1;
        s.use(m, "mind:judge/w3");
        assertTrue(s.prune(), "w2 is a leaf now");
        assertFalse(s.prune(), "w3 is the current scope and kept was opened by hand: neither goes");
        assertTrue(s.exists("mind:judge/kept") && s.exists("mind:judge/w3"));
        // w1 was pruned while its rule lives on (idle by its clock): it still stops by name, rule and all.
        s.stop("mind:judge/w1", null, "mind:judge", false);
        assertTrue(rules.live.isEmpty(), "the pruned scope's rule stopped with it");
        assertEquals(404, assertThrows(RpcException.class, () -> s.stop("mind:judge/nothing", null, "mind:judge", false)).status());
    }

    /** Opening a scope in a full tree makes room among the idle ones, never by dropping the parent it opens below. */
    @Test
    void aFullTreeKeepsTheParentOfWhatOpens() throws RpcException {
        long[] now = {1000};
        Scopes s = new Scopes(null, () -> now[0]);
        s.callScope(GM, "old", true);
        s.callScope(GM, "older", true);
        for (int i = 3; i < Scopes.MAX; i++) s.open(GM, "agent:gm/kept" + i, null, null);
        now[0] += Scopes.IDLE_MS + 1;
        s.open(GM, "agent:gm/old/game", null, null);
        assertTrue(s.exists("agent:gm/old/game") && s.exists("agent:gm/old"));
        assertFalse(s.exists("agent:gm/older"), "the other idle one made room");
    }

    /** "war-2" sorts between "war" and "war/x": neither a stop nor a total of "war" reaches it. */
    @Test
    void aNameThatOnlyBeginsAlikeIsNoChild() throws RpcException {
        Scopes s = scopes();
        for (String p : List.of("war", "war-2", "war/x", "war0")) s.open(GM, "agent:gm/" + p, null, null);
        s.spend("agent:gm/war-2", 1);
        s.spend("agent:gm/war0", 1);
        s.budget("agent:gm/war", 0.5);
        assertNull(s.overBudget("agent:gm/war/x"));
        s.spend("agent:gm/war/x", 0.5);
        assertEquals("agent:gm/war", s.overBudget("agent:gm/war/x"));
        assertEquals("[\"agent:gm/war\",\"agent:gm/war/x\"]", s.stop("agent:gm/war", null, null, false).get("scopes").toString());
        assertFalse(s.isStopped("agent:gm/war-2") || s.isStopped("agent:gm/war0"));
    }
}
