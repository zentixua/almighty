package ua.zentix.almighty.clients;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.bridge.Agent;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.documents.Media;
import ua.zentix.almighty.platform.JsonFields;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Gate;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.rules.Declarative.Creator;
import ua.zentix.almighty.rules.RuleChanges;
import ua.zentix.almighty.ui.Allowance;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Base64;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.function.BooleanSupplier;

/**
 * Files that programs on clients hand up ({@code media.put}), the other way of {@link MediaParts}: a client says that it has
 * one, the server asks for its parts one after the other and writes the whole as the program's maker, by the same call an
 * agent makes ({@code file {action: "write"}}): its rights, its change, its history. So the server alone decides how much
 * comes: a part nobody asked for is dropped unread ({@code ui/Incoming}), and of all the files on offer only
 * {@link #MAX_OPEN} are held in memory. Server thread; the file is written off it.
 */
final class MediaPuts {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    /** Files on their way at once, of all clients together, one of a client: what they hold of memory, and the parts one tick reads. */
    static final int MAX_OPEN = 8;
    /** Files one client offers that wait for their turn. */
    static final int MAX_OFFERS = 16;
    /** Files of one client: at once, and a second. */
    static final int BURST = 20, PER_SECOND = 1;
    /** How long a client may be silent about a part, and the slowest line that a file still comes over whole (256 Kbit/s): nobody holds a place for ever. */
    static final long SILENT_MS = 15_000, SLOWEST = 32 << 10;
    private static final int MAX_READERS = 64;

    private final class Put {
        final UUID player;
        final double id;
        final String path, program;
        final int size;
        final JsonArray readers;
        final Creator maker;
        final BooleanSupplier runs;
        final ByteArrayOutputStream data = new ByteArrayOutputStream();
        /** On its way since; when its last part was asked for; and whether that is still to come. */
        long since, asked;
        boolean open, waits, landing;

        Put(UUID player, double id, String path, String program, int size, JsonArray readers, Creator maker, BooleanSupplier runs) {
            this.player = player;
            this.id = id;
            this.path = path;
            this.program = program;
            this.size = size;
            this.readers = readers;
            this.maker = maker;
            this.runs = runs;
        }
    }

    private final GmServer gm;
    private final List<Put> puts = new ArrayList<>();
    private final Map<UUID, Allowance> rates = new HashMap<>();

    MediaPuts(GmServer gm) {
        this.gm = gm;
    }

    /** A program of {@code maker}'s ({@code program}: its name, null for one run once) offers a file, for as long as it {@code runs}. */
    void offer(ServerPlayer p, UiProtocol.Message m, String program, Creator maker, BooleanSupplier runs) {
        String path = m.string("path");
        double id = m.number("id", -1), size = m.number("size", -1);
        if (path == null || path.length() > MediaParts.MAX_PATH || id < 0) return;
        JsonArray readers = m.body().get("readers") instanceof JsonArray a ? a : null;
        String why = !(size >= 1) ? "there is nothing in it" : size > Media.MAX_BYTES ? (long) size + " bytes; a file under " + Media.DIR + " holds at most " + (Media.MAX_BYTES >> 20) + " MB"
                : readers != null && readers.size() > MAX_READERS ? "readers: at most " + MAX_READERS
                : puts.stream().filter(x -> x.player.equals(p.getUUID())).count() >= MAX_OFFERS ? MAX_OFFERS + " files of this client wait already" : null;
        if (why != null) say(p, id, null, why);
        else puts.add(new Put(p.getUUID(), id, path, program, (int) size, readers, maker, runs));
    }

    /** The part that was asked for. */
    void data(ServerPlayer p, UiProtocol.Message m) {
        Put put = puts.stream().filter(x -> x.waits && x.player.equals(p.getUUID()) && x.id == m.number("id", -1)).findFirst().orElse(null);
        if (put == null) return;
        put.waits = false;
        String data = m.string("data");
        byte[] part;
        try {
            // An error of the client's: its program let it go.
            part = data == null || m.number("at", -1) != put.data.size() ? null : Base64.getDecoder().decode(data);
        } catch (IllegalArgumentException e) {
            part = null;
        }
        if (part == null || part.length != Math.min(UiProtocol.UP_PART, put.size - put.data.size())) {
            end(put, null, m.body().has("error") ? "the program let it go" : "it came broken");
            return;
        }
        put.data.writeBytes(part);
        if (put.data.size() == put.size) land(put);
    }

    void left(UUID player) {
        // One that is being written still holds its place.
        puts.removeIf(x -> x.player.equals(player) && !x.landing);
        rates.remove(player);
    }

