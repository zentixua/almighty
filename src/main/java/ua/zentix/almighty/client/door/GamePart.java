package ua.zentix.almighty.client.door;

import net.minecraft.client.Minecraft;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.client.ClientMc;

import java.io.IOException;
import java.io.InputStream;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;

/** The part {@code game} of a program: the running game by name ({@link Door}). It opens only behind the {@link Guard}. */
public final class GamePart {
    static final Logger LOG = LoggerFactory.getLogger("Almighty client");
    private static final String JS = read();
    private static boolean ready;

    private final Door door;

    public GamePart(Values.Program program) {
        Minecraft mc = Minecraft.getInstance();
        prepare(mc);
        door = new Door(program, mc::isSameThread, Set.of(mc.getUser().getAccessToken()));
    }

    /** What the guard has to know of this game, once. */
    private static void prepare(Minecraft mc) {
        if (ready) return;
        if (!Rewriter.stands()) {
            throw new IllegalStateException("the game is closed to programs on this client: Almighty's guard for the player's computer is not in place (the client's log says why)");
        }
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

    public String name() {
        return "game";
    }

    public String js() {
        return JS;
    }

    public Object call(String op, List<Object> args) {
        if (!op.equals("words")) return door.call(op, args);
        if (!(boolean) args.getFirst()) return DrawnText.taken();
        DrawnText.ask();
        return null;
    }

    public void close() {
        door.close();
    }

    private static String read() {
        try (InputStream in = GamePart.class.getResourceAsStream("/assets/almighty/client/game.js")) {
            return new String(in.readAllBytes(), StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
