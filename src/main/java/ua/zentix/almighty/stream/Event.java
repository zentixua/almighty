package ua.zentix.almighty.stream;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import java.nio.charset.StandardCharsets;
import java.util.Locale;

/**
 * One kept event: its line as it stands on disk, and what a search asks of it. The line and not the parsed tree, which
 * takes eight times the memory (a {@code JsonObject} spends some 100 bytes on each field): fifty thousand events are kept,
 * and few are ever read again. {@code stream} is the stream's name in lowercase, as streams are told apart.
 */
record Event(long seq, long time, String stream, byte[] line) {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().serializeNulls().create();

    /** {@code event}, stamped with its seq, time and stream. */
    static Event of(JsonObject event) {
        return new Event(event.get("seq").getAsLong(), event.get("time").getAsLong(), key(event.get("stream").getAsString()).intern(),
                GSON.toJson(event).getBytes(StandardCharsets.UTF_8));
    }

    /** An event as it was read from disk; not JSON, or without its stamps: a {@code RuntimeException}. */
    static Event of(String line) {
        JsonObject event = JsonParser.parseString(line).getAsJsonObject();
        return new Event(event.get("seq").getAsLong(), event.get("time").getAsLong(), key(event.get("stream").getAsString()).intern(),
                line.getBytes(StandardCharsets.UTF_8));
    }

    /** The event itself, the reader's own copy. */
    JsonObject read() {
        return JsonParser.parseString(new String(line, StandardCharsets.UTF_8)).getAsJsonObject();
    }

    static String key(String stream) {
        return stream.toLowerCase(Locale.ROOT);
    }
}
