package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.stream.Streams;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * A world keeps its conversations over an update: {@code saved/minds.json} and {@code saved/scopes.json} were written by
 * the released version's own code (a companion with one line its host had and one it had not, a stop it had not confirmed and a
 * task; a judge with every setting and two notes; scopes paused, stopped, adopted, implicit and over budget). They open
 * whole, and what is written then opens the same.
 */
class SavedMindsTest {
    private static final UUID ANN = UUID.fromString("00000000-0000-4000-8000-00000000000a"), BOB = UUID.fromString("00000000-0000-4000-8000-00000000000b");
    private static final String ROOT = "mind:companion-ann";

    @Test
    void aSavedWorldOpensWhole(@TempDir Path dir) throws Exception {
        for (String f : List.of("minds.json", "scopes.json")) {
            try (var in = SavedMindsTest.class.getResourceAsStream("/saved/" + f)) {
                Files.copy(in, dir.resolve(f));
            }
        }
        opens(dir);
        // And again from what this version wrote.
        opens(dir);
    }

    /** One damaged mind or scope is skipped, and the others open: a null or an unknown word in it never reaches the host's poll. */
    @Test
    void aDamagedOneIsSkippedAlone(@TempDir Path dir) throws Exception {
        for (String damage : List.of("\"delivery\":null", "\"drop_all\":null", "\"work\":[{\"kind\":\"what\",\"by\":[]}]", "\"inbox\":[{\"seq\":1}]", "\"stops\":[{\"id\":\"s1\"}]")) {
            Files.writeString(dir.resolve("minds.json"), "{\"minds\":[{\"name\":\"broken\"," + damage + "},{\"name\":\"good\"}]}");
            Files.writeString(dir.resolve("scopes.json"), "{\"scopes\":[{\"path\":\"mind:broken\",\"state\":\"what\"},{\"path\":\"mind:good\"}]}");
            Scopes scopes = new Scopes(dir.resolve("scopes.json"), () -> 6000L);
            Minds m = new Minds(dir.resolve("minds.json"), new Streams(), scopes, () -> 6000L);
            m.load();
            assertEquals(Set.of("good"), m.live.keySet(), damage);
            assertFalse(scopes.exists("mind:broken"), damage);
            assertTrue(scopes.exists("mind:good"), damage);
        }
    }

