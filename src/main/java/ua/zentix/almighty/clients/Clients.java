package ua.zentix.almighty.clients;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.Api;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.DocumentStore;
import ua.zentix.almighty.documents.FileAccess;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.feed.FeedListeners;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.platform.PlainText;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Node;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.rules.Declarative.Creator;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.ui.Allowance;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.function.Predicate;

/**
 * The programs the game master keeps on players' clients ({@code file} on {@code client/<name>}) and the ones it runs there
 * once ({@code script {on}}). A program is a document of the world ({@link Program}), so it has history, a call's change
 * points at it and it is there after a restart. One step, {@link #sync}, brings a client from what it was sent to what it
 * should run now; a write, an undo, a pause, a lost right and a join all end in it.
 *
 * <p>A client is never believed: an event, a state or a result counts only from the player it was asked of, for what the
 * server has running there, in a bounded size and number ({@link Allowance}), and its words are the player's
 * ({@code untrusted}). All of it on the server thread.
 */
public final class Clients implements UiChannel.Programs {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    /**
     * Programs kept, and those for one player's client: the ones made for that player alone and all the others are counted apart, so
     * nobody's own keep a program for everyone away. Together they leave the client part, which runs 16, room for those run once.
     */
    static final int MAX_PROGRAMS = 256, MAX_PER_CLIENT = 6;
    /** Characters of programs sent in one tick (one goes whole whatever its size); the rest follow in the next ones. */
    static final int MAX_PER_TICK = 2 << 20;
    /** Characters of one event's, state's or result's JSON. */
    static final int MAX_EVENT = 32 << 10;
    /** Events of one client. */
    static final int EVENTS_PER_SECOND = 20, EVENTS_BURST = 60;
    static final int MAX_REASON = 1000;
    /** Programs run once that one client may still owe an answer to. */
    static final int MAX_RUNS = 4;
    /** How long a write waits for its clients to say that the program runs, and a run for its answer (the client ends one after 30 s). The first page after a join takes a slow client some 5 s. */
    static final int START_S = 8, RUN_S = 35;

    /** Whose call or rule acts: who it is, and what it may ({@code require} refuses). */
    interface Who {
        Creator me();

        void require(Node node, String why) throws RpcException;

        default boolean holds(Node node) {
            try {
                require(node, "");
                return true;
            } catch (RpcException e) {
                return false;
            }
        }
    }

    private enum State { SENT, RUNNING, ENDED }

    /** What one client was sent of one program. */
    private static final class Sent {
        /** Of this one sending: a late word about an earlier one is not about it. */
        final long rev;
        /** The program's start that was sent ({@link Live#start}). */
        final long start;
        /** Whose program it is, for what it may be told ({@link #listeners}). */
        final Creator maker;
        JsonObject data;
        State state = State.SENT;
        /** Why it ended; and what its maker should know while it runs. */
        String reason, note;
        /** What its player has of its page, as their client says, or null. */
        JsonObject page;

        Sent(long rev, long start, Creator maker, JsonObject data) {
            this.rev = rev;
            this.start = start;
            this.maker = maker;
            this.data = data;
        }
    }

    private static final class Live {
        Program program;
        /** Counts its starts: another one replaces what runs. */
        long start;
        /** Why it is on no client now, or null. */
        String off;

        Live(Program program, long start) {
            this.program = program;
            this.start = start;
        }
    }

    private record Run(UUID player, Creator maker, CompletableFuture<JsonObject> answer) {}

    private record Starting(String name, long start, CompletableFuture<Void> done) {}

    private final GmServer gm;
    private final DocumentStore store;
    private final Map<String, Live> live = new TreeMap<>();
    /** The players whose client said it runs programs, with what each was sent. */
    private final Map<UUID, Map<String, Sent>> clients = new HashMap<>();
    private final Map<UUID, Allowance> rates = new HashMap<>();
    private final Map<Long, Run> runs = new HashMap<>();
    private final List<Starting> starting = new ArrayList<>();
    private final MediaParts media;
    private final MediaPuts puts;
    private long revs, starts, ids;
    /** The program being written: its document need not be read again. */
    private Program writing;
    /** Some client was not sent all of its programs yet ({@link #MAX_PER_TICK}). */
    private boolean more;
    /** The program a write starts again though its code may be the same. */
    private String again;

