package ua.zentix.almighty.client.program;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonNull;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.Screen;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.door.Hooks;
import ua.zentix.almighty.ui.UiProtocol;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.WeakHashMap;
import java.util.function.Consumer;

/**
 * The server's programs on this client: starts, feeds and stops their boxes as the server's messages say, gives them a share of
 * every frame, and tells the server how they fare. Everything ends with the connection. All of it on the client thread.
 */
public final class Programs {
    /** Boxes at once, one-time runs included: each may take 32 MiB. */
    static final int MAX = 16;
    /** The programs' share of a frame's time, together, and its bounds: a slow frame must not grow by what it is slow for. */
    static final int SHARE = 5;
    static final long MIN_NS = 1_000_000, MAX_NS = 10_000_000;
    /** Longest one-time run, from its message to its answer. */
    static final long RUN_MS = 30_000;
    /** After the player closed a program's window, how long it can open none. */
    static final long SHUT_MS = 2000;
    static final int MAX_LOG = 50;
    /** Longest name, run id or {@code rev} of the server's: they go back in every message. */
    static final int MAX_ID = 200;

    private static final org.slf4j.Logger LOG = org.slf4j.LoggerFactory.getLogger("almighty");

    private static final class Running implements Box.Out {
        final String name;
        final JsonElement rev;
        /** A one-time run's id, else null: it answers instead of reporting. */
        final JsonElement id;
        final long since = System.currentTimeMillis();
        final JsonArray lines = new JsonArray();
        final Map<String, Key> keys = new LinkedHashMap<>();
        Box box;
        /** {@code rebound}: whose its keys are is to be looked up again ({@link Keys}). */
        boolean told, tick, rebound;
        String note;
        long frame = System.nanoTime(), shutUntil, presses;

        Running(String name, JsonElement rev, JsonElement id) {
            this.name = name;
            this.rev = rev;
            this.id = id;
        }

        @Override
        public void emit(JsonElement value) {
            if (id != null) throw new IllegalArgumentException("a one-time run answers with return; emit is for a program that stays");
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.add("event", value);
            send.accept(UiProtocol.emit(UiProtocol.PROGRAM_EVENT, o));
        }

        @Override
        public void log(String line) {
            if (id != null) {
                if (lines.size() < MAX_LOG) lines.add(line);
                return;
            }
            JsonObject o = new JsonObject();
            o.addProperty("log", line);
            emit(o);
        }

        /** A one-time run keeps its lines for the answer. */
        @Override
        public boolean limited() {
            return id == null;
        }

        @Override
        public JsonObject whose() {
            JsonObject o = new JsonObject();
            if (id != null) o.add("run", id);
            else {
                o.addProperty("name", name);
                o.add("rev", rev);
            }
            return o;
        }

        /** A key is looked up once, as the program names it. */
        @Override
        public void hears(String event) {
            if (event.startsWith("key:")) {
                keys.put(event, new Key(Keys.named(event.substring(4))));
                rebound = true;
                if (id != null && Keys.note(List.of(event), Programs::heard) instanceof String taken) log(taken);
            }
        }

        /** Looks up which of its keys it does not hear: whether those are others now. */
        boolean noted() {
            String now = Keys.note(keys.keySet(), Programs::heard);
            rebound = false;
            if (java.util.Objects.equals(now, note)) return false;
            note = now;
            return true;
        }

        void state(String state, String reason, JsonObject page) {
            JsonObject o = new JsonObject();
            o.addProperty("name", name);
            o.add("rev", rev);
            o.addProperty("state", state);
            if (reason != null) o.addProperty("reason", reason);
            else if (note != null) o.addProperty("note", note);
            if (page != null) o.add("page", page);
            send.accept(UiProtocol.emit(UiProtocol.PROGRAM_STATE, o));
        }

        void answer(String key, JsonElement value) {
            JsonObject o = new JsonObject();
            o.add("id", id);
            o.add(key, value);
            if (!lines.isEmpty()) o.add("log", lines);
            String message = UiProtocol.emit(UiProtocol.PROGRAM_RESULT, o);
            if (message.length() <= UiProtocol.MAX_TO_SERVER) send.accept(message);
            else {
                lines.asList().clear();
                answer("error", new JsonPrimitive("the answer is too long: " + message.length() + " characters, at most " + UiProtocol.MAX_TO_SERVER
                        + ": hand it up as a file, return await media.put('media/<name>', value)"));
            }
        }
    }

    private static final class Key {
        final InputConstants.Key key;
        boolean down;

        Key(InputConstants.Key key) {
            this.key = key;
        }
    }

    /** Kept programs by name, then one-time runs under names of their own. */
    private static final Map<String, Running> ALL = new LinkedHashMap<>();
    /** Windows a program opened, and whose they are. */
    private static final Map<Screen, Running> WINDOWS = new WeakHashMap<>();
    private static Consumer<String> send = m -> { };
    /** The window of a program that was open at the last frame. */
    private static Screen window;
    private static boolean escape, escaped, framing, inWorld;
    /** So long the player holds Esc to end every program that stands in the game's own methods, whatever those do by now. */
    private static final long ESCAPE_NS = 3_000_000_000L;
    private static long lastFrame = System.nanoTime(), escapeSince = lastFrame;
    private static int turn;

