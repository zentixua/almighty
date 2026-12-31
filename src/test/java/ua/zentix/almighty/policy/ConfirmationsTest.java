package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.Agents;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertNotSame;
import static org.junit.jupiter.api.Assertions.assertSame;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/** Who may decide a question, that it expires, and that admins are never flooded (only confirm_first asks a requester). */
class ConfirmationsTest {
    private final AtomicLong now = new AtomicLong(1_000_000);
    private final Confirmations c = new Confirmations(now::get);
    private final Caller gm = new Caller(Agents.of(Map.of("gm", "g".repeat(32))).get("gm"), "t");
    private final UUID alex = UUID.randomUUID();

    private static JsonObject cmd(String command) {
        JsonObject p = new JsonObject();
        p.addProperty("commands", command);
        return p;
    }

    private static JsonObject fn(String line, String argsJson) {
        JsonObject p = new JsonObject();
        p.add("lines", JsonParser.parseString("[\"" + line.replace("\"", "\\\"") + "\"]"));
        p.add("args", JsonParser.parseString(argsJson));
        return p;
    }

    /** Function macros are expanded in what the decider sees, and the question claims undo only for a build here. */
    @Test
    void macrosShownAsTheyRunAndUndoClaimedOnlyWhereKnown() {
        assertEquals("/kill @a", Confirmations.render("function", fn("$kill $(t)", "{\"t\":\"@a\"}")), "shown as they run");
        assertEquals(Confirmations.Undo.REVERTIBLE, Confirmations.undo("build"));
        // Commands: the decision path sets REVERTIBLE from the effects it read (only block writes); nothing claimed here.
        assertEquals(Confirmations.Undo.UNSTATED, Confirmations.undo("command"));
        assertEquals(Confirmations.Undo.UNSTATED, Confirmations.undo("rule.add"));
    }

    @Test
    void wrongNoncesAreLimited() throws Exception {
        Confirmations.Pending p = c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill @a"), alex, Node.COMMAND, alex, "Alex");
        assertTrue(p.nonce().matches("[0-9a-f]{8}"), p.nonce());
        UUID guesser = UUID.randomUUID();
        for (int i = 0; i < Confirmations.WRONG_GUESSES; i++) assertNull(c.byNonce(String.format("x%07d", i), guesser));
        assertTrue(c.guessLocked(guesser));
        assertNull(c.byNonce(p.nonce(), guesser), "locked: not even the right one is looked up");
        assertSame(p, c.byNonce(p.nonce(), alex), "others are not locked");
        assertSame(p, c.byNonce(p.nonce(), null), "the console is never locked");
        now.addAndGet(Confirmations.GUESS_WINDOW_MS);
        assertFalse(c.guessLocked(guesser));
        assertSame(p, c.byNonce(p.nonce(), guesser), "after 10 minutes");
    }

    /** "The question is taken back by whoever asked it; nobody can answer it any more", unless somebody else asked the same. */
    @Test
    void aQuestionTakenBackIsAnsweredByNobody() throws Exception {
        var p = c.ask(Confirmations.Kind.ADMIN, gm, "command", cmd("time set 1"), null, Node.COMMAND, alex, "Alex");
        assertNull(c.withdraw(p, "Alex"));
        assertEquals(Confirmations.State.WITHDRAWN, p.state());
        assertEquals("withdrawn", p.done.join().get("state").getAsString(), "whoever waits hears it");
        assertEquals("already withdrawn", c.decide(p, null, "the console", true, n -> true));
        assertEquals("it is withdrawn already", c.withdraw(p, "Alex"));
        c.forgetHourForTests();
        UUID bob = UUID.randomUUID();
        var both = c.ask(Confirmations.Kind.ADMIN, gm, "command", cmd("time set 2"), null, Node.COMMAND, alex, "Alex");
        assertSame(both, c.ask(Confirmations.Kind.ADMIN, gm, "command", cmd("time set 2"), null, Node.COMMAND, bob, "Bob"));
        assertEquals("somebody else asked the same", c.withdraw(both, "Alex"));
        assertEquals(Confirmations.State.WAITING, both.state());
    }

