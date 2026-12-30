package ua.zentix.almighty.clients;

import com.google.gson.JsonObject;
import ua.zentix.almighty.ui.UiProtocol;

/** What the server says about programs ({@link UiProtocol}); {@code rev} only tells one start of a program from another. */
final class Wire {
    private Wire() {}

    static String put(Program p, long rev) {
        JsonObject o = named(p.name());
        o.addProperty("rev", rev);
        o.addProperty("code", p.code());
        o.add("data", p.data());
        return UiProtocol.emit(UiProtocol.PROGRAM_PUT, o);
    }

    static String data(String name, JsonObject patch) {
        JsonObject o = named(name);
        o.add("patch", patch);
        return UiProtocol.emit(UiProtocol.PROGRAM_DATA, o);
    }

    static String stop(String name) {
        return UiProtocol.emit(UiProtocol.PROGRAM_STOP, named(name));
    }

    static String run(long id, String code) {
        JsonObject o = new JsonObject();
        o.addProperty("id", id);
        o.addProperty("code", code);
        return UiProtocol.emit(UiProtocol.PROGRAM_RUN, o);
    }

    private static JsonObject named(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        return o;
    }
}
