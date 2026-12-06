package ua.zentix.almighty.mind;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import org.junit.jupiter.api.Test;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Tickets;
import ua.zentix.almighty.scope.Scopes;
import ua.zentix.almighty.stream.Streams;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * #618, the host protocol (C5; docs/architecture/minds.md): every {@code open} item and {@code host.minds} entry carries
 * the mind's {@code powers}; a change while it lives (a drop, the table) reaches the host as a {@code set} item; a
 * person's line carries {@code lacks}, the mind's lent powers the speaker does not hold; {@code host.limit workspace}
 * holds no one's line and stays until the host clears it or the mind closes. The powers themselves are the gate's
 * ({@code GateTest}).
 */
class PowersTest {
    private final AtomicLong now = new AtomicLong(1_000_000_000L);
    private final Streams streams = new Streams();
    private final Scopes scopes = new Scopes(null, now::get);
    private final Tickets tickets = new Tickets(now::get);
    private final UUID alex = UUID.randomUUID();
    private final UUID guest = UUID.randomUUID();
    /** Whether the table gives the host's minds the web (a rights-table edit flips it). */
    private final AtomicBoolean web = new AtomicBoolean(true);

    /** A gate stand-in: the three powers minus drops, none for a mind a guest caps; Alex holds the workspace, not the web. */
    private Minds minds() {
        return minds(null);
    }

    private Minds minds(java.nio.file.Path file) {
        Minds m = new Minds(file, streams, scopes, tickets, now::get);
        m.powers(new Minds.Powers() {
            @Override
            public List<String> of(Gate.MindCap cap) {
                if (cap.capPersons().contains(guest)) return List.of();
                List<String> out = new ArrayList<>();
                for (String p : List.of("workspace", "web", "engine")) {
                    if (!cap.drop().contains(p) && (web.get() || !p.equals("web"))) out.add(p);
                }
                return out;
            }

            @Override
            public boolean personHolds(UUID person, String power) {
                return person.equals(alex) && power.equals("workspace");
            }

            @Override
            public String canAllow(Gate.MindCap cap, String power) {
                return cap.drop().contains(power) ? Gate.DROPPED : "Ann can allow " + power + ".";
            }

            @Override
            public String canAllowPerson(UUID person, String power) {
                return "Ann or Bob can allow " + power + ".";
            }
        });
        m.load();
        return m;
    }

    private static Minds.Opening opening(String name, Set<UUID> caps, List<String> drop) {
        return new Minds.Opening(name, "agent:gm", null, null, null, caps, drop, Set.copyOf(drop), "You judge.", null, null, 0, 0,
                false, 60, null);
    }

    private static List<JsonObject> kind(Minds m, String kind) throws InterruptedException {
        List<JsonObject> out = new ArrayList<>();
        for (var e : m.host().poll(null, 0).getAsJsonArray("items")) {
            if (e.getAsJsonObject().get("kind").getAsString().equals(kind)) out.add(e.getAsJsonObject());
        }
        return out;
    }

    private static List<String> strings(JsonArray a) {
        List<String> out = new ArrayList<>();
        a.forEach(e -> out.add(e.getAsString()));
        return out;
    }

    private static JsonObject named(JsonArray minds, String name) {
        for (var e : minds) if (e.getAsJsonObject().get("name").getAsString().equals(name)) return e.getAsJsonObject();
        throw new AssertionError("no " + name + " in " + minds);
    }