    public Clients(GmServer gm, Path worldAlmighty) {
        this.gm = gm;
        this.store = DocumentStore.at(worldAlmighty);
        this.media = new MediaParts(gm);
        this.puts = new MediaPuts(gm);
        try {
            // Removed ones too: an undo after a restart puts them back through this reloader.
            List<String> docs = new ArrayList<>(store.removed(Program.DIR));
            Path dir = worldAlmighty.resolve(Program.DIR);
            if (Files.isDirectory(dir)) try (var files = Files.list(dir)) {
                files.filter(Files::isRegularFile).forEach(f -> docs.add(Program.DIR + f.getFileName()));
            }
            for (String doc : docs) {
                String name = doc.substring(Program.DIR.length()).replaceFirst("\\.json$", "");
                if (!Program.NAME.matcher(name).matches() || !doc.equals(Program.doc(name))) continue;
                declare(name);
                String why = follow(name);
                if (why != null) LOG.warn("Almighty: client program {} is not read: {}", name, why);
            }
        } catch (IOException e) {
            LOG.warn("Almighty: client programs are not read: {}", e.toString());
        }
    }

    private void declare(String name) {
        String doc = Program.doc(name);
        store.register(doc, text -> writing != null && writing.name().equals(name) ? null : Program.invalid(name, text), () -> {
            if (!gm.server().isSameThread()) {
                gm.server().execute(() -> follow(name));
                return null;
            }
            return follow(name);
        }, true);
    }

    /** What runs follows the document: a write, an undo, a change's revert. */
    private String follow(String name) {
        try {
            String text = store.read(Program.doc(name));
            if (text.isBlank()) live.remove(name);
            else {
                Program p = writing != null && writing.name().equals(name) ? writing : Program.parse(name, text);
                Live l = live.get(name);
                // Back from before a stop: into a scope that the next stop reaches.
                String scope = p.maker().scope();
                if (scope != null && (l == null || gm.scopes().isStopped(scope))) {
                    String now = gm.scopes().back(scope, p.maker().player());
                    if (!now.equals(scope)) p = p.by(p.maker().in(now));
                }
                if (l == null) live.put(name, l = new Live(p, ++starts));
                else if (name.equals(again) || !l.program.code().equals(p.code()) || !sameMaker(l.program.maker(), p.maker())) l.start = ++starts;
                l.program = p;
                l.off = off(l);
            }
        } catch (IOException | IllegalArgumentException e) {
            return e.getMessage();
        }
        sync();
        return null;
    }

    /** Whose words a program carries: under another maker it is another program, and what the client kept for the first is decided anew ({@link #listeners}). */
    private static boolean sameMaker(Creator a, Creator b) {
        return java.util.Objects.equals(a.agent(), b.agent()) && java.util.Objects.equals(a.player(), b.player()) && java.util.Objects.equals(a.mind(), b.mind());
    }

    // ---- what a client should run --------------------------------------------------------------------------------------

    private static final String OFF = "programs on clients are switched off on this server (clients.enabled in config/almighty-common.toml, the owner's)";

    /** Why a program is on no client now (switched off by the owner, paused, or its maker may no longer), or null. */
    private String off(Live l) {
        if (!ua.zentix.almighty.GmConfig.CLIENTS_ENABLED.get()) return OFF;
        Creator by = l.program.maker();
        if (by.scope() != null && gm.scopes().isStopped(by.scope())) return "its scope " + by.scope() + " was stopped: write it again to run it";
        if (by.scope() != null && gm.scopes().paused(by.scope())) return "paused with its scope " + by.scope();
        if (by.agent() == null) return null;
        if (gm.pause().paused(by.agent())) return "paused by the owner";
        // Away, and the permission plugin has not answered for them yet: as it was (#693).
        if (by.player() != null && !Nodes.known(by.player())) return OFF.equals(l.off) ? null : l.off;
        Node node = l.program.makersOwn() ? Node.CLIENT_SELF : Node.CLIENT;
        return gm.gate().holds(by.agent(), by.player(), node, by.mind()) ? null : by.describe() + " may no longer " + node.description();
    }

    /** Every tick: what did not fit into the last one goes on. */
    public void tick() {
        if (more) sync();
        media.tick();
        puts.tick();
    }

    /**
     * The file under {@code media/} is another now (null: any may be); {@code meta}: whom it is for. Every client hears that one is,
     * also one that runs nothing just now and keeps what it was given; which, only a client that would get it.
     */
    public void mediaChanged(String path, FileAccess.Meta meta) {
        for (ServerPlayer p : Logins.players(gm.server())) {
            if (clients.containsKey(p.getUUID())) UiChannel.send(p, Wire.mediaChanged(path != null && FileTree.serves(meta, listeners(p)) ? path : null));
        }
    }