    void tick() {
        if (puts.isEmpty()) return;
        long now = System.currentTimeMillis();
        for (Put put : List.copyOf(puts)) {
            if (put.landing) continue;
            if (!put.runs.getAsBoolean()) end(put, null, "its program does not run any more");
            else if (put.open && put.waits && now - put.asked > SILENT_MS) end(put, null, "nothing came for " + SILENT_MS / 1000 + " s");
            else if (put.open && now - put.since > SILENT_MS + put.size * 1000L / SLOWEST) end(put, null, "it comes too slowly");
        }
        long open = puts.stream().filter(x -> x.open).count();
        for (Put put : List.copyOf(puts)) {
            if (!put.open) {
                if (open >= MAX_OPEN || puts.stream().anyMatch(x -> x.open && x.player.equals(put.player))) continue;
                if (!rates.computeIfAbsent(put.player, k -> new Allowance(PER_SECOND, BURST, System::nanoTime)).begin(1)) continue;
                put.open = true;
                put.since = now;
                open++;
            }
            if (put.waits || put.landing) continue;
            ServerPlayer p = Logins.player(gm.server(), put.player);
            JsonObject o = named(put.id);
            o.addProperty("at", put.data.size());
            o.addProperty("most", UiProtocol.UP_PART);
            // Once a tick: a client that answers at once brings a part a tick and no more.
            if (p == null || !UiChannel.want(p, UiProtocol.emit(UiProtocol.MEDIA_WANT, o))) puts.remove(put);
            put.waits = true;
            put.asked = now;
        }
    }

    /** All of it is here: written as the maker writes a file, with who sent it. */
    private void land(Put put) {
        put.landing = true;
        ServerPlayer p = Logins.player(gm.server(), put.player);
        String name = p == null ? put.player.toString() : Mc.name(p.getGameProfile());
        byte[] bytes = put.data.toByteArray();
        put.data.reset();
        // One change for what a program hands up within a minute, as for a rule's fires: a client cannot push others' out of the journal.
        String of = put.player + (put.program == null ? "" : "/" + put.program);
        Journal.Change change = gm.ruleChanges().of(put.maker, "put/" + of, RuleChanges.PUTS);
        change.joinsCalls = true;
        CompletableFuture.supplyAsync(() -> {
            String ticket = gm.media().arrived(new Media.Given(bytes, null, new Media.Sender(put.player, name, put.program)));
            try {
                JsonObject text = new JsonObject(), call = new JsonObject();
                text.addProperty(Media.ARRIVED, ticket);
                call.addProperty("action", "write");
                call.addProperty("path", put.path);
                call.add("text", text);
                if (put.readers != null) call.add("readers", put.readers);
                // Whatever lies elsewhere is no picture or data, and a table of the owner's has the owner's words in it.
                if (!FileTree.clean(put.path, false).startsWith(Media.DIR)) throw RpcException.badRequest("a program puts files under " + Media.DIR + ", not " + put.path);
                return Journal.with(change, () -> gm.dispatch().invoke(caller(put.maker, name), "file", call)).join();
            } catch (RpcException e) {
                throw new CompletionException(e);
            } finally {
                gm.media().gone(ticket);
            }
        }).whenComplete((file, e) -> gm.server().execute(() -> end(put, file, e == null ? null : why(put, e))));
    }

    private static String why(Put put, Throwable e) {
        Throwable t = e instanceof CompletionException && e.getCause() != null ? e.getCause() : e;
        if (t instanceof CompletionException && t.getCause() != null) t = t.getCause();
        if (t instanceof RpcException r && r.status() < 500) return r.getMessage();
        // Never its words: they name the server's folders.
        LOG.warn("Almighty: {} of a program is not written: {}", put.path, t.toString());
        return "the server could not write it";
    }

    /** The maker, as in a call of its own; calls of one client have a rate of their own. */
    private static Caller caller(Creator maker, String client) {
        if (maker.agent() == null) return Caller.INTERNAL;
        List<Gate.Actor> acts = maker.player() != null ? List.of(new Gate.Actor(maker.player(), maker.name())) : maker.mind() != null ? List.of() : null;
        return new Caller(Agent.named(maker.agent()), "client", maker.player(), "client:" + client, maker.mind(), maker.scope(), acts);
    }

    private void end(Put put, JsonElement file, String why) {
        if (!puts.remove(put)) return;
        ServerPlayer p = Logins.player(gm.server(), put.player);
        if (p != null) say(p, put.id, file, why);
    }

    private static final List<String> TOLD = List.of("path", "version", "kind", "width", "height", "bytes", "note");

    private static void say(ServerPlayer p, double id, JsonElement file, String why) {
        JsonObject o = named(id);
        if (why != null) o.addProperty("error", why);
        else {
            // What the file is, not on whose request it was written.
            JsonObject told = new JsonObject();
            for (String k : TOLD) if (JsonFields.has(file.getAsJsonObject(), k)) told.add(k, file.getAsJsonObject().get(k));
            o.add("file", told);
        }
        UiChannel.send(p, UiProtocol.emit(UiProtocol.MEDIA_DONE, o));
    }

    private static JsonObject named(double id) {
        JsonObject o = new JsonObject();
        o.addProperty("id", (long) id);
        return o;
    }
}