    @Test
    void openAndMindsCarryThePowers() throws Exception {
        Minds m = minds();
        m.open(opening("owners", Set.of(), List.of()));
        m.open(opening("kids", Set.of(), List.of("web")));
        m.open(opening("guests", Set.of(guest), List.of()));
        List<JsonObject> opens = kind(m, "open");
        assertEquals(List.of("workspace", "web", "engine"), strings(opens.get(0).getAsJsonArray("powers")), "an owner's mind holds them all");
        assertEquals(List.of("workspace", "engine"), strings(opens.get(1).getAsJsonArray("powers")), "drop web: no web");
        assertEquals(List.of(), strings(opens.get(2).getAsJsonArray("powers")), "a guest's mind holds none");
        // Principle 4: with each power it lacks, who can give it, so the mind's refusal names them.
        assertEquals(0, opens.get(0).getAsJsonObject("allow").size(), "nothing lacking: nothing to allow");
        assertEquals(Gate.DROPPED, opens.get(1).getAsJsonObject("allow").get("web").getAsString(), "a dropped power: nobody");
        assertEquals("Ann can allow web.", opens.get(2).getAsJsonObject("allow").get("web").getAsString());
        assertEquals(Set.of("workspace", "web", "engine"), opens.get(2).getAsJsonObject("allow").keySet());
        JsonArray all = m.host().minds();
        assertEquals(List.of("workspace", "engine"), strings(named(all, "kids").getAsJsonArray("powers")));
        assertEquals(List.of(), strings(named(all, "guests").getAsJsonArray("powers")));
    }