    /** Whoever a file on this client is told to: its player, and the maker of every program there, which could pass it on. */
    private List<FileAccess.Who> listeners(ServerPlayer p) {
        List<FileAccess.Who> out = new ArrayList<>();
        out.add(new FileAccess.Who(false, null, null, Mc.name(p.getGameProfile()), Nodes.role(p.getUUID()) == ua.zentix.almighty.policy.Role.OWNER, p.getUUID(), false));
        clients.getOrDefault(p.getUUID(), Map.of()).forEach((name, s) -> {
            if (s.state != State.ENDED) out.add(who(s.maker));
        });
        for (Run r : runs.values()) if (r.player().equals(p.getUUID())) out.add(who(r.maker()));
        return out;
    }

    private FileAccess.Who who(Creator maker) {
        return gm.asker().of(maker, maker.agent() == null || gm.gate().role(maker.agent(), maker.player(), maker.mind()) == ua.zentix.almighty.policy.Role.OWNER);
    }

    /** Once a second: a pause, a resume or a changed right takes programs off the clients or puts them on again. */
    public void recheck() {
        // One that is running now ends on its client by itself; what it answers is no longer taken.
        if (!ua.zentix.almighty.GmConfig.CLIENTS_ENABLED.get()) for (Run r : List.copyOf(runs.values())) r.answer().complete(error(OFF));
        boolean changed = false;
        for (Live l : live.values()) {
            String now = off(l);
            changed |= (now == null) != (l.off == null);
            l.off = now;
        }
        if (changed) sync();
    }

    private void sync() {
        Sending s = new Sending();
        for (ServerPlayer p : Logins.players(gm.server())) sync(p, s);
        more = s.full;
        started();
    }

    /** What one tick sends: each program's message made once, up to {@link #MAX_PER_TICK} characters of them. */
    private static final class Sending {
        final Map<String, String> bodies = new HashMap<>();
        long chars;
        boolean full;
    }

    /** Brings one client to what it should run: what is not for it stops, another start replaces, changed data goes as a patch. */
    private void sync(ServerPlayer p, Sending out) {
        Map<String, Sent> sent = clients.get(p.getUUID());
        if (sent == null) return;
        for (String name : List.copyOf(sent.keySet())) {
            if (wanted(name, p.getUUID()) != null) continue;
            sent.remove(name);
            UiChannel.send(p, Wire.stop(name));
        }
        for (String name : live.keySet()) {
            Live l = wanted(name, p.getUUID());
            if (l == null) continue;
            Sent s = sent.get(name);
            if (s == null || s.start != l.start) {
                if (out.chars >= MAX_PER_TICK) {
                    out.full = true;
                    continue;
                }
                String body = out.bodies.computeIfAbsent(name, k -> Wire.body(l.program));
                Sent now = new Sent(++revs, l.start, l.program.maker(), l.program.data());
                if (UiChannel.send(p, Wire.put(body, now.rev))) {
                    out.chars += body.length();
                    sent.put(name, now);
                }
            } else if (s.state != State.ENDED) {
                JsonObject patch = MergePatch.between(s.data, l.program.data());
                if (!patch.isEmpty() && UiChannel.send(p, Wire.data(name, patch))) s.data = l.program.data();
            }
        }
    }

    private Live wanted(String name, UUID player) {
        Live l = live.get(name);
        return l != null && l.off == null && l.program.runsFor(player) ? l : null;
    }

    // ---- the clients ---------------------------------------------------------------------------------------------------

    /** A client that runs programs is here, and it runs none yet. Once in a connection: a repeated hello is sent nothing again. */
    @Override
    public void ready(ServerPlayer p) {
        if (clients.putIfAbsent(p.getUUID(), new HashMap<>()) == null) sync();
    }

    public void left(ServerPlayer p) {
        forget(p.getUUID(), "the player left");
        rates.remove(p.getUUID());
        media.left(p.getUUID());
        puts.left(p.getUUID());
        started();
    }

    private void forget(UUID player, String why) {
        clients.remove(player);
        for (Run r : List.copyOf(runs.values())) if (r.player().equals(player)) r.answer().complete(error(why));
    }

