package ua.zentix.almighty.clients;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileAccess;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.documents.Media;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.ui.Allowance;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Hands the files under {@code media/} ({@link Media}) to the clients whose programs name them, a part for each question: a
 * client asks for the next part once it has the last, so a slow connection is never sent more than one ahead, and nothing
 * is kept here of a file on its way. Server thread; the disk is read off it.
 */
final class MediaParts {
    private static final Logger LOG = LoggerFactory.getLogger("almighty");
    /** Bytes of one part: 0.2 s of a slow connection (10 Mbit/s), so the game's own packets do not wait long behind it. */
    static final int PART = 256 << 10;
    /** Parts sent in a tick, to all clients together: 40 MB a second. */
    static final int MAX_PER_TICK = 8;
    /** Questions answered in a tick, those for a hash alone among them ({@code have}): they carry no bytes. */
    static final int MAX_ANSWERS = 64;
    /** Questions of one client that wait: ours asks for {@code MediaFiles.AT_ONCE} files side by side. */
    static final int MAX_ASKS = 8;
    /** Bytes for one client: at once, then so many a second. Past that its questions wait; one that asks and never reads fills no more than this of the server's memory until it times out. */
    static final int BURST = 16 << 20, PER_SECOND = 2 << 20;
    private static final int MAX_PATH = 200;

    /** What a question costs at least: a page of many small pictures asks once for each. */
    static final int LEAST = 4 << 10;

    /** {@code all}: whoever hears what this client is told as it asks. */
    private record Ask(UUID player, List<FileAccess.Who> all, String path, int at, String have) {}

    private final GmServer gm;
    private final Deque<Ask> asks = new ArrayDeque<>();
    private final Map<UUID, Allowance> rates = new HashMap<>();

    MediaParts(GmServer gm) {
        this.gm = gm;
    }

    void ask(ServerPlayer p, List<FileAccess.Who> all, UiProtocol.Message m) {
        String path = m.string("path");
        double at = m.number("at", 0);
        if (path == null || path.length() > MAX_PATH || !(at >= 0 && at < Media.MAX_BYTES)) return;
        if (asks.stream().filter(a -> a.player().equals(p.getUUID())).count() < MAX_ASKS) asks.add(new Ask(p.getUUID(), all, path, (int) at, m.string("have")));
    }

    void left(UUID player) {
        asks.removeIf(a -> a.player().equals(player));
        rates.remove(player);
    }

    void tick() {
        int left = MAX_PER_TICK, answers = MAX_ANSWERS;
        for (Iterator<Ask> i = asks.iterator(); answers > 0 && i.hasNext(); ) {
            Ask a = i.next();
            if (a.have() == null && left == 0) continue;
            Allowance rate = rates.computeIfAbsent(a.player(), k -> new Allowance(PER_SECOND, BURST, System::nanoTime));
            if (!rate.begin(LEAST)) continue;
            i.remove();
            ServerPlayer p = Logins.player(gm.server(), a.player());
            if (p == null) continue;
            answers--;
            if (a.have() == null) left--;
            CompletableFuture.supplyAsync(() -> answer(a)).thenAccept(text -> gm.server().execute(() -> {
                rate.charge(Math.max(0, text.length() * 3 / 4 - LEAST));
                UiChannel.send(p, text);
            }));
        }
    }

    private String answer(Ask a) {
        JsonObject o = new JsonObject();
        o.addProperty("path", a.path());
        try {
            String path = FileTree.clean(a.path(), false);
            FileTree.Served served = path.startsWith(Media.DIR) ? gm.fileTree().served(path, a.all()) : null;
            if (served == null) throw RpcException.notFound("there is no " + path + " (or its readers leave out this player, or whoever made a program on this client)");
            Media.Named file = Media.named(served.line());
            o.addProperty("sha", file.sha());
            if (served.limited()) o.addProperty("limited", true);
            if (a.have() == null) {
                byte[] data = gm.media().part(file, a.at(), PART);
                o.addProperty("at", a.at());
                o.addProperty("size", file.bytes());
                o.addProperty("data", Base64.getEncoder().encodeToString(data));
            }
        } catch (RpcException e) {
            o.addProperty("error", e.getMessage());
        } catch (IOException e) {
            // Never its words: they name the server's folders.
            LOG.warn("Almighty: the bytes of {} are not read: {}", a.path(), e.toString());
            o.addProperty("error", "the server cannot read its bytes: write it again");
        }
        return UiProtocol.emit(UiProtocol.MEDIA_PART, o);
    }
}
