package ua.zentix.almighty.ui;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParseException;
import com.google.gson.JsonParser;

import java.util.List;

/**
 * Messages of the optional client part on the payload channel {@value #CHANNEL}: one JSON object per payload, its
 * {@code type} beside its fields. The loader channel's version ({@value #CHANNEL_VERSION}) never changes: a client
 * and server of different releases still connect, and what each understands is agreed in our own {@code hello}
 * ({@code ui_version}, {@code features}). Unknown types and fields are ignored; a malformed message is dropped.
 * Plain Java: unit-tested without the game.
 *
 * <pre>
 * C→S hello {ui_version, features: ["voice", "status", "compose", "program"]}
 * S→C welcome {ui_version, features: {voice: {provider, minutes_left, max_seconds} | null, voice_off?: reason}}
 *     (sent again whenever voice turns on or off for the player: the key set or cleared, voice enabled or disabled)
 * C→S ask {text, via: "voice" | "box"}           S→C ask.result {ok, refusal?, via}
 * S→C compose {max}                              (open the long-text box: {@code /gm} alone, on 1.21.1)
 * C→S voice.token {n}                            S→C voice.token_result {n, token, provider, model, expires_ms, max_seconds} | {n, refusal}
 * C→S voice.used {n, seconds, first_partial_ms, outcome, text_length}
 * S→C welcome {..., features: {..., seen: true}}  (the server keeps the record {@code seen/<player>})
 * C→S seen {row, hidden?: {<why>: [of what]}}  (each span: {@code diagnose/Span}, {@code diagnose/Hidden})
 * </pre>
 * {@code n} is the client's utterance number: a token result and a usage report belong to that utterance only.
 *
 * <p>Programs on the client (feature {@code program}; {@code client/program/}):
 * <pre>
 * S→C program.put {name, rev, code, data}        S→C program.data {name, patch}      S→C program.stop {name}
 * S→C program.run {id, code}                     (once; answered by program.result)
 * C→S program.event {name, event}                (what it emits; a console.log line is the event {log: "..."})
 * C→S program.state {name, rev, state: "running" | "ended", reason?, note?,
 *                    page?: {state: "seen" | "empty" | "closed" | "hidden", place: "window" | "hud" | "world" | "hidden", size, visible, body: [w, h],
 *                    pictures?: [{picture, reason}]}}   (all that are not shown now; alone when only they changed)
 *                    ("running" again: something new about its page, which "closed" says showed nothing in a window, or another note)
 * C→S program.result {id, value | error, log?: [lines]}
 * C→S media.get {path, at, have?}                (a file under media/ from byte {@code at} on; {@code have}: its hash alone, to compare)
 * S→C media.part {path, at, sha, size, data, limited?}   (data: base64; limited: not for every program)   | {path, sha} | {path, error}
 * S→C media.changed {path?}                      (this one is another now, or any may be: ask again for what is held)
 * C→S media.put {id, path, size, readers?, name, rev | run}   (a program, or a run by its id, has a file of so many bytes for the server)
 * S→C media.want {id, at, most}                  (its bytes from {@code at} on, at most so many: nothing comes unasked)
 * C→S media.data {id, at, data}  | {id, error}   (data: base64; one for each question)
 * S→C media.done {id, file}  | {id, error}       (what was written, as a file write answers it)
 * </pre>
 * A message longer than one payload travels in pieces ({@link #pieces}, {@link Pieces}); every other one as it is.
 */
public final class UiProtocol {
    /** The payload channel; registered optional, so vanilla clients and servers without the mod connect. */
    public static final String CHANNEL = "almighty:ui";
    /** Frozen forever: compatibility goes in {@code hello}'s {@code ui_version}. */
    public static final String CHANNEL_VERSION = "1";
    /** This release's message set. */
    public static final int UI_VERSION = 1;
    /** Longest payload text either side accepts (characters; a token result is well under 1 KB). */
    public static final int MAX_CHARS = 8192;
    /**
     * Longest text a player may send through {@code ask}: a full 60-second utterance with room to spare. Not the chat box's
     * 256 (a typed line's limit is the client's, not ours): on 06.12 a minute of speech was cut to its first 255
     * characters (B14). Well under {@link #MAX_CHARS}.
     */
    public static final int MAX_ASK = 2000;