    /** A client's message about a program. Anything the server did not ask of this client is dropped. */
    @Override
    public void receive(ServerPlayer p, UiProtocol.Message m) {
        Map<String, Sent> sent = clients.get(p.getUUID());
        if (sent == null) return;
        if (m.type().equals(UiProtocol.MEDIA_GET)) {
            // For a program's sake, never for a client that runs none.
            List<FileAccess.Who> all = listeners(p);
            if (all.size() > 1) media.ask(p, all, m);
            return;
        }
        if (m.type().equals(UiProtocol.MEDIA_DATA)) {
            puts.data(p, m);
            return;
        }
        if (m.type().equals(UiProtocol.MEDIA_PUT) && m.body().has("run")) {
            long id = (long) m.number("run", -1);
            Run r = runs.get(id);
            if (r != null && r.player().equals(p.getUUID())) puts.offer(p, m, null, r.maker(), () -> runs.get(id) == r);
            return;
        }
        if (m.type().equals(UiProtocol.PROGRAM_RESULT)) {
            Run r = runs.get((long) m.number("id", -1));
            if (r == null || !r.player().equals(p.getUUID())) return;
            r.answer().complete(answer(m));
            return;
        }
        String name = m.string("name");
        Sent s = name == null ? null : sent.get(name);
        Live l = s == null ? null : wanted(name, p.getUUID());
        if (l == null || s.state == State.ENDED) return;
        if (m.type().equals(UiProtocol.MEDIA_PUT)) {
            if (m.number("rev", -1) == s.rev) puts.offer(p, m, name, s.maker, () -> s.state != State.ENDED && clients.getOrDefault(p.getUUID(), Map.of()).get(name) == s);
            return;
        }
        if (m.type().equals(UiProtocol.PROGRAM_STATE)) {
            if (m.number("rev", -1) != s.rev) return;
            boolean ended = UiProtocol.STATE_ENDED.equals(m.string("state"));
            if (!ended && !UiProtocol.STATE_RUNNING.equals(m.string("state"))) return;
            String note = ended || m.string("note") == null ? null : PlainText.clip(m.string("note"), MAX_REASON);
            JsonObject page = PageSeen.read(m.object("page"));
            boolean again = !ended && s.state == State.RUNNING, noted = !java.util.Objects.equals(note, s.note);
            s.note = note;
            if (page != null) s.page = PageSeen.with(s.page, page);
            // Once running, only something new is an event, at an event's rate; the client says it once, so it is kept above in any case.
            if (again && (page == null && !noted || !rate(p).take(1))) return;
            s.state = ended ? State.ENDED : State.RUNNING;
            s.reason = ended && m.string("reason") != null ? PlainText.clip(m.string("reason"), MAX_REASON) : null;
            JsonObject e = new JsonObject();
            if (s.reason != null) e.addProperty("reason", s.reason);
            if (note != null) e.addProperty("note", note);
            if (!ended && page != null) e.add("page", page.deepCopy());
            append(p, l, ended ? "ended" : again && !noted ? "page" : "running", e, "reason", "note", "page");
            started();
        } else if (m.type().equals(UiProtocol.PROGRAM_EVENT)) {
            Allowance rate = rate(p);
            JsonElement value = m.body().get("event");
            if (value == null) return;
            String log = value instanceof JsonObject o && o.size() == 1 ? JsonFields.string(o, "log") : null;
            if (log != null) value = new com.google.gson.JsonPrimitive(log);
            if (Program.deeper(value, Program.MAX_DEPTH) || value.toString().length() > MAX_EVENT) {
                rate.drop();
                return;
            }
            if (!rate.take(1)) return;
            JsonObject e = new JsonObject();
            String field = log != null ? "text" : "event";
            e.add(field, value);
            int dropped = rate.dropped() + UiChannel.droppedEvents(p);
            if (dropped > 0) e.addProperty("dropped", dropped);
            append(p, l, log != null ? "log" : "event", e, field);
        }
    }

    private Allowance rate(ServerPlayer p) {
        return rates.computeIfAbsent(p.getUUID(), k -> new Allowance(EVENTS_PER_SECOND, EVENTS_BURST, System::nanoTime));
    }

    /** On the program's stream: from which player, whose program ({@code by}, for who may read it), their words marked. */
    private void append(ServerPlayer p, Live l, String type, JsonObject fields, String... words) {
        JsonObject e = FeedListeners.who(p);
        e.addProperty("type", type);
        e.addProperty("by", by(l.program.maker()));
        for (var f : fields.entrySet()) e.add(f.getKey(), f.getValue());
        String[] said = java.util.Arrays.stream(words).filter(fields::has).toArray(String[]::new);
        if (said.length > 0) e.add("untrusted", Inbox.untrusted(said));
        gm.streams().append("client/" + l.program.name(), Streams.Source.player(Mc.name(p.getGameProfile())), e);
    }

