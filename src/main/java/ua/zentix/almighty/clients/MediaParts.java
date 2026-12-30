package ua.zentix.almighty.clients;

import com.google.gson.JsonObject;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.GmServer;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.documents.FileAccess;
import ua.zentix.almighty.documents.FileTree;
import ua.zentix.almighty.documents.Media;
import ua.zentix.almighty.platform.Mc;
import ua.zentix.almighty.policy.Logins;
import ua.zentix.almighty.policy.Nodes;
import ua.zentix.almighty.policy.Role;
import ua.zentix.almighty.ui.Allowance;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiProtocol;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.Base64;
import java.util.Deque;
import java.util.HashMap;
import java.util.Iterator;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/**
 * Hands the files under {@code media/} ({@link Media}) to the clients whose programs name them, a part for each question: a
 * client asks for the next part once it has the last, so a slow connection is never sent more than one ahead, and nothing
 * is kept here of a file on its way. Server thread; the disk is read off it.
 */
final class MediaParts {
    /** Bytes of one part: 0.2 s of a slow connection (10 Mbit/s), so the game's own packets do not wait long behind it. */
    static final int PART = 256 << 10;
    /** Parts sent in a tick, to all clients together: 40 MB a second. */
    static final int MAX_PER_TICK = 8;
    /** Questions of one client that wait: ours asks for {@code MediaFiles.AT_ONCE} files side by side. */
    static final int MAX_ASKS = 8;
    /** Bytes for one client: at once, then so many a second. Past that its questions wait; one that asks and never reads fills no more than this of the server's memory until it times out. */
    static final int BURST = 16 << 20, PER_SECOND = 2 << 20;
    private static final int MAX_PATH = 200;

    private record Ask(UUID player, String path, int at, String have) {}

    private final GmServer gm;
    private final Deque<Ask> asks = new ArrayDeque<>();
    private final Map<UUID, Allowance> rates = new HashMap<>();

    MediaParts(GmServer gm) {
        this.gm = gm;
    }

    void ask(ServerPlayer p, UiProtocol.Message m) {
        String path = m.string("path");
        double at = m.number("at", 0);
        if (path == null || path.length() > MAX_PATH || !(at >= 0 && at < Media.MAX_BYTES)) return;
        if (asks.stream().filter(a -> a.player().equals(p.getUUID())).count() < MAX_ASKS) asks.add(new Ask(p.getUUID(), path, (int) at, m.string("have")));
    }

    void left(UUID player) {
        asks.removeIf(a -> a.player().equals(player));
        rates.remove(player);
    }

    void tick() {
        int left = MAX_PER_TICK;
        for (Iterator<Ask> i = asks.iterator(); left > 0 && i.hasNext(); ) {
            Ask a = i.next();
            if (!rates.computeIfAbsent(a.player(), k -> new Allowance(PER_SECOND, BURST, System::nanoTime)).take(PART)) continue;
            i.remove();
            ServerPlayer p = Logins.player(gm.server(), a.player());
            if (p == null) continue;
            left--;
            FileAccess.Who who = new FileAccess.Who(false, null, null, Mc.name(p.getGameProfile()), Nodes.role(p.getUUID()) == Role.OWNER, p.getUUID(), false);
            CompletableFuture.supplyAsync(() -> answer(a, who)).thenAccept(text -> gm.server().execute(() -> UiChannel.send(p, text)));
        }
    }

    private String answer(Ask a, FileAccess.Who who) {
        JsonObject o = new JsonObject();
        o.addProperty("path", a.path());
        try {
            String path = FileTree.clean(a.path(), false), line = path.startsWith(Media.DIR) ? gm.fileTree().served(path, who) : null;
            if (line == null) throw new IOException("there is no " + path + " (or this player is not among its readers)");
            Media.Named file = Media.named(line);
            o.addProperty("sha", file.sha());
            if (file.sha().equals(a.have())) o.addProperty("same", true);
            else {
                byte[] data = gm.media().part(file, a.at(), PART);
                o.addProperty("at", a.at());
                o.addProperty("size", file.bytes());
                o.addProperty("data", Base64.getEncoder().encodeToString(data));
            }
        } catch (IOException | RpcException e) {
            o.addProperty("error", String.valueOf(e.getMessage()));
        }
        return UiProtocol.emit(UiProtocol.MEDIA_PART, o);
    }
}