    public static final String HELLO = "hello";
    public static final String WELCOME = "welcome";
    public static final String ASK = "ask";
    public static final String ASK_RESULT = "ask.result";
    public static final String VOICE_TOKEN = "voice.token";
    public static final String VOICE_TOKEN_RESULT = "voice.token_result";
    public static final String VOICE_USED = "voice.used";
    public static final String COMPOSE = "compose";
    public static final String HOST = "host";
    public static final String HOST_MISSING = "missing", HOST_STARTING = "starting", HOST_ENDED = "ended", HOST_CONNECTED = "connected";
    /** The client's span of its player's game, and the server's feature that takes it. */
    public static final String SEEN = "seen";
    /** The client feature (in {@code hello}) that opens the long-text box when told {@code compose}. */
    public static final String FEATURE_COMPOSE = "compose";
    /** The client feature that runs programs, and their messages. */
    public static final String FEATURE_PROGRAM = "program";
    public static final String PROGRAM_PUT = "program.put", PROGRAM_DATA = "program.data", PROGRAM_STOP = "program.stop",
            PROGRAM_RUN = "program.run", PROGRAM_EVENT = "program.event", PROGRAM_STATE = "program.state", PROGRAM_RESULT = "program.result";
    public static final String MEDIA_GET = "media.get", MEDIA_PART = "media.part", MEDIA_CHANGED = "media.changed";
    /** The same the other way: a program's file, which the server asks for part by part. */
    public static final String MEDIA_PUT = "media.put", MEDIA_WANT = "media.want", MEDIA_DATA = "media.data", MEDIA_DONE = "media.done";
    public static final String STATE_RUNNING = "running", STATE_ENDED = "ended";
    /** Longest message in pieces, characters: a program with its data to a client, and what a client may send back. */
    public static final int MAX_TO_CLIENT = 1 << 20, MAX_TO_SERVER = 1 << 16;
    /**
     * Bytes of one part of a file on its way up: what the player does waits behind it on the line, measured over a throttled one
     * (20 ms each way) 0.17 s at the most at 10 Mbit/s up, 0.25 s at 5, 0.6 s at 2, and no more however long the file is.
     * And the longest message that brings it.
     */
    public static final int UP_PART = 128 << 10, MAX_PART_MESSAGE = UP_PART * 4 / 3 + 1024;
    /** Deepest nesting of what is read ({@link #json}): Gson writes and copies by recursion, so a deeper one could end the thread that handles it. */
    public static final int MAX_DEPTH = 100;
    /** {@code ask}'s {@code via}: spoken (voice) or written in the long-text box. */
    public static final String VIA_VOICE = "voice", VIA_BOX = "box";

    private UiProtocol() {}

    /** A malformed payload: not JSON, not an object, no type, or too long. */
    public static final class Malformed extends Exception {
        public Malformed(String why) {
            super(why);
        }
    }

    /** One message: its type and the whole object (fields beside {@code type}). */
    public record Message(String type, JsonObject body) {
        /** A string field, or null when absent or not a string. */
        public String string(String key) {
            JsonElement e = body.get(key);
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isString() ? e.getAsString() : null;
        }

        /** A number field, or {@code fallback} when absent or not a number. */
        public double number(String key, double fallback) {
            JsonElement e = body.get(key);
            return e != null && e.isJsonPrimitive() && e.getAsJsonPrimitive().isNumber() ? e.getAsDouble() : fallback;
        }