    private static String by(Creator maker) {
        return maker.mind() != null ? "mind:" + maker.mind() : "agent:" + (maker.agent() == null ? ua.zentix.almighty.bridge.Agents.RESERVED : maker.agent());
    }

    /** Whether a rule of {@code reader} hears what this program reports: its maker's own rules, and those of whoever it is about ({@code uuid}). */
    public boolean hears(Creator reader, String name, String uuid) {
        if (reader.player() != null && reader.player().toString().equals(uuid)) return true;
        Live l = live.get(name);
        return l != null && Api.sameCreator(l.program.maker(), reader, reader.mind());
    }

    // ---- once ----------------------------------------------------------------------------------------------------------

    /** Runs {@code code} once on this player's client: {@code {value}} or {@code {error}}, within {@code wait} seconds (at most {@link #RUN_S}). */
    CompletableFuture<JsonObject> run(ServerPlayer p, Creator maker, String code, int wait) throws RpcException {
        if (!ua.zentix.almighty.GmConfig.CLIENTS_ENABLED.get()) throw new RpcException(403, "policy", "Not run: " + OFF);
        String name = Mc.name(p.getGameProfile());
        if (!clients.containsKey(p.getUUID())) return CompletableFuture.completedFuture(error(name + " plays without the client part (Almighty is not installed on their client, or is older), so nothing runs there"));
        if (runs.values().stream().filter(r -> r.player().equals(p.getUUID())).count() >= MAX_RUNS) {
            throw new RpcException(429, "limit", name + "'s client still works on " + MAX_RUNS + " programs run once: wait for their answers");
        }
        long id = ++ids;
        CompletableFuture<JsonObject> answer = new CompletableFuture<>();
        runs.put(id, new Run(p.getUUID(), maker, answer));
        if (!UiChannel.send(p, Wire.run(id, code))) answer.complete(error(name + "'s client cannot be reached"));
        return answer.completeOnTimeout(error("no answer from " + name + "'s client in " + wait + " s"), wait, java.util.concurrent.TimeUnit.SECONDS)
                .whenComplete((v, e) -> {
                    if (gm.server().isSameThread()) runs.remove(id);
                    else gm.server().execute(() -> runs.remove(id));
                });
    }

    private static JsonObject answer(UiProtocol.Message m) {
        JsonObject out = new JsonObject();
        // What console.log said, beside either.
        String log = String.join("\n", JsonFields.strings(m.body().get("log")));
        if (m.body().has("error")) out = error(PlainText.clip(String.valueOf(m.string("error")), MAX_REASON));
        if (!log.isEmpty()) out.addProperty("log", PlainText.clip(log, MAX_EVENT));
        if (out.has("error")) return out;
        JsonElement value = m.body().has("value") ? m.body().get("value") : com.google.gson.JsonNull.INSTANCE;
        if (Program.deeper(value, Program.MAX_DEPTH)) return error("the value is nested deeper than " + Program.MAX_DEPTH + " levels");
        if (value.toString().length() > MAX_EVENT) return error("the value is longer than " + MAX_EVENT + " characters: return less of it, or hand it up as a file, return await media.put('media/<name>', value), and read that");
        out.add("value", value);
        return out;
    }

    private static JsonObject error(String why) {
        JsonObject o = new JsonObject();
        o.addProperty("error", why);
        return o;
    }

    // ---- file on client/<name> -----------------------------------------------------------------------------------------

