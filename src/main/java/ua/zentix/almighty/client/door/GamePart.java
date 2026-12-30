package ua.zentix.almighty.client.door;

import com.google.gson.JsonPrimitive;
import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.program.BoxPart;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The part {@code game} of a program: the running game by name ({@link Door}). It opens only behind the {@link Guard}. */
public final class GamePart implements BoxPart {
    static final Logger LOG = LoggerFactory.getLogger("Almighty client");
    private static final String JS = read();
    private static boolean ready;

    /** Null when the guard does not stand: then every use of {@code game} says so, and the program's other parts work. */
    private final Door door;

    public GamePart() {
        Minecraft mc = Minecraft.getInstance();
        door = Rewriter.stands() ? new Door(mc::isSameThread, Set.of(mc.getUser().getAccessToken())) : null;
        if (door != null) prepare(mc);
    }

    private static final String SHUT = "the game is closed to programs on this client: Almighty's guard for the player's computer is not in place, its log says why";

    /** What the guard has to know of this game, once. */
    private static void prepare(Minecraft mc) {
        if (ready) return;
        Path game = mc.gameDirectory.toPath().toAbsolutePath().normalize();
        List<Path> readable = new ArrayList<>();
        for (String folder : List.of("mods", "resourcepacks", "shaderpacks", "downloads")) readable.add(game.resolve(folder));
        assets(readable);
        Guard.readable = List.copyOf(readable);
        Guard.open = Reach::open;
        Guard.window = () -> ClientMc.screen(Minecraft.getInstance());
        ready = true;
        LOG.info("The guard for client programs stands: {}", Rewriter.cost());
    }

    /** The game's own sounds and languages lie where the launcher keeps them. */
    private static void assets(List<Path> readable) {
        String[] command = System.getProperty("sun.java.command", "").split(" ");
        for (int i = 0; i + 1 < command.length; i++) if (command[i].equals("--assetsDir")) readable.add(Path.of(command[i + 1]).toAbsolutePath().normalize());
    }

    @Override
    public String name() {
        return "game";
    }

    @Override
    public String js() {
        return door != null ? JS : "const no = () => { throw new Error(" + new JsonPrimitive(SHUT) + "); }; return new Proxy(no, { get: no });";
    }

    @Override
    public Object call(String op, List<Object> args) {
        if (door == null) throw new IllegalStateException(SHUT);
        if (!op.equals("words")) return door.call(op, args);
        if (!(boolean) args.getFirst()) return DrawnText.taken();
        DrawnText.ask();
        return null;
    }

    @Override
    public void close() {
        if (door != null) door.close();
    }

    private static String read() {
        try (InputStream in = GamePart.class.getResourceAsStream("/assets/almighty/client/game.js")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