        /** An object field, or null. */
        public JsonObject object(String key) {
            JsonElement e = body.get(key);
            return e != null && e.isJsonObject() ? e.getAsJsonObject() : null;
        }
    }

    public static Message parse(String text) throws Malformed {
        if (text == null || text.isEmpty()) throw new Malformed("empty");
        if (text.length() > MAX_CHARS) throw new Malformed("too long");
        return read(text);
    }

    private static Message read(String text) throws Malformed {
        JsonElement root = json(text);
        if (root == null || !root.isJsonObject()) throw new Malformed("not an object");
        JsonObject o = root.getAsJsonObject();
        JsonElement type = o.get("type");
        if (type == null || !type.isJsonPrimitive() || !type.getAsJsonPrimitive().isString() || type.getAsString().isEmpty()) {
            throw new Malformed("no type");
        }
        return new Message(type.getAsString(), o);
    }

    /**
     * Reads JSON that may come from a hostile side: strictly, and nested at most {@link #MAX_DEPTH} deep. The depth is counted
     * on the parser's own tokens before anything is built; {@link JsonParser} alone is lenient and has no bound.
     */
    public static JsonElement json(String text) throws Malformed {
        try (com.google.gson.stream.JsonReader in = new com.google.gson.stream.JsonReader(new java.io.StringReader(text))) {
            int depth = 0;
            do {
                switch (in.peek()) {
                    case BEGIN_ARRAY -> {
                        in.beginArray();
                        depth++;
                    }
                    case BEGIN_OBJECT -> {
                        in.beginObject();
                        depth++;
                    }
                    case END_ARRAY -> {
                        in.endArray();
                        depth--;
                    }
                    case END_OBJECT -> {
                        in.endObject();
                        depth--;
                    }
                    case NAME -> in.nextName();
                    case BOOLEAN -> in.nextBoolean();
                    case NULL -> in.nextNull();
                    default -> in.nextString();
                }
                if (depth > MAX_DEPTH) throw new Malformed("nested too deep");
            } while (depth > 0);
            if (in.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) throw new Malformed("not JSON");
            return JsonParser.parseString(text);
        } catch (java.io.IOException | JsonParseException | IllegalStateException e) {
            throw new Malformed("not JSON");
        }
    }

    /** A piece with more to come, and the last piece: a payload's first character. A whole message begins with its brace. */
    private static final char MORE = '+', LAST = '=';

    static boolean isPiece(String payload) {
        return !payload.isEmpty() && (payload.charAt(0) == MORE || payload.charAt(0) == LAST);
    }

    static boolean isLast(String payload) {
        return payload.charAt(0) == LAST;
    }

    /** The payloads of one message, in order: itself, or its pieces of at most {@link #MAX_CHARS}. */
    public static List<String> pieces(String message) {
        if (message.length() <= MAX_CHARS) return List.of(message);
        List<String> out = new java.util.ArrayList<>();
        for (int at = 0; at < message.length(); ) {
            int to = Math.min(message.length(), at + MAX_CHARS - 1);
            // Each payload is UTF-8 of its own: half a surrogate pair would be lost.
            if (to < message.length() && Character.isHighSurrogate(message.charAt(to - 1))) to--;
            out.add((to == message.length() ? LAST : MORE) + message.substring(at, to));
            at = to;
        }
        return out;
    }

    /** One connection's messages out of its payloads: pieces put together again, at most {@code max} characters. One thread. */
    public static final class Pieces {
        private final int max;
        private StringBuilder open;
        private boolean lost;

        public Pieces(int max) {
            this.max = max;
        }

        /** The message this payload completes; null while more is to come. One too long is dropped whole, at its last piece. */
        public Message add(String payload) throws Malformed {
            char first = payload == null || payload.isEmpty() ? 0 : payload.charAt(0);
            if (first != MORE && first != LAST) return parse(payload);
            if (open == null) open = new StringBuilder();
            lost |= open.length() + payload.length() - 1 > max;
            if (lost) open.setLength(0);
            else open.append(payload, 1, payload.length());
            if (first == MORE) return null;
            String text = open.toString();
            boolean dropped = lost;
            open = null;
            lost = false;
            if (dropped) throw new Malformed("too long");
            return read(text);
        }
    }