    /**
     * Writes program {@code name}. {@code code} starts it again (its data stays unless given); {@code data} alone is merged
     * into its live data; {@code players} null: as it was, a new one's requester. The future ends when every client it was
     * sent to has answered.
     */
    CompletableFuture<Void> write(Who who, String name, List<Program.Person> players, boolean all, String code, JsonObject data) throws RpcException {
        Live had = named(name);
        Program was = had == null ? null : had.program;
        Creator me = who.me();
        if (was != null) own(who, was);
        if (was == null) {
            // A name keeps its earlier versions: they are its last maker's, and so is the name.
            Program before = last(name);
            if (before != null) own(who, before);
        }
        if (was == null && code == null) throw RpcException.notFound("No program client/" + name + ": a new one needs code");
        if (code != null && code.length() > Program.MAX_CODE) throw RpcException.badRequest("code: at most " + Program.MAX_CODE / 1024 + " KB; a picture or other large data goes by name: write it as a file under media/ (note client_programs)");
        List<Program.Person> to = all ? null : players != null ? players : was != null ? was.players() : null;
        if (!all && players == null && was == null) {
            if (me.player() == null) throw RpcException.badRequest("players: \"all\" or names (without a request there is no one asking)");
            to = List.of(new Program.Person(me.player(), me.name()));
        }
        if (Program.deeper(data, Program.MAX_DEPTH)) throw RpcException.badRequest("data: nested deeper than " + Program.MAX_DEPTH + " levels");
        JsonObject now = data == null ? was == null ? new JsonObject() : was.data()
                : MergePatch.apply(code != null || was == null ? new JsonObject() : was.data(), data);
        if (now.toString().length() > Program.MAX_DATA) throw RpcException.badRequest("data: at most " + Program.MAX_DATA / 1024 + " KB together; larger goes by name: write it as a file under media/ (note client_programs)");
        // Data alone leaves the program its maker's; new code or new players make it the writer's.
        Program next = new Program(name, to, code != null ? code : was.code(), now, was != null && code == null && !all && players == null ? was.maker() : me);
        allowed(who, next);
        String text = next.text();
        // The document holds more than the message does.
        if (text.length() > UiProtocol.MAX_TO_CLIENT) throw RpcException.badRequest("code and data together are too long for a client's message: say less of them");
        if (was == null || !java.util.Objects.equals(was.players(), to)) room(next);
        again = code != null ? name : null;
        writing = next;
        try {
            if (!put(name, text) && code != null) follow(name);
        } finally {
            again = null;
            writing = null;
        }
        Live l = live.get(name);
        CompletableFuture<Void> done = new CompletableFuture<>();
        starting.add(new Starting(name, l == null ? 0 : l.start, done));
        started();
        return done;
    }

    /** Refuses {@code who} the data of program {@code name}, as their own write of it would be ({@link #write}). */
    void mayWrite(Who who, String name) throws RpcException {
        Program p = there(name).program;
        own(who, p);
        allowed(who, p);
    }

    /** Whether there is room for {@code next} on the server and on each client it is for ({@link #MAX_PER_CLIENT}). */
    private void room(Program next) throws RpcException {
        List<Program> others = live.values().stream().map(l -> l.program).filter(p -> !p.name().equals(next.name()) && p.makersOwn() == next.makersOwn()).toList();
        if (others.size() >= MAX_PROGRAMS) throw new RpcException(429, "limit", MAX_PROGRAMS + " client programs are kept already: remove some (file {action: \"list\", path: \"client\"})");
        long most = others.stream().filter(p -> p.players() == null).count();
        Set<UUID> whose = new HashSet<>();
        for (Program p : next.players() == null ? others : List.of(next)) if (p.players() != null) p.players().forEach(x -> whose.add(x.id()));
        for (UUID id : whose) most = Math.max(most, others.stream().filter(p -> p.runsFor(id)).count());
        if (most >= MAX_PER_CLIENT) throw new RpcException(429, "limit", "A client is kept at most " + MAX_PER_CLIENT + " programs" + (next.makersOwn() ? " of its own" : "")
                + ": remove one, or put more into one program");
    }

    private void own(Who who, Program p) throws RpcException {
        if (!Api.sameCreator(p.maker(), who.me(), who.me().mind())) who.require(Node.UNDO_ANY, "client/" + p.name() + " was made for someone else (another name is free)");
    }

    /** Other players' clients are {@code almighty.client}; the asking player's own, {@code almighty.client.self}. */
    private static void allowed(Who who, Program p) throws RpcException {
        UUID me = who.me().player();
        boolean own = me != null && p.players() != null && p.players().stream().allMatch(x -> x.id().equals(me));
        who.require(own ? Node.CLIENT_SELF : Node.CLIENT, own ? "a program on the player's own client" : "a program on other players' clients");
    }

    private boolean put(String name, String text) throws RpcException {
        declare(name);
        try {
            DocumentStore.Result r = store.write(Program.doc(name), text);
            if (r.reload() != null) throw new RpcException(500, "reload", r.reload());
            return r.changed();
        } catch (DocumentStore.Invalid e) {
            throw RpcException.badRequest(e.getMessage());
        } catch (DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        } catch (IOException e) {
            throw new RpcException(500, "io", "client/" + name + " could not be written: " + e.getMessage());
        }
    }

    private Live named(String name) throws RpcException {
        if (!Program.NAME.matcher(name).matches()) throw RpcException.badRequest("client/<name>: 1 to 40 of a-z, 0-9, - and _");
        return live.get(name);
    }