    @Test
    void requesterQuestionsAreLimited() throws Exception {
        for (int i = 0; i < Confirmations.PER_REQUESTER; i++) c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill @e" + i), alex, Node.COMMAND, alex, "Alex");
        assertEquals(429, assertThrows(RpcException.class, () -> c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill @a"),
                alex, Node.COMMAND, alex, "Alex")).status(), "one player gets at most a few questions at once");
        assertFalse(Confirmations.render("command", cmd("say a§cb\nc")).contains("§"), "shown verbatim");
        JsonObject function = new JsonObject();
        com.google.gson.JsonArray lines = new com.google.gson.JsonArray();
        for (int i = 0; i < 10_000; i++) lines.add("say " + "§".repeat(20) + i);
        function.add("lines", lines);
        int shown = Confirmations.render("function", function, Confirmations.MAX_SHOWN).length();
        assertTrue(shown > Confirmations.MAX_SHOWN && shown < 2 * Confirmations.MAX_SHOWN, "a receipt's is not joined to its end: " + shown);
    }

    /**
     * #855: a call of any length is put to a person. Its start is shown and every character of the rest is on a later
     * page; the call that runs is the one shown; once it ends, it is let go of.
     */
    @Test
    void aCallOfAnyLengthIsAskedForPageByPage() throws Exception {
        JsonObject build = new JsonObject();
        com.google.gson.JsonArray ops = new com.google.gson.JsonArray();
        for (int i = 0; i < 20_000; i++) ops.add(JsonParser.parseString("{\"op\":\"set\",\"pos\":[" + i + ",64,0],\"block\":\"stone 😀\"}"));
        build.add("ops", ops);
        build.addProperty("for", "t1");
        var p = c.ask(Confirmations.Kind.REQUESTER, gm, "build", build, alex, Node.BUILD, alex, "Alex");
        assertTrue(p.text.startsWith("build {\"ops\":[") && p.text.endsWith("…") && p.text.length() <= Confirmations.MAX_SHOWN + 2, p.text);
        StringBuilder read = new StringBuilder();
        for (int i = 1; i <= p.pages; i++) {
            String page = p.page(i);
            assertFalse(Character.isLowSurrogate(page.charAt(0)) || Character.isHighSurrogate(page.charAt(page.length() - 1)), "no character is cut in two");
            read.append(page);
        }
        assertEquals(Confirmations.render("build", build), read.toString());
        assertEquals(p.length, read.length());
        assertNull(p.page(0));
        assertNull(p.page(p.pages + 1));
        assertEquals(build, p.params(), "it runs with what was sent, the ticket too");
        assertNull(c.decide(p, alex, "Alex", false, n -> true));
        assertNull(p.page(2), "an ended question keeps no large call");
        assertTrue(p.describe().get("call").getAsString().startsWith("build "), "its start still says which it was");
    }

    /** #855: where only the start of a call is shown and the server cannot tell what the rest does, the question says so. */
    @Test
    void aLongCallTheServerCannotReadSaysSo() throws Exception {
        String unread = "not everything it does is told here";
        JsonObject script = new JsonObject();
        script.addProperty("code", "x();".repeat(500));
        assertTrue(Facts.english(c.ask(Confirmations.Kind.REQUESTER, gm, "script", script, alex, Node.SCRIPTS_RUN, alex, "Alex").facts).contains(unread));
        JsonObject small = new JsonObject();
        small.addProperty("code", "x();");
        assertFalse(Facts.english(c.ask(Confirmations.Kind.REQUESTER, gm, "script", small, alex, Node.SCRIPTS_RUN, alex, "Alex").facts).contains(unread), "all of it is shown");
        String line = "say " + "x".repeat(Confirmations.MAX_SHOWN);
        var say = FactsTest.fx("say", "chat.all", ua.zentix.almighty.policy.effect.EffectTable.Target.NONE);
        UUID bob = UUID.randomUUID();
        assertTrue(Facts.english(c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd(line), bob, Node.COMMAND, bob, "Bob", null,
                java.util.List.of(say)).facts).contains(unread), "a message's words are not told");
        var kill = FactsTest.fx("kill", "others.harm", ua.zentix.almighty.policy.effect.EffectTable.Target.OTHERS, "targets", FactsTest.who("Jo"));
        assertEquals("kill (Jo)", Facts.english(c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill Jo" + " ".repeat(Confirmations.MAX_SHOWN)), bob,
                Node.COMMAND, bob, "Bob", null, java.util.List.of(kill)).facts), "all of it is told");
        assertTrue(Facts.english(c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd(line), bob, Node.COMMAND, bob, "Bob").facts).contains(unread));
        // What the decision did not read, the server's reader reads before anyone is asked.
        java.util.concurrent.atomic.AtomicInteger reads = new java.util.concurrent.atomic.AtomicInteger();
        c.reader((caller, method, params, known) -> {
            reads.incrementAndGet();
            return java.util.List.of(kill);
        });
        var asked = c.ask(Confirmations.Kind.ADMIN, gm, "command", cmd("kill Jo"), null, Node.COMMAND, alex, "Alex");
        assertEquals("kill (Jo)", Facts.english(asked.facts));
        // One that merges, or that the limits refuse, is not read at all.
        assertSame(asked, c.ask(Confirmations.Kind.ADMIN, gm, "command", cmd("kill Jo"), null, Node.COMMAND, alex, "Alex"));
        assertEquals(2, asked.count());
        assertThrows(RpcException.class, () -> c.ask(Confirmations.Kind.ADMIN, gm, "command", cmd("kill Bo"), null, Node.COMMAND, alex, "Alex"));
        assertEquals(1, reads.get());
    }

    /** No cap per agent: 25 players at an event each wait on their own question. */
    @Test
    void manyPlayersEachWaitOnTheirOwnQuestion() throws Exception {
        for (int i = 0; i < 25; i++) {
            UUID p = UUID.randomUUID();
            c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("tp @s 0 " + i + " 0"), p, Node.COMMAND, p, "P" + i);
        }
    }

    @Test
    void onlyTheRequesterDecidesAndTheFirstAnswerCounts() throws Exception {
        UUID bob = UUID.randomUUID();
        var p = c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill @e"), alex, Node.COMMAND, alex, "Alex");
        assertNotEquals(p.id, p.nonce(), "the agent's id is not the nonce");
        assertTrue(c.decide(p, bob, "Bob", true, n -> true).contains("only Alex"));
        assertNull(c.decide(p, alex, "Alex", false, n -> true));
        assertEquals(Confirmations.State.DENIED, p.state());
        assertTrue(c.decide(p, alex, "Alex", true, n -> true).contains("already"), "the first valid answer decides");
        assertEquals("/kill @e", p.describe().get("call").getAsString());
    }

    /**
     * 06.12 session B11: an allowed run that meets another check reads "allowed by …, then the run asked again (id): …"
     * in the mind's note, never "failed by" the person who allowed it; a run that fails carries its error.
     */
    @Test
    void anAllowedRunThatAsksAgainIsNoFailure() throws Exception {
        var p = c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill @e"), alex, Node.COMMAND, alex, "Alex");
        assertNull(c.decide(p, alex, "Alex", true, n -> true));
        RpcException again = new RpcException(202, "pending", "Waiting for an admin to confirm in game: /kill @e");
        again.detail("id", "c9");
        Confirmations.ended(p, null, new java.util.concurrent.CompletionException(again));
        assertEquals(Confirmations.State.ASKED_AGAIN, p.state());
        String note = Decisions.outcomeText(p.id, "Alex", p.done.getNow(null), p.text);
        assertTrue(note.contains("allowed by Alex, then the run asked again (c9): Waiting for an admin"), note);
        assertFalse(note.contains("failed"), note);

        var q = c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill @e[type=pig]"), alex, Node.COMMAND, alex, "Alex");
        assertNull(c.decide(q, alex, "Alex", true, n -> true));
        Confirmations.ended(q, null, RpcException.badRequest("no such entity"));
        String failed = Decisions.outcomeText(q.id, "Alex", q.done.getNow(null), q.text);
        assertTrue(failed.contains("allowed by Alex, then the run failed: no such entity"), failed);
    }

    /** The admin asks' limits are the owner's defaults ([defaults] admin_asks_per_hour, admin_ask_minutes). */
    @Test
    void adminAskLimitsAreTheOwnersDefaults() throws Exception {
        Policies p = Policies.of(Policy.defaults());
        try {
            p.set(Policy.parse("[defaults]\nadmin_asks_per_hour = 2\nadmin_ask_minutes = 1"));
            c.ask(Confirmations.Kind.ADMIN, gm, "build", JsonParser.parseString("{\"ops\":[1]}").getAsJsonObject(), null, Node.BUILD, alex, "Alex");
            now.addAndGet(60_000);
            c.ask(Confirmations.Kind.ADMIN, gm, "build", JsonParser.parseString("{\"ops\":[2]}").getAsJsonObject(), null, Node.BUILD, alex, "Alex");
            RpcException e = assertThrows(RpcException.class, () -> c.ask(Confirmations.Kind.ADMIN, gm, "build",
                    JsonParser.parseString("{\"ops\":[3]}").getAsJsonObject(), null, Node.BUILD, UUID.randomUUID(), "Sam"));
            assertTrue(e.getMessage().contains("this hour"), "two an hour: " + e.getMessage());
        } finally {
            p.set(Policy.defaults());
        }
    }

    @Test
    void questionsExpire() throws Exception {
        var p = c.ask(Confirmations.Kind.REQUESTER, gm, "command", cmd("kill @e"), alex, Node.COMMAND, alex, "Alex");
        now.addAndGet(Confirmations.REQUESTER_TTL_MS);
        assertEquals(1, c.expire(now.get()).size());
        assertEquals(Confirmations.State.EXPIRED, p.state());
        assertTrue(p.describe().get("state").getAsString().equals("expired"));
    }

    @Test
    void adminsAreNeverFlooded() throws Exception {
        UUID verifiedAdmin = UUID.fromString("069a79f4-44e9-4726-a5be-fca90e38aaf5");
        var first = c.ask(Confirmations.Kind.ADMIN, gm, "build", JsonParser.parseString("{\"ops\":[1]}").getAsJsonObject(), null,
                Node.BUILD, alex, "Alex");
        // The same request again merges, from anyone.
        var again = c.ask(Confirmations.Kind.ADMIN, gm, "build", JsonParser.parseString("{\"ops\":[1]}").getAsJsonObject(), null,
                Node.BUILD, UUID.randomUUID(), "Sam");
        assertSame(first, again);
        assertEquals(2, again.describe().get("count").getAsInt());
        // A different request from the same player within 10 minutes: refused, nobody is asked.
        RpcException e = assertThrows(RpcException.class, () -> c.ask(Confirmations.Kind.ADMIN, gm, "build",
                JsonParser.parseString("{\"ops\":[2]}").getAsJsonObject(), null, Node.BUILD, alex, "Alex"));
        assertEquals(429, e.status());
        // At most 20 per hour overall.
        for (int i = 0; i < PolicyNumbers.DEFAULT.get(PolicyNumbers.Key.ADMIN_ASKS_PER_HOUR) - 1; i++) {
            c.ask(Confirmations.Kind.ADMIN, gm, "build", JsonParser.parseString("{\"ops\":[" + (10 + i) + "]}").getAsJsonObject(),
                    null, Node.BUILD, UUID.randomUUID(), "P" + i);
        }
        assertThrows(RpcException.class, () -> c.ask(Confirmations.Kind.ADMIN, gm, "build",
                JsonParser.parseString("{\"ops\":[99]}").getAsJsonObject(), null, Node.BUILD, UUID.randomUUID(), "Late"));
        assertEquals(PolicyNumbers.DEFAULT.get(PolicyNumbers.Key.ADMIN_ASKS_PER_HOUR), c.waitingForAdmins().size());
        // Only a verified holder of the right decides.
        assertTrue(c.decide(first, UUID.randomUUID(), "Nobody", true, n -> false).contains("do not hold"));
        // Holding the call's own node is not enough: deciding for others needs almighty.approve (final audit m2).
        assertTrue(c.decide(first, verifiedAdmin, "Member", true, n -> n == Node.BUILD).contains("do not hold"));
        assertNull(c.decide(first, verifiedAdmin, "Admin", true, n -> true));
    }

    /**
     * Identical admin asks merge per principal, so two minds of one host agent never share a question
     * (each hears its own outcome note, Decisions), while the same mind's repeat still merges.
     */
    @Test
    void asksMergePerMind() throws Exception {
        var a = c.ask(Confirmations.Kind.ADMIN, gm.withMind("companion-alex"), "build", JsonParser.parseString("{\"ops\":[1]}").getAsJsonObject(),
                null, Node.BUILD, alex, "Alex");
        var b = c.ask(Confirmations.Kind.ADMIN, gm.withMind("companion-sam"), "build", JsonParser.parseString("{\"ops\":[1]}").getAsJsonObject(),
                null, Node.BUILD, UUID.randomUUID(), "Sam");
        assertNotSame(a, b, "another mind's identical call is its own question");
        var again = c.ask(Confirmations.Kind.ADMIN, gm.withMind("companion-alex"), "build", JsonParser.parseString("{\"ops\":[1]}").getAsJsonObject(),
                null, Node.BUILD, UUID.randomUUID(), "Bob");
        assertSame(a, again, "the same mind's repeat merges");
    }

    /** An allowed call whose run only opens the next question (a 202, even wrapped) is not told as failed. */
    @Test
    void anotherQuestionIsNoFailure() {
        RpcException next = new RpcException(202, "pending", "second check");
        assertTrue(Decisions.waitsAgain(next));
        assertTrue(Decisions.waitsAgain(new java.util.concurrent.CompletionException(next)));
        assertFalse(Decisions.waitsAgain(new RpcException(409, "conflict", "changed meanwhile")));
        assertFalse(Decisions.waitsAgain(new IllegalStateException("broken")));
    }
}