    /** The payload text of a message: {@code type} first, then the fields. */
    public static String emit(String type, JsonObject fields) {
        JsonObject o = new JsonObject();
        o.addProperty("type", type);
        if (fields != null) for (var e : fields.entrySet()) if (!e.getKey().equals("type")) o.add(e.getKey(), e.getValue());
        return o.toString();
    }

    public static String hello(List<String> features) {
        JsonObject o = new JsonObject();
        o.addProperty("ui_version", UI_VERSION);
        JsonArray f = new JsonArray();
        features.forEach(f::add);
        o.add("features", f);
        return emit(HELLO, o);
    }

    /** {@code voice}: the voice feature for this player, or null when the server offers none. */
    public static String welcome(JsonObject voice) {
        return welcome(voice, null);
    }

    /** As {@link #welcome(JsonObject)}, with why voice is off ({@code no_key}, {@code disabled}, {@code rights} …) when it is. */
    public static String welcome(JsonObject voice, String off) {
        return welcome(voice, off, false);
    }

    /** And whether the server keeps a record of what the player's game is like. */
    public static String welcome(JsonObject voice, String off, boolean seen) {
        JsonObject o = new JsonObject();
        o.addProperty("ui_version", UI_VERSION);
        JsonObject f = new JsonObject();
        f.add("voice", voice == null ? com.google.gson.JsonNull.INSTANCE : voice);
        if (voice == null && off != null) f.addProperty("voice_off", off);
        if (seen) f.addProperty(SEEN, true);
        o.add("features", f);
        return emit(WELCOME, o);
    }

    /** To a server's owner: how its game master stands ({@code HOST_*}), and what its host said last. */
    public static String host(String state, String detail) {
        JsonObject o = new JsonObject();
        o.addProperty("state", state);
        if (!detail.isEmpty()) o.addProperty("detail", detail);
        return emit(HOST, o);
    }

    public static String ask(String text, String via) {
        JsonObject o = new JsonObject();
        o.addProperty("text", text);
        o.addProperty("via", via);
        return emit(ASK, o);
    }

    public static String askResult(String refusal) {
        return askResult(refusal, VIA_VOICE);
    }

    /** The answer to an {@code ask}, naming its {@code via} so the client tells the box's result apart from voice's. */
    public static String askResult(String refusal, String via) {
        JsonObject o = new JsonObject();
        o.addProperty("ok", refusal == null);
        if (refusal != null) o.addProperty("refusal", refusal);
        o.addProperty("via", via);
        return emit(ASK_RESULT, o);
    }

    /** Open the long-text box, at most {@code max} characters. */
    public static String compose(int max) {
        JsonObject o = new JsonObject();
        o.addProperty("max", max);
        return emit(COMPOSE, o);
    }

    /** The features a {@code hello} lists (unknown ones included; a missing or malformed list: none). */
    public static java.util.Set<String> features(Message hello) {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (hello.body().get("features") instanceof JsonArray a) {
            for (JsonElement e : a) if (e.isJsonPrimitive() && e.getAsJsonPrimitive().isString()) out.add(e.getAsString());
        }
        return out;
    }

    public static String voiceToken(long n) {
        JsonObject o = new JsonObject();
        o.addProperty("n", n);
        return emit(VOICE_TOKEN, o);
    }

    public static String tokenResult(long n, String token, String provider, String model, long expiresMs, int maxSeconds) {
        JsonObject o = new JsonObject();
        o.addProperty("n", n);
        o.addProperty("token", token);
        o.addProperty("provider", provider);
        o.addProperty("model", model);
        o.addProperty("expires_ms", expiresMs);
        o.addProperty("max_seconds", maxSeconds);
        return emit(VOICE_TOKEN_RESULT, o);
    }