    private Live there(String name) throws RpcException {
        Live l = named(name);
        if (l == null) throw RpcException.notFound("No program client/" + name + " (file {action: \"list\", path: \"client\"} shows them)");
        return l;
    }

    /** Ends the program; {@code forever}: with its history (purge). */
    JsonObject remove(Who who, String name, boolean forever) throws RpcException {
        Program was = named(name) != null || !forever ? there(name).program : last(name);
        if (was == null) throw RpcException.notFound("Nothing is kept of client/" + name);
        own(who, was);
        if (forever) {
            // Its history may hold a version somebody else made.
            Program before = last(name);
            if (before != null) own(who, before);
        }
        if (live.containsKey(name)) put(name, "");
        if (forever) {
            try {
                store.purge(Program.doc(name));
            } catch (IOException e) {
                throw new RpcException(500, "io", e.getMessage());
            }
        }
        JsonObject out = new JsonObject();
        out.addProperty("name", name);
        out.addProperty(forever ? "purged" : "removed", true);
        return out;
    }

    /** Puts the program back as it was before its last change (a removed one runs again). */
    CompletableFuture<Void> undo(Who who, String name) throws RpcException {
        Live now = named(name);
        Program back = last(name);
        if (now != null) own(who, now.program);
        if (back != null) {
            own(who, back);
            allowed(who, back);
            room(back);
        }
        declare(name);
        try {
            DocumentStore.Result r = store.undo(Program.doc(name));
            if (r == null) throw RpcException.notFound("No earlier client/" + name + " to go back to");
            if (r.reload() != null) throw new RpcException(500, "reload", r.reload());
        } catch (DocumentStore.Invalid e) {
            throw RpcException.badRequest(e.getMessage());
        } catch (DocumentStore.Conflict e) {
            throw RpcException.conflict(e.getMessage());
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        }
        Live l = live.get(name);
        CompletableFuture<Void> done = new CompletableFuture<>();
        starting.add(new Starting(name, l == null ? 0 : l.start, done));
        started();
        return done;
    }

    /** The program as its newest kept earlier text has it, or null. */
    private Program last(String name) throws RpcException {
        try {
            List<Path> h = store.history(Program.doc(name));
            String text = h.isEmpty() ? null : store.text(Program.doc(name), h.getLast());
            return text == null || text.isBlank() ? null : Program.parse(name, text);
        } catch (IOException | IllegalArgumentException e) {
            throw new RpcException(500, "io", "client/" + name + ": " + e.getMessage());
        }
    }

    JsonElement history(Who who, String name) throws RpcException {
        Live now = named(name);
        Program p = now != null ? now.program : last(name);
        if (p != null) readable(who, p);
        try {
            return ua.zentix.almighty.documents.FileTree.history(store, Program.doc(name), Program.DIR + name, store.history(Program.doc(name)));
        } catch (IOException e) {
            throw new RpcException(500, "io", e.getMessage());
        }
    }

    private static void readable(Who who, Program p) throws RpcException {
        if (!Api.sameCreator(p.maker(), who.me(), who.me().mind())) who.require(Node.CLIENT, "client/" + p.name() + " was made for someone else");
    }

    JsonObject read(Who who, String name) throws RpcException {
        Program p = there(name).program;
        readable(who, p);
        JsonObject out = report(name);
        out.addProperty("code", p.code());
        out.add("data", p.data().deepCopy());
        return out;
    }

    /** The caller's programs and those on the asking player's own client; every one for whoever holds {@code almighty.client}. */
    JsonObject list(Who who) {
        boolean every = who.holds(Node.CLIENT);
        UUID me = who.me().player();
        JsonArray out = new JsonArray();
        for (Live l : live.values()) {
            // What runs on the asking player's client is theirs to know; what the other players' clients said is not.
            if (every || Api.sameCreator(l.program.maker(), who.me(), who.me().mind())) out.add(report(l.program.name(), null));
            else if (me != null && l.program.runsFor(me)) out.add(report(l.program.name(), me));
        }
        JsonObject o = new JsonObject();
        o.add("programs", out);
        return o;
    }

    /** Who runs a program now, on whom it failed and why, who has no client part. */
    JsonObject report(String name) {
        return report(name, null);
    }

