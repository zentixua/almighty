package ua.zentix.almighty.documents;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.stream.JsonReader;
import com.google.gson.stream.JsonToken;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.RpcException;

import java.io.IOException;
import java.io.StringReader;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/**
 * A part of a file changed, the rest as it is: {@code file {action: "edit"}}. {@code set} changes fields of a JSON text
 * ({@code {path: value}}, null takes the field out); {@code old} and {@code text} put one text in place of a passage that
 * stands there once. It is worked out on the text the file has as it is written, so two who change two parts both win.
 *
 * <p>A field's path is dotted, as in a rule's {@code when} ({@code teams.red.score}, {@code log.0}), or a JSON Pointer
 * (RFC 6901, {@code /files/a.txt}) for names with a dot in them; {@code -} is the place after a list's last item, as in
 * JSON Patch (RFC 6902), whose list of operations says no more here in many more words. What a refusal says of the
 * file or the fields goes beside its words ({@code field}), never in them: the audit keeps the words. Pure.
 */
final class TextEdit {
    private static final Gson LINE = new GsonBuilder().serializeNulls().disableHtmlEscaping().create();
    private static final Gson LINES = LINE.newBuilder().setPrettyPrinting().create();

    private TextEdit() {}

    /** Refuses a call that does not say what to change. */
    static void check(Args a) throws RpcException {
        if (a.has("set") == a.has("old")) throw RpcException.badRequest("edit: set (fields of a JSON text) or old with text (a passage and what stands there instead), one of them");
        if (a.has("set")) {
            if (a.has("text")) throw RpcException.badRequest("edit: text goes with old");
            if (a.object("set").isEmpty()) throw RpcException.badRequest("set: at least one field, {\"<path>\": value}");
        } else {
            if (a.string("old").isEmpty()) throw RpcException.badRequest("old: the passage to replace");
            a.string("text");
        }
    }

    /** {@code now}, the text of {@code path}, with what {@code a} changes. */
    static String apply(Args a, String path, String now) throws RpcException {
        return a.has("set") ? set(path, now, a.object("set")) : replace(path, now, a.string("old"), a.string("text"));
    }

    private static String replace(String path, String now, String old, String text) throws RpcException {
        int at = now.indexOf(old);
        if (at < 0) throw RpcException.conflict("old: " + path + " does not hold this passage (exactly as it stands there, spaces and line breaks too): not written; read the file");
        if (now.indexOf(old, at + 1) >= 0) throw RpcException.badRequest("old: " + path + " holds this passage more than once: not written; take in what stands around it");
        return now.substring(0, at) + text + now.substring(at + old.length());
    }

    private static String set(String path, String now, JsonObject fields) throws RpcException {
        JsonElement root = now.isBlank() ? new JsonObject() : parse(path, now);
        if (!root.isJsonObject() && !root.isJsonArray()) throw RpcException.badRequest("set: " + path + " holds one value, no fields: write it whole");
        // Laid out as it was: in one line, or a field a line.
        boolean lines = now.isBlank() || now.strip().indexOf('\n') >= 0;
        try {
            for (Map.Entry<String, JsonElement> f : fields.entrySet()) put(root, f.getKey(), f.getValue());
            return (lines ? LINES : LINE).toJson(root) + (now.endsWith("\n") ? "\n" : "");
        } catch (StackOverflowError e) {
            throw RpcException.badRequest("set: nested too deep to be written");
        }
    }

    /** Strictly JSON: what a lenient read passes over (a comment, a second value, a name given twice) would be gone from the text written back. */
    private static JsonElement parse(String path, String text) throws RpcException {
        try (JsonReader in = new JsonReader(new StringReader(text)); JsonReader names = new JsonReader(new StringReader(text))) {
            JsonElement root = LINE.getAdapter(JsonElement.class).read(in);
            if (in.peek() == JsonToken.END_DOCUMENT && names(names) == names(root)) return root;
        } catch (IOException | RuntimeException | StackOverflowError e) {
            // Refused below; the parser's own words quote the file.
        }
        throw RpcException.badRequest("set: " + path + " is not strict JSON (a comment, a name twice, a mistake): change it with old and text");
    }

    /** How many names of fields a JSON text has. */
    private static int names(JsonReader in) throws IOException {
        int n = 0;
        while (true) {
            switch (in.peek()) {
                case BEGIN_OBJECT -> in.beginObject();
                case END_OBJECT -> in.endObject();
                case BEGIN_ARRAY -> in.beginArray();
                case END_ARRAY -> in.endArray();
                case NAME -> {
                    in.nextName();
                    n++;
                }
                case END_DOCUMENT -> {
                    return n;
                }
                default -> in.skipValue();
            }
        }
    }

    private static int names(JsonElement e) {
        int n = 0;
        if (e instanceof JsonObject o) for (JsonElement x : o.asMap().values()) n += 1 + names(x);
        else if (e instanceof JsonArray a) for (JsonElement x : a) n += names(x);
        return n;
    }

    private static void put(JsonElement root, String field, JsonElement value) throws RpcException {
        List<String> names = names(field);
        JsonElement at = root;
        for (int i = 0; i < names.size() - 1; i++) {
            String name = names.get(i);
            JsonElement next = child(at, name, field);
            if (next == null || next.isJsonNull()) {
                // Nothing there: nothing to take out, else the objects on the way are made.
                if (value.isJsonNull()) return;
                next = new JsonObject();
                place(at, name, next, field);
            }
            at = next;
        }
        String last = names.getLast();
        if (!value.isJsonNull()) place(at, last, value.deepCopy(), field);
        else if (at instanceof JsonObject o) o.remove(last);
        else if (child(at, last, field) != null) ((JsonArray) at).remove(Integer.parseInt(last));
    }

    private static RpcException refused(String why, String field) {
        return RpcException.badRequest("set: " + why + ": nothing was written").detail("field", field);
    }

    private static List<String> names(String field) throws RpcException {
        boolean pointer = field.startsWith("/");
        List<String> out = new ArrayList<>();
        for (String s : (pointer ? field.substring(1) : field).split(pointer ? "/" : "\\.", -1)) {
            if (s.isEmpty() && !pointer) throw refused("a field is names separated by dots (a name with a dot in it: a JSON pointer, /a/b.c)", field);
            out.add(pointer ? s.replace("~1", "/").replace("~0", "~") : s);
        }
        return out;
    }

    /** What {@code name} is in {@code at}; null: nothing yet. */
    private static JsonElement child(JsonElement at, String name, String field) throws RpcException {
        if (at instanceof JsonObject o) return o.get(name);
        if (!(at instanceof JsonArray list)) throw refused("a field is inside a value that is neither an object nor a list", field);
        int i = index(list, name, field);
        return i < list.size() ? list.get(i) : null;
    }

    private static void place(JsonElement at, String name, JsonElement value, String field) throws RpcException {
        JsonElement there = child(at, name, field);
        if (at instanceof JsonObject o) o.add(name, value);
        else if (there == null) ((JsonArray) at).add(value);
        else ((JsonArray) at).set(index((JsonArray) at, name, field), value);
    }

    private static int index(JsonArray list, String name, String field) throws RpcException {
        if (name.equals("-")) return list.size();
        if (name.matches("0|[1-9]\\d{0,8}") && Integer.parseInt(name) <= list.size()) return Integer.parseInt(name);
        throw refused("a field names no place in its list of " + list.size() + " (0 is the first, - adds one)", field);
    }
}
