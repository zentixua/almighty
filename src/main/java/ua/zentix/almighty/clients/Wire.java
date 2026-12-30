package ua.zentix.almighty.clients;

import com.google.gson.JsonObject;
import ua.zentix.almighty.ui.UiProtocol;

/** The messages about programs on the {@code almighty:ui} channel ({@link UiProtocol}); {@code rev} only tells one start of a program from another. */
public final class Wire {
    public static final String PUT = "program.put", DATA = "program.data", STOP = "program.stop", RUN = "program.run";
    public static final String EVENT = "program.event", STATE = "program.state", RESULT = "program.result";
    /** The client feature (in {@code hello}) that runs programs. */
    public static final String FEATURE = "program";

    private Wire() {}

    static String put(Program p, long rev) {
        JsonObject o = named(p.name());
        o.addProperty("rev", rev);
        o.addProperty("code", p.code());
        o.add("data", p.data());
        return UiProtocol.emit(PUT, o);
    }

    static String data(String name, JsonObject patch) {
        JsonObject o = named(name);
        o.add("patch", patch);
        return UiProtocol.emit(DATA, o);
    }

    static String stop(String name) {
        return UiProtocol.emit(STOP, named(name));
    }

    static String run(long id, String code) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("code", code);
        return UiProtocol.emit(RUN, o);
    }

    private static JsonObject named(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        return o;
    }
}