    private Programs() {}

    /** {@code sender}: sends a whole message to the server. */
    public static void init(Consumer<String> sender) {
        send = sender;
    }

    /** The player lets servers run programs here. */
    public static boolean allowed() {
        return ClientConfig.PROGRAMS.get();
    }

    /** On joining a server: the engine starts beside the game, so the first program finds it warm. */
    public static void warm() {
        if (allowed()) Box.warm(BoxParts.SCRIPTS);
    }

    /** The names of the kept programs, for the player's list. */
    static List<String> names() {
        List<String> out = new ArrayList<>();
        for (Running r : ALL.values()) if (r.id == null) out.add(r.name);
        return out;
    }

    /** A {@code program.*} message of the server; anything malformed in it is ignored. */
    public static void receive(UiProtocol.Message m) {
        Hooks.lifeline();
        if (!allowed()) return;
        String name = m.string("name"), code = m.string("code");
        for (String key : new String[]{"name", "id", "rev"}) if (m.body().has(key) && m.body().get(key).toString().length() > MAX_ID) return;
        switch (m.type()) {
            case UiProtocol.PROGRAM_PUT -> {
                if (name == null || code == null) return;
                stop(name, "replaced");
                JsonElement rev = m.body().get("rev"), data = m.body().get("data");
                start(new Running(name, rev == null ? JsonNull.INSTANCE : rev, null), code, data == null ? new JsonObject() : data);
            }
            case UiProtocol.PROGRAM_DATA -> {
                Running r = name == null ? null : ALL.get(name);
                if (r != null && r.box != null && m.body().get("patch") != null) r.box.patch(m.body().get("patch"));
            }
            case UiProtocol.PROGRAM_STOP -> {
                if (name != null) stop(name, "stopped");
            }
            case UiProtocol.PROGRAM_RUN -> {
                JsonElement id = m.body().get("id");
                // A name of its own: no kept program's can hold a line break, which would not survive being written there.
                if (id != null && code != null) start(new Running("run\n" + id, JsonNull.INSTANCE, id), code, new JsonObject());
            }
            default -> { }
        }
    }

    private static void start(Running r, String code, JsonElement data) {
        if (ALL.size() >= MAX || ALL.containsKey(r.name)) {
            ended(r, "error: " + MAX + " programs run on this client already");
            return;
        }
        MediaFiles.joined();
        r.box = new Box(r.id == null ? r.name : "run", code, data, BoxParts.ALL, r);
        ALL.put(r.name, r);
    }

    private static void ended(Running r, String why) {
        if (r.id == null) r.state(UiProtocol.STATE_ENDED, why, null);
        else r.answer("error", new JsonPrimitive(why.startsWith("error: ") ? why.substring(7) : why));
    }

    /** Ends a program, puts back what it changed and closes its window. */
    private static void end(Running r, String why) {
        ALL.remove(r.name, r);
        r.box.stop(why);
        Minecraft mc = Minecraft.getInstance();
        if (WINDOWS.get(ClientMc.screen(mc)) == r) ClientMc.closeScreen(mc);
        WINDOWS.values().removeIf(x -> x == r);
    }

    private static void stop(String name, String why) {
        Running r = ALL.get(name);
        if (r == null) return;
        end(r, why);
        ended(r, r.box.ended());
    }

    /** The player's Stop. */
    static void stopped(String name) {
        stop(name, "stopped by the player");
    }

    /** The player turned programs off: all of them end, and the server hears why. */
    public static void off() {
        for (Running r : new ArrayList<>(ALL.values())) stop(r.name, "stopped by the player: programs from servers are off");
    }

    /** The connection is gone. */
    public static void left() {
        for (Running r : new ArrayList<>(ALL.values())) end(r, "left");
        WINDOWS.clear();
        window = null;
    }

    /** Whether the window that is open is a program's. */
    public static boolean hasWindow() {
        return window != null;
    }

    public static void tick() {
        for (Running r : ALL.values()) r.tick = true;
    }

    /** A screen opens, or is laid out anew after a resize (the loader's event, inside the game's own call): whose it is stays. */
    public static void opening(Screen screen) {
        Box by = Box.active();
        Running r = by == null ? null : of(by);
        // The player's own is noted too, as nobody's: a program that changes the size of the interface has it laid out anew.
        if (screen != null && !WINDOWS.containsKey(screen)) WINDOWS.put(screen, r);
    }

    /** Esc was pressed in a screen (the loader's event before the screen hears of it): a tap shorter than a frame counts too. */
    public static void escapePressed() {
        escaped = true;
    }

    /** Whether some program here listens to this event. */
    private static boolean heard(String event) {
        for (Running r : ALL.values()) if (r.keys.containsKey(event)) return true;
        return false;
    }

    /** Its window is closed as by the player's Esc: for a while it can open none, unless the player presses one of its keys. */
    public static void shut(Box box) {
        if (of(box) instanceof Running r) r.shutUntil = System.currentTimeMillis() + SHUT_MS;
    }

