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
 * C→S hello {ui_version, features: ["voice", "status", "compose"]}
 * S→C welcome {ui_version, features: {voice: {provider, minutes_left, max_seconds} | null, voice_off?: reason}}
 *     (sent again whenever voice turns on or off for the player: the key set or cleared, voice enabled or disabled)
 * C→S ask {text, via: "voice" | "box"}           S→C ask.result {ok, refusal?, via}
 * S→C compose {max}                              (open the long-text box: {@code /gm} alone, on 1.21.1)
 * C→S voice.token {n}                            S→C voice.token_result {n, token, provider, model, expires_ms, max_seconds} | {n, refusal}
 * C→S voice.used {n, seconds, first_partial_ms, outcome, text_length}
 * </pre>
 * {@code n} is the client's utterance number: a token result and a usage report belong to that utterance only.
 * <pre>
 * </pre>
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
    /** The client feature (in {@code hello}) that opens the long-text box when told {@code compose}. */
    public static final String FEATURE_COMPOSE = "compose";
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
        JsonElement root;
        try {
            root = JsonParser.parseString(text);
        } catch (JsonParseException | IllegalStateException e) {
            throw new Malformed("not JSON");
        }
        if (root == null || !root.isJsonObject()) throw new Malformed("not an object");
        JsonObject o = root.getAsJsonObject();
        JsonElement type = o.get("type");
        if (type == null || !type.isJsonPrimitive() || !type.getAsJsonPrimitive().isString() || type.getAsString().isEmpty()) {
            throw new Malformed("no type");
        }
        return new Message(type.getAsString(), o);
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
        JsonObject o = new JsonObject();
        o.addProperty("ui_version", UI_VERSION);
        JsonObject f = new JsonObject();
        f.add("voice", voice == null ? com.google.gson.JsonNull.INSTANCE : voice);
        if (voice == null && off != null) f.addProperty("voice_off", off);
        o.add("features", f);
        return emit(WELCOME, o);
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
