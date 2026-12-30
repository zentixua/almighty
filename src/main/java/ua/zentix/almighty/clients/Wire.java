package ua.zentix.almighty.clients;

import com.google.gson.JsonObject;
import ua.zentix.almighty.ui.UiProtocol;

/** What the server says about programs ({@link UiProtocol}); {@code rev} only tells one start of a program from another. */
final class Wire {
    private Wire() {}

    /** A program's part of {@code program.put}, the same for every client: made once, however many it goes to. */
    static String body(Program p) {
        JsonObject o = new JsonObject();
        o.addProperty("name", p.name());
        o.addProperty("code", p.code());
        o.add("data", p.data());
        return o.toString();
    }

    static String put(String body, long rev) {
        return "{\"type\":\"" + UiProtocol.PROGRAM_PUT + "\",\"rev\":" + rev + "," + body.substring(1);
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

    /** {@code path} null: any file under {@code media/}. */
    static String mediaChanged(String path) {
        JsonObject o = new JsonObject();
        if (path != null) o.addProperty("path", path);
        return UiProtocol.emit(UiProtocol.MEDIA_CHANGED, o);
    }

    private static JsonObject named(String name) {
        JsonObject o = new JsonObject();
        o.addProperty("name", name);
        return o;
    }
}