    @Test
    void aChangeWhileTheMindLivesIsASetItem() throws Exception {
        Minds m = minds();
        m.open(opening("judge", Set.of(), List.of()));
        kind(m, "open");
        m.set("judge", new Minds.Change(null, null, null, List.of("workspace"), null, null, null, null));
        List<JsonObject> sets = kind(m, "set");
        assertEquals(1, sets.size());
        assertEquals(List.of("web", "engine"), strings(sets.getFirst().getAsJsonArray("powers")), "a dropped power goes at once");
        assertEquals(Set.of("workspace"), sets.getFirst().getAsJsonObject("allow").keySet(), "and that nobody can give it back");
        assertEquals(Gate.DROPPED, sets.getFirst().getAsJsonObject("allow").get("workspace").getAsString());
        // A rights-table edit: the next poll after the look interval tells the host.
        web.set(false);
        now.addAndGet(Host.POWERS_MS);
        JsonObject next = m.host().poll(null, 0);
        List<JsonObject> changed = new ArrayList<>();
        for (var e : next.getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("kind").getAsString().equals("set") && o.has("powers") && strings(o.getAsJsonArray("powers")).equals(List.of("engine"))) changed.add(o);
        }
        assertEquals(1, changed.size(), "the table's change reaches the host: " + next);
        now.addAndGet(Host.POWERS_MS);
        long sets2 = 0;
        for (var e : m.host().poll(next.get("next").getAsLong(), 0).getAsJsonArray("items")) if (e.getAsJsonObject().get("kind").getAsString().equals("set")) sets2++;
        assertEquals(0, sets2, "told once per change");
    }

    /** A mind loaded from disk after a restart was never told its powers: the first poll tells the host. */
    @Test
    void aMindLoadedFromDiskIsToldItsPowers(@org.junit.jupiter.api.io.TempDir java.nio.file.Path dir) throws Exception {
        Minds before = minds(dir.resolve("minds.json"));
        before.open(opening("judge", Set.of(), List.of("web")));
        before.close();
        Minds after = minds(dir.resolve("minds.json"));
        List<JsonObject> powers = new ArrayList<>();
        for (JsonObject s : kind(after, "set")) if (s.has("powers")) powers.add(s);
        assertEquals(1, powers.size(), "one set item with its powers");
        assertEquals(List.of("workspace", "engine"), strings(powers.getFirst().getAsJsonArray("powers")));
    }

    @Test
    void aLineCarriesWhatTheSpeakerLacks() throws Exception {
        Minds m = minds();
        m.open(opening("judge", Set.of(), List.of()));
        m.open(opening("kids", Set.of(), List.of("web")));
        String ticket = Tickets.newId();
        tickets.mint(ticket, alex, "Alex", "gm", 1, true);
        m.line("judge", alex, "Alex", 1, ticket, "find the wiki", null, null);
        m.line("kids", alex, "Alex", 2, null, "hi", null, null);
        m.noted("judge", streams.append("mind/judge", Streams.Source.SERVER, note()));
        JsonObject line = null, kidsLine = null, noteItem = null;
        for (var e : m.host().poll(null, 0).getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("kind").getAsString().equals("line") && o.get("mind").getAsString().equals("judge")) line = o;
            if (o.get("kind").getAsString().equals("line") && o.get("mind").getAsString().equals("kids")) kidsLine = o;
            if (o.get("kind").getAsString().equals("note")) noteItem = o;
        }
        assertEquals(List.of("web"), strings(line.getAsJsonArray("lacks")), "Alex holds the workspace, not the web: engine is never lent");
        assertEquals("{\"web\":\"Ann or Bob can allow web.\"}", line.getAsJsonObject("allow").toString(), "who can give Alex the web");
        assertNull(kidsLine.get("lacks"), "nothing the mind holds is missing: absent");
        assertNull(kidsLine.get("allow"));
        assertNull(noteItem.get("lacks"), "notes carry none");
        m.host().minds();
        for (var e : m.host().poll(null, 0).getAsJsonArray("items")) {
            JsonObject o = e.getAsJsonObject();
            if (o.get("kind").getAsString().equals("line") && o.get("mind").getAsString().equals("judge")) {
                assertEquals(List.of("web"), strings(o.getAsJsonArray("lacks")), "kept on a redelivery");
                assertTrue(o.has("allow"), "with who can allow it");
            }
        }
    }

    private static JsonObject note() {
        JsonObject e = new JsonObject();
        e.addProperty("type", "note");
        e.addProperty("text", "a timer fired");
        return e;
    }

    @Test
    void aWorkspaceLimitIsToldAndHoldsNoOne() throws Exception {
        Minds m = minds();
        m.open(opening("judge", Set.of(), List.of()));
        m.open(opening("other", Set.of(), List.of()));
        assertThrows(RpcException.class, () -> m.host().limit("sandbox", null, "x"));
        m.host().limit("workspace", null, "bwrap cannot start: unprivileged user namespaces are off; ask the admin for an AppArmor profile");
        assertTrue(m.host().workspaceLimit().startsWith("bwrap cannot start"), "/almighty minds shows it");
        m.host().limit("workspace", "judge", "over its 2 GiB disk cap");
        JsonObject described = named(m.list(n -> true, n -> false), "judge");
        assertEquals("over its 2 GiB disk cap", described.get("workspace_limit").getAsString());
        long told = streams.stream("system", 0).stream()
                .filter(x -> x.get("type").getAsString().equals("limit") && x.get("reason").getAsString().equals("workspace")).count();
        assertEquals(2, told, "on system as every limit");
        String ticket = Tickets.newId();
        tickets.mint(ticket, alex, "Alex", "gm", 1, true);
        m.line("judge", alex, "Alex", 1, ticket, "hi", null, null);
        assertFalse(kind(m, "line").isEmpty(), "lines still flow: the mind keeps the bridge");
        Host.Waiting w = m.host().waiting(alex);
        assertEquals(0, w.position(), "nobody waits in line behind it");
        m.host().minds();
        assertTrue(m.host().workspaceLimit() != null, "a bridge gap or restart does not hide it while minds still run unboxed");
        m.host().limit("workspace", null, "");
        assertNull(m.host().workspaceLimit(), "an empty detail: the box works again");
        assertEquals("over its 2 GiB disk cap", named(m.list(n -> true, n -> false), "judge").get("workspace_limit").getAsString(),
                "a mind's own stays");
        m.host().limit("workspace", "other", "no room");
        assertTrue(m.close("other", "done"));
        m.open(opening("other", Set.of(), List.of()));
        assertNull(named(m.list(n -> true, n -> false), "other").get("workspace_limit"), "a mind's own ends when it closes");
        long cleared = streams.stream("system", 0).stream().filter(x -> x.has("cleared")).count();
        assertEquals(1, cleared, "the clearing is told once");
    }
}