    private static void opens(Path dir) throws Exception {
        Scopes scopes = new Scopes(dir.resolve("scopes.json"), () -> 6000L);
        Minds m = new Minds(dir.resolve("minds.json"), new Streams(), scopes, () -> 6000L);
        m.load();

        assertEquals("companion-ann", m.companionOf(ANN, "Ann"), "the same companion");
        assertEquals(Set.of("companion-ann", "judge"), m.live.keySet());
        Mind companion = m.live.get("companion-ann"), judge = m.live.get("judge");
        assertEquals("session-1", companion.sessionId, "the conversation goes on");
        assertTrue(companion.brief.startsWith("You are Ann's companion"));
        assertEquals(0.25, companion.spendUsd);
        assertFalse(companion.batch());
        assertEquals("digs", companion.tasks.get(0).getAsJsonObject().get("description").getAsString());
        assertEquals(Set.of(ANN, BOB), companion.readFrom);
        assertTrue(companion.busy);
        assertEquals(List.of(new Gate.Request(Gate.Request.Kind.LINE, List.of(new Gate.Actor(ANN, "Ann")))), m.work("companion-ann"));
        assertTrue(m.stopPending(ROOT + "/old"));

        assertEquals(new Gate.Actor(BOB, "Bob"), judge.owner());
        assertEquals("Bob", judge.personName);
        assertEquals(ROOT, judge.opener);
        assertEquals("builder", judge.capAgent);
        assertEquals(List.of("observe.players"), judge.drop);
        assertEquals(Set.of("observe.players", "file:games/secret.md"), judge.dropAll);
        assertTrue(m.hidden("judge", "games/secret.md"));
        assertEquals(List.of("You judge.", "sonnet", "high"), List.of(judge.brief, judge.model, judge.effort));
        assertEquals(List.of(3.0, 3.0), List.of(judge.budgetUsd, judge.spendUsd));
        assertEquals(List.of(5000L, 3_605_000L), List.of(judge.opened, judge.expires));
        assertTrue(judge.batch());
        assertEquals(30, judge.batchS);
        assertEquals(ROOT + "/war", judge.scope);
        assertFalse(judge.busy);
        List<Mind.Delivery> notes = new ArrayList<>(judge.inbox.values());
        assertEquals(List.of("d3", "d4"), notes.stream().map(d -> d.id).toList());
        assertEquals(List.of(new Gate.Actor(BOB, "Bob", Set.of("builder"), Set.of("web"))), notes.getFirst().by, "with its writer's limits");
        assertTrue(notes.getFirst().rule);
        assertEquals(List.of(Gate.Actor.FLOOR), notes.getLast().by);
        assertFalse(notes.getLast().rule);

        assertTrue(scopes.paused(ROOT + "/war/helper"), "paused above");
        assertTrue(scopes.isStopped(ROOT + "/old"));
        assertEquals(ROOT + "/war", scopes.overBudget(ROOT + "/war"));
        assertEquals(List.of(ROOT + "/build", ROOT + "/war"), scopes.serving(BOB), "his own and the one he adopted");
        assertEquals(List.of(ROOT), scopes.serving(ANN));
        assertEquals(ROOT + "/war", scopes.opened(ROOT + "/war/helper"), "a subagent's own scope is told apart");
        JsonObject war = null, old = null;
        for (var e : scopes.list(p -> true, p -> null)) {
            JsonObject s = e.getAsJsonObject();
            if (s.get("path").getAsString().equals(ROOT + "/war")) war = s;
            if (s.get("path").getAsString().equals(ROOT + "/old")) old = s;
        }
        assertNotNull(war);
        assertEquals(List.of(4.5, 2.5, 7.0), List.of(war.get("usd").getAsDouble(), war.get("budget_usd").getAsDouble(), war.get("tick_ms").getAsDouble()));
        assertEquals("Ann", war.get("serves").getAsString());
        assertEquals("Ann", old.get("stopped_by").getAsString());
        scopes.pause(ROOT + "/build");
        scopes.resume(ROOT + "/build");

        // The host that did not restart polls on from its own cursor: its numbers go on, both lines go, the read one marked.
        JsonObject page = m.host().poll(500L, 0);
        assertTrue(page.get("next").getAsLong() > 500);
        // The judge's notes wait: it is paused with the war it was opened in.
        assertEquals("paused", m.host().hold(judge));
        assertTrue(items(page, "note").isEmpty());
        List<JsonObject> lines = items(page, "line");
        assertEquals(List.of("d1", "d2"), lines.stream().map(l -> l.get("delivery").getAsString()).toList());
        assertTrue(lines.getFirst().has("redelivered"));
        assertEquals("command: build a wall (change 7)", lines.getFirst().getAsJsonArray("effects").get(0).getAsJsonObject().get("summary").getAsString());
        JsonObject stop = items(page, "stop").getFirst();
        assertEquals("Scope old was stopped.", stop.get("text").getAsString());
        assertEquals("Ann", stop.get("by").getAsString());

        // As saved, for the next opening.
        Mind.Delivery unread = companion.inbox.get("d2");
        unread.handed = false;
        companion.work.removeLast();
        m.close();
        scopes.close();
    }

    private static List<JsonObject> items(JsonObject page, String kind) {
        List<JsonObject> out = new ArrayList<>();
        for (var e : page.getAsJsonArray("items")) if (e.getAsJsonObject().get("kind").getAsString().equals(kind)) out.add(e.getAsJsonObject());
        return out;
    }
}