    /** A refused token request: {@code reason} is a short key the client translates ({@code almighty.voice.refused.<reason>}). */
    public static String tokenRefused(long n, String reason) {
        JsonObject o = new JsonObject();
        o.addProperty("n", n);
        o.addProperty("refusal", reason);
        return emit(VOICE_TOKEN_RESULT, o);
    }

    public static String voiceUsed(long n, double seconds) {
        return voiceUsed(n, seconds, -1, null, 0);
    }

    /** {@code firstPartialMs}: from the start to the first words back, -1 if none; {@code outcome}: sent, cancelled, error:<key>. */
    public static String voiceUsed(long n, double seconds, long firstPartialMs, String outcome, int textLength) {
        JsonObject o = new JsonObject();
        o.addProperty("n", n);
        o.addProperty("first_partial_ms", firstPartialMs);
        if (outcome != null) o.addProperty("outcome", outcome);
        o.addProperty("text_length", textLength);
        o.addProperty("seconds", Math.round(seconds * 10) / 10.0);
        return emit(VOICE_USED, o);
    }

    /** Reasons a server gives for voice being off; any other is shown as {@code unavailable}. */
    public static final java.util.Set<String> OFF_REASONS = java.util.Set.of("no_key", "disabled", "rights", "unavailable");

    /**
     * The translation key a client shows when the talk key is pressed but voice is off: {@code welcome} is the
     * server's last welcome, or null when none came (a server without Almighty, or without its channel).
     */
    public static String offKey(Message welcome) {
        if (welcome == null) return "almighty.voice.off.no_server";
        JsonObject f = welcome.object("features");
        String reason = ua.zentix.almighty.platform.JsonFields.string(f, "voice_off", "unavailable");
        return "almighty.voice.off." + (OFF_REASONS.contains(reason) ? reason : "unavailable");
    }

    /** The utterance number of a voice message: a whole number from 0, else -1 (never matches a reservation). */
    public static long utterance(Message m) {
        double n = m.number("n", -1);
        return n >= 0 && n <= 1e15 && n == Math.floor(n) ? (long) n : -1;
    }

    /**
     * A message written in the long-text box (the client's on 1.21.1, the vanilla dialog's on 26.x): line breaks kept
     * as {@code \n} (the Unicode line and paragraph separators too: Gson would write each as six characters) (the box is where a long, structured request is written), every other control character and § a
     * space, outer blanks stripped; null if empty or null. Its length is not checked here ({@link #MAX_ASK} is the
     * caller's: a longer text is refused whole, never cut).
     */
    public static String longText(String t) {
        if (t == null) return null;
        String s = t.replace("\r\n", "\n").replace('\r', '\n').replace('\u2028', '\n').replace('\u2029', '\n').replace('§', ' ');
        StringBuilder out = new StringBuilder(s.length());
        s.codePoints().forEach(c -> out.appendCodePoint(c != '\n' && Character.isISOControl(c) ? ' ' : c));
        String r = out.toString().strip();
        return r.isEmpty() ? null : r;
    }

    /** Why a long-text box's message cannot go ({@code empty}, {@code too_long} past {@link #MAX_ASK}), or null. */
    public static String longTextRefusal(String raw) {
        String text = longText(raw);
        if (text == null) return "empty";
        return text.length() > MAX_ASK ? "too_long" : null;
    }

    /** The text of an {@code ask}, stripped of control characters and outer blanks; null if empty or not a string. */
    public static String askText(Message m) {
        String t = m.string("text");
        if (t == null) return null;
        // A § becomes a space (a transcript's words stay as heard), not a hidden code.
        String s = ua.zentix.almighty.platform.PlainText.noControls(t.replace('§', ' ')).strip().replaceAll("\\s+", " ");
        return s.isEmpty() ? null : s;
    }
}