    public static boolean isShut(Box box) {
        return of(box) instanceof Running r && System.currentTimeMillis() < r.shutUntil;
    }

    /** How often the player pressed one of its keys. */
    public static long presses(Box box) {
        return of(box) instanceof Running r ? r.presses : 0;
    }

    private static Running of(Box box) {
        for (Running r : ALL.values()) if (r.box == box) return r;
        return null;
    }

    /** Once a frame, before anything is drawn: keys, windows, then the programs' share of this frame. */
    public static void frame() {
        // The game draws a frame of its own within some calls: the programs wait for the outer one.
        if (framing) return;
        ua.zentix.almighty.diagnose.Profile.FRAMES.next();
        Hooks.frame();
        framing = true;
        try {
            serve();
        } finally {
            framing = false;
        }
    }

    private static void serve() {
        long now = System.nanoTime(), took = now - lastFrame;
        lastFrame = now;
        boolean down = ClientMc.escapeDown(), pressed = escaped || down && !escape;
        if (!down) escapeSince = now;
        else if (now - escapeSince > ESCAPE_NS) {
            escapeSince = now;
            Hooks.leaveAll("stopped by the player: Esc held");
        }
        escape = down;
        escaped = false;
        if (ALL.isEmpty()) return;
        windows(pressed);
        boolean world = ClientMc.screen(Minecraft.getInstance()) == null;
        // Keys are bound anew in a screen.
        if (world && !inWorld) for (Running r : ALL.values()) r.rebound = true;
        inWorld = world;
        List<Running> all = new ArrayList<>(ALL.values());
        long left = Math.clamp(took / SHARE, MIN_NS, MAX_NS);
        turn++;
        for (int i = 0; i < all.size(); i++) {
            // Another one is first each frame: what the first leaves is the others'.
            Running r = all.get((turn + i) % all.size());
            // A program can end another's box only through the game; then it is gone from the list already.
            if (ALL.get(r.name) != r) continue;
            try {
                events(r, now);
                long used = r.box.serve(Math.max(left / (all.size() - i), 100_000));
                left -= used;
                ua.zentix.almighty.client.diagnose.Recorder.programs(used);
                report(r);
            } catch (RuntimeException | LinkageError | StackOverflowError e) {
                // Whatever it is, it is this program's alone: the game goes on without it.
                LOG.warn("Almighty: program {} ended with an error of its host", r.name, e);
                stop(r.name, "error: " + e);
            }
        }
    }

    /** Esc always closes a program's window, whatever the window or the program does with the key; and it stays closed for a while. */
    private static void windows(boolean escaped) {
        Minecraft mc = Minecraft.getInstance();
        Screen open = ClientMc.screen(mc);
        Running owner = open == null ? null : WINDOWS.get(open);
        if (owner != null && (escaped || System.currentTimeMillis() < owner.shutUntil)) {
            if (escaped) owner.shutUntil = System.currentTimeMillis() + SHUT_MS;
            ClientMc.closeScreen(mc);
            open = ClientMc.screen(mc);
        }
        if (window != null && window != open) {
            Running was = WINDOWS.get(window);
            if (was != null) {
                if (escaped) was.shutUntil = System.currentTimeMillis() + SHUT_MS;
                was.box.event("close");
            }
        }
        window = open != null && WINDOWS.get(open) != null ? open : null;
    }

    private static void events(Running r, long now) {
        // Only the keys a program named, and only in the world: what the player types anywhere is none of its business.
        boolean world = ClientMc.screen(Minecraft.getInstance()) == null;
        for (Map.Entry<String, Key> e : r.keys.entrySet()) {
            Key k = e.getValue();
            boolean was = k.down;
            k.down = world && ClientMc.keyDown(k.key.getValue());
            // A key of the player's own does what they gave it to.
            if (was || !k.down || Keys.owner(k.key, true) != null) continue;
            // The player's own hand asks for it: it may open a window again.
            r.shutUntil = 0;
            r.presses++;
            r.box.event(e.getKey());
        }
        if (!r.box.rested()) return;
        if (r.tick && r.box.hears("tick")) r.box.event("tick");
        r.tick = false;
        if (r.box.hears("frame")) r.box.event("frame", (now - r.frame) / 1e6);
        r.frame = now;
    }

    private static void report(Running r) {
        if (r.id != null) {
            JsonElement value = r.box.result();
            if (value == null && r.box.ended() == null && System.currentTimeMillis() - r.since > RUN_MS) r.box.stop("no answer in " + RUN_MS / 1000 + " seconds");
            if (value == null && r.box.ended() == null) return;
            end(r, "done");
            if (value != null) r.answer("value", value);
            else ended(r, r.box.ended());
        } else if (r.box.ended() != null) {
            stop(r.name, r.box.ended());
        } else if (r.box.running() && (r.told || r.box.settled())) {
            JsonObject page = r.box.news();
            boolean noted = r.rebound && r.noted();
            if (!r.told || page != null || noted) r.state(UiProtocol.STATE_RUNNING, null, page);
            r.told = true;
        }
    }
}