    /** {@code only}: of this player alone, null for all. */
    private JsonObject report(String name, UUID only) {
        JsonObject out = new JsonObject();
        out.addProperty("name", name);
        JsonArray running = new JsonArray(), failed = new JsonArray(), without = new JsonArray(), pages = new JsonArray(), hidden = new JsonArray(), notes = new JsonArray();
        Live l = live.get(name);
        if (l != null) {
            if (only == null) out.add("players", l.program.playersJson());
            out.addProperty("made_by", l.program.maker().describe());
            if (only == null && l.program.maker().scope() != null) out.addProperty("scope", l.program.maker().scope());
            if (l.off != null) out.addProperty("held", l.off);
            Map<UUID, String> here = new LinkedHashMap<>();
            for (ServerPlayer p : Logins.players(gm.server())) {
                if (gm.bots().of(p) == null && (only == null || only.equals(p.getUUID())) && l.program.runsFor(p.getUUID())) here.put(p.getUUID(), Mc.name(p.getGameProfile()));
            }
            here.forEach((id, player) -> {
                Map<String, Sent> sent = clients.get(id);
                Sent s = sent == null ? null : sent.get(name);
                if (sent == null) without.add(player);
                else if (s != null && s.state == State.RUNNING) {
                    running.add(player);
                    if (s.note != null) notes.add(about(player, "note", s.note));
                    if (PageSeen.wrong(s.page) instanceof String wrong) pages.add(about(player, "reason", wrong));
                    if (PageSeen.hidden(s.page)) hidden.add(player);
                }
                else if (l.off == null) failed.add(about(player, "reason", s == null ? "it could not be sent" : s.state == State.SENT ? "no answer from the client yet"
                        : s.reason != null ? s.reason : "it ended"));
            });
            if (only == null && l.program.players() != null) for (Program.Person p : l.program.players()) {
                if (!here.containsKey(p.id())) failed.add(about(p.name(), "reason", "not online: it starts when they join"));
            }
        }
        out.add("running", running);
        if (!notes.isEmpty()) out.add("notes", notes);
        out.add("failed", failed);
        out.add("without", without);
        // Only what a player lacks: a page that is seen is no news.
        if (!hidden.isEmpty()) out.add("hidden", hidden);
        if (!pages.isEmpty()) out.add("not_shown", pages);
        String[] said = java.util.stream.Stream.of("notes", "not_shown").filter(out::has).toArray(String[]::new);
        if (said.length > 0) out.add("untrusted", Inbox.untrusted(said));
        return out;
    }

    private static JsonObject about(String player, String field, String text) {
        JsonObject o = new JsonObject();
        o.addProperty("player", player);
        o.addProperty(field, text);
        return o;
    }

    /** Ends the wait of the writes whose every client has answered (or whose program is another by now). */
    private void started() {
        for (Starting w : List.copyOf(starting)) {
            Live l = live.get(w.name());
            if (!w.done().isDone() && l != null && l.off == null && l.start == w.start() && waited(l)) continue;
            starting.remove(w);
            w.done().complete(null);
        }
    }

    /** Whether some client is still to be sent this start of the program, or to say what became of it. */
    private boolean waited(Live l) {
        for (ServerPlayer p : Logins.players(gm.server())) {
            Map<String, Sent> sent = clients.get(p.getUUID());
            if (sent == null || !l.program.runsFor(p.getUUID()) || !UiChannel.runsPrograms(p)) continue;
            Sent s = sent.get(l.program.name());
            if (s == null || s.start != l.start || s.state == State.SENT) return true;
        }
        return false;
    }

    // ---- scopes --------------------------------------------------------------------------------------------------------

    public Map<String, String> scoped() {
        Map<String, String> out = new LinkedHashMap<>();
        for (Live l : live.values()) if (l.program.maker().scope() != null) out.put(l.program.name(), l.program.maker().scope());
        return out;
    }

    /** A stop: the programs of these scopes end in this tick. As a stopped rule's end, it is no change to undo. */
    public List<String> removeIn(Predicate<String> in) {
        List<String> out = new ArrayList<>();
        for (Live l : List.copyOf(live.values())) {
            if (l.program.maker().scope() == null || !in.test(l.program.maker().scope())) continue;
            String name = l.program.name();
            DocumentStore.unrecorded(() -> {
                try {
                    put(name, "");
                } catch (RpcException e) {
                    // Whatever the disk says, it stops now.
                    LOG.warn("Almighty: client program {} stopped, its document not removed: {}", name, e.getMessage());
                    live.remove(name);
                    sync();
                }
            });
            out.add(name);
        }
        return out;
    }

    /** The server stops: nobody waits any longer. */
    public void stop() {
        for (Run r : List.copyOf(runs.values())) r.answer().complete(error("the server stopped"));
        for (Starting w : List.copyOf(starting)) w.done().complete(null);
    }
}
