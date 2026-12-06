package ua.zentix.almighty.policy;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileAccess;
import ua.zentix.almighty.documents.FileTree;

import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletionException;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Consent as rights (gm-sessions WP8; the {@code file} tool's description of {@code rights/grants/}): only the person
 * writes their grant, by their own click, never a mind on their words; it is filed under them; its grantee, kinds, zone
 * and end decide what it reaches; deleting it or its end stops it at once (the index the gate reads is live).
 */
class GrantsTest {
    @TempDir
    Path root;

    private static final UUID ALEX = UUID.fromString("00000000-0000-0000-0000-00000000a1e7");
    /** Alex's own click on a judge's button: the judge's mind, Alex's ticket, the server marked it Alex's own act. */
    private static final FileAccess.Who CLICK = new FileAccess.Who(false, "judge", "gm", "Alex", false, ALEX, true);
    /** The judge serving Alex's line (for: Alex): Alex's words, not Alex's act. */
    private static final FileAccess.Who WORDS = new FileAccess.Who(false, "judge", "gm", "Alex", false, ALEX, false);
    private static final FileAccess.Who JUDGE = new FileAccess.Who(false, "judge", "gm", null, false);
    private static final String JOIN = "{\\\"grantee\\\": \\\"judge\\\", \\\"kinds\\\": [\\\"self.state\\\", \\\"self.move\\\"], \\\"zone\\\": \\\"arena\\\"}";

    private static JsonObject call(FileTree t, FileAccess.Who who, String json) throws RpcException {
        try {
            return t.call(new Args(JsonParser.parseString(json).getAsJsonObject(), Caller.INTERNAL), who).join().getAsJsonObject();
        } catch (CompletionException e) {
            throw (RpcException) e.getCause();
        }
    }

    /** Every mind asked about is open, opened at 7. */
    private static final java.util.function.Function<String, Long> OPEN = n -> 7L;

    private static Policy.Zone arena() {
        return new Policy.Zone("arena", "minecraft:overworld", new int[] {0, 0, 0}, new int[] {10, 10, 10}, Set.of(), Set.of());
    }

    @Test
    void onlyThePersonsOwnClickWritesTheirGrantFiledUnderThem() throws Exception {
        FileTree t = new FileTree(root).maxFiles(() -> 100);
        String write = "{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":\"" + JOIN + "\"}";
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, WORDS, write)).status(), "a mind serving their words never grants");
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, JUDGE, write)).status(), "nor a mind on its own");
        JsonObject done = call(t, CLICK, write);
        assertEquals("rights/grants/alex/bb.json", done.get("path").getAsString(), "filed under its grantor");
        Grants g = new Grants(t.dir(), System::currentTimeMillis);
        g.reload();
        Grants.Grant grant = g.at("rights/grants/alex/bb.json");
        assertEquals(ALEX, grant.grantorId());
        assertEquals("mind:judge", grant.grantee());
        assertEquals(Set.of("self.state", "self.move"), grant.kinds());
        JsonObject read = call(t, CLICK, "{\"action\":\"read\",\"path\":\"rights/grants/alex/bb.json\"}");
        assertEquals(List.of("Alex", "mind:judge", "owner"), List.of(read.getAsJsonArray("readers").get(0).getAsString(),
                read.getAsJsonArray("readers").get(1).getAsString(), read.getAsJsonArray("readers").get(2).getAsString()), "its readers: grantor, grantee, owner");
        // The judge reads it (it is the grantee) but cannot widen, undo or remove it.
        call(t, JUDGE, "{\"action\":\"read\",\"path\":\"rights/grants/alex/bb.json\"}");
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, JUDGE, "{\"action\":\"write\",\"path\":\"rights/grants/alex/bb.json\",\"text\":\"\"}")).status());
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, WORDS, "{\"action\":\"undo\",\"path\":\"rights/grants/alex/bb.json\"}")).status(),
                "a mind cannot bring back what the person ended, nor change it by undo");
        // The text never names someone else as the grantor, and readers are fixed.
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, CLICK, "{\"action\":\"write\",\"path\":\"rights/grants/x.json\",\"text\":"
                + "\"{\\\"grantor\\\": \\\"Bob\\\", \\\"grantee\\\": \\\"judge\\\", \\\"kinds\\\": [\\\"self.move\\\"]}\"}")).status());
        assertEquals(400, assertThrows(RpcException.class, () -> call(t, CLICK, "{\"action\":\"write\",\"path\":\"rights/grants/x.json\",\"text\":\""
                + JOIN + "\",\"readers\":[\"all\"]}")).status());
        // Only self kinds: what a person may do to themselves.
        assertEquals(400, assertThrows(RpcException.class, () -> call(t, CLICK, "{\"action\":\"write\",\"path\":\"rights/grants/x.json\",\"text\":"
                + "\"{\\\"grantee\\\": \\\"judge\\\", \\\"kinds\\\": [\\\"others.harm\\\"]}\"}")).status());
        // Their own click removes it: the index forgets it at the next read.
        call(t, CLICK, "{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":\"\"}");
        g.reload();
        assertTrue(g.of(ALEX).isEmpty(), "deleting it ends it");
    }

    @Test
    void aGrantReachesItsGranteeTreeAndZoneUntilItsEnd() throws Exception {
        AtomicLong now = new AtomicLong(1_000_000);
        Grants.Written w = Grants.normalize("{\"grantee\": \"mind:alex/bb\", \"kinds\": [\"self.state\"], \"zone\": \"arena\", \"minutes\": 30}",
                "Alex", ALEX, now.get(), OPEN);
        Grants.Grant g = Grants.parse("rights/grants/alex/bb.json", w.text());
        assertEquals(now.get() + 30 * 60_000, g.until());
        assertTrue(g.reaches("self.state", List.of("mind:alex/bb")), "the scope itself");
        assertTrue(g.reaches("self.state", List.of("mind:judge", "mind:alex/bb/final")), "a mind opened below it");
        assertFalse(g.reaches("self.move", List.of("mind:alex/bb")), "only its kinds");
        assertFalse(g.reaches("self.state", List.of("mind:alex", "mind:alex/bbq")), "not the scope above, nor a sibling");
        Map<String, Policy.Zone> zones = Map.of("arena", arena());
        assertTrue(g.holdsAt(new Grants.At("minecraft:overworld", 5, 5, 5), zones::get));
        assertFalse(g.holdsAt(new Grants.At("minecraft:overworld", 11, 5, 5), zones::get), "outside the zone");
        assertFalse(g.holdsAt(null, zones::get), "offline: in no zone");
        assertFalse(g.holdsAt(new Grants.At("minecraft:overworld", 5, 5, 5), Map.<String, Policy.Zone>of()::get), "a removed zone holds nobody");
        assertTrue(g.live(now.get()) && !g.live(g.until()), "it ends at its end");
        // The default life is an hour; at most 30 days.
        assertEquals(now.get() + Grants.DEFAULT_MINUTES * 60_000,
                Grants.parse("p", Grants.normalize("{\"grantee\": \"judge\", \"kinds\": [\"self.move\"]}", "Alex", ALEX, now.get(), OPEN).text()).until());
        assertEquals(400, assertThrows(RpcException.class, () -> Grants.normalize("{\"grantee\": \"judge\", \"kinds\": [\"self.move\"], \"until\": \"2999-01-01T00:00:00Z\"}",
                "Alex", ALEX, now.get(), OPEN)).status());
        // A grant is to the mind running now: one closed and opened again under the name is another mind.
        assertEquals(7L, g.since());
        assertTrue(g.sameMind(OPEN));
        assertFalse(g.sameMind(n -> 8L), "the name opened again");
        assertFalse(g.sameMind(n -> null), "the mind closed");
        assertEquals(400, assertThrows(RpcException.class, () -> Grants.normalize("{\"grantee\": \"judge\", \"kinds\": [\"self.move\"]}",
                "Alex", ALEX, now.get(), n -> null)).status(), "no such mind open");
        assertEquals(400, assertThrows(RpcException.class, () -> Grants.normalize("{\"grantee\": \"no body\", \"kinds\": [\"self.move\"]}", "Alex", ALEX, now.get(), OPEN)).status());
    }

    @Test
    void consentIsLiveAndLeavingEndsWhatReachesTheTarget() throws Exception {
        FileTree t = new FileTree(root).maxFiles(() -> 100);
        AtomicLong now = new AtomicLong(System.currentTimeMillis());
        call(t, CLICK, "{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":\"{\\\"grantee\\\": \\\"mind:alex/bb\\\", \\\"kinds\\\": [\\\"self.move\\\"]}\"}");
        call(t, CLICK, "{\"action\":\"write\",\"path\":\"rights/grants/tutor.json\",\"text\":\"{\\\"grantee\\\": \\\"tutor\\\", \\\"kinds\\\": [\\\"self.items\\\"]}\"}");
        Grants g = new Grants(t.dir(), now::get);
        Grants.At here = new Grants.At("minecraft:overworld", 0, 64, 0);
        assertTrue(g.consents(ALEX, "self.move", List.of("mind:judge", "mind:alex/bb"), here, n -> null, n -> 0L), "a judge opened in the game");
        assertFalse(g.consents(ALEX, "self.move", List.of("mind:other"), here, n -> null, n -> 0L), "another mind");
        assertFalse(g.consents(UUID.randomUUID(), "self.move", List.of("mind:alex/bb"), here, n -> null, n -> 0L), "someone who granted nothing");
        assertTrue(g.anyFor(List.of("mind:tutor")) && !g.anyFor(List.of("mind:nobody")));
        assertEquals(List.of("rights/grants/alex/bb.json"), g.leaving(ALEX, "mind:alex/bb"), "leaving the game ends the game's grant only");
        assertEquals(List.of("rights/grants/alex/bb.json"), g.leaving(ALEX, "mind:alex/bb/final"), "leaving a part of it ends the grant that reaches it");
        assertEquals(2, g.leaving(ALEX, null).size(), "leaving everything");
        now.addAndGet(Grants.DEFAULT_MINUTES * 60_000 + 60_000);
        assertFalse(g.consents(ALEX, "self.move", List.of("mind:alex/bb"), here, n -> null, n -> 0L), "past its end: refused at once");
        assertTrue(g.of(ALEX).isEmpty());
    }

    /**
     * A join on one's own words (the file tool's description): a grant of lines alone says where the person's own lines
     * go, so their own request (a mind serving their line, for them) writes or removes it; anything more, or turning
     * another grant into it, stays their click's. It reaches the grantee's tree until its end; it is never an effect kind.
     */
    @Test
    void theirOwnRequestWritesAGrantOfTheirLinesAlone() throws Exception {
        FileTree t = new FileTree(root).maxFiles(() -> 100);
        String lines = "{\"action\":\"write\",\"path\":\"rights/grants/host.json\",\"text\":\"{\\\"grantee\\\": \\\"host\\\", \\\"kinds\\\": [\\\"lines\\\"]}\"}";
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, JUDGE, lines)).status(), "a mind on its own never writes it");
        assertEquals("rights/grants/alex/host.json", call(t, WORDS, lines).get("path").getAsString(), "Alex's own request writes it, filed under Alex");
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, WORDS, "{\"action\":\"write\",\"path\":\"rights/grants/more.json\",\"text\":"
                + "\"{\\\"grantee\\\": \\\"host\\\", \\\"kinds\\\": [\\\"lines\\\", \\\"self.move\\\"]}\"}")).status(), "lines and more: their click only");
        call(t, CLICK, "{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":\"" + JOIN + "\"}");
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, WORDS, "{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":"
                + "\"{\\\"grantee\\\": \\\"host\\\", \\\"kinds\\\": [\\\"lines\\\"]}\"}")).status(), "words never rewrite a grant of more");
        assertEquals(403, assertThrows(RpcException.class, () -> call(t, WORDS, "{\"action\":\"write\",\"path\":\"rights/grants/bb.json\",\"text\":\"\"}")).status(),
                "nor remove it");
        AtomicLong now = new AtomicLong(System.currentTimeMillis());
        Grants g = new Grants(t.dir(), now::get);
        assertTrue(g.lines("Alex", List.of("mind:host/round"), OPEN), "the host's tree takes Alex's lines");
        assertTrue(g.lines("alex", Grants.acting("judge", "mind:judge", m -> "mind:host"), OPEN), "and a mind opened in it");
        assertFalse(g.lines("Alex", List.of("mind:judge"), OPEN), "another mind does not");
        assertFalse(g.lines("Bob", List.of("mind:host"), OPEN), "nor anyone's but Alex's");
        assertFalse(Grants.KINDS.contains(Grants.LINES), "never an effect kind the gate re-reads");
        assertTrue(Grants.linesOnly("{\"kinds\":[\"lines\"]}") && !Grants.linesOnly("{\"kinds\":[\"lines\",\"self.move\"]}") && !Grants.linesOnly(""));
        call(t, WORDS, "{\"action\":\"write\",\"path\":\"rights/grants/host.json\",\"text\":\"\"}");
        g.reload();
        assertFalse(g.lines("Alex", List.of("mind:host"), OPEN), "their own request removes it too");
        call(t, WORDS, lines);
        g.reload();
        now.set(System.currentTimeMillis() + Grants.DEFAULT_MINUTES * 60_000 + 60_000);
        assertFalse(g.lines("Alex", List.of("mind:host"), OPEN), "past its end");
    }
}
