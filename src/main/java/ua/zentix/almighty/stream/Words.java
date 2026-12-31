package ua.zentix.almighty.stream;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import com.google.gson.reflect.TypeToken;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.contents.TranslatableContents;
import ua.zentix.almighty.feed.Inbox;
import ua.zentix.almighty.platform.JsonFile;
import ua.zentix.almighty.policy.Gate.Actor;
import ua.zentix.almighty.script.Json;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;

/**
 * Whose words an event holds. The place that makes an event says it, since only it knows; whatever hands the event
 * on to a mind reads it here ({@link #of}), so a new way to a mind needs no rule of its own:
 * <ul>
 * <li>{@code untrusted}: the fields that hold free text somebody wrote; alone, their author is the event's player
 * ({@code player}, {@code uuid}), and nobody known without one;</li>
 * <li>{@code @authors}: who wrote them when that is not the event's player ({@link #by}, {@link #unknown}). Without
 * {@code untrusted} it is said of the whole event. The server's own record: readers are not shown it.</li>
 * </ul>
 * Plain tokens (ids, names of accounts, files and rules, numbers, places) are nobody's words, as a command filled from an
 * event takes them.
 */
public final class Words {
    private Words() {}

    public static final String UNTRUSTED = "untrusted";
    /** Not a name a rule's {@code when} or {@code {path}} can spell: what a rule does with an event never reads or shows it. */
    public static final String AUTHORS = "@authors";

    /** For whom the work ran whose words the event holds (their UUID, empty: nobody): with its {@code agent} and {@code scope}, who may read them. */
    private static final String FOR = "@for";

    /** The marked fields of {@code event}, the end of somebody's work, are told to them alone ({@link #anothers}). Returns it. */
    public static JsonObject readBy(JsonObject event, UUID requester) {
        event.addProperty(FOR, requester == null ? "" : requester.toString());
        return event;
    }

    /** Whether {@code event} is the end of work whose words are not this reader's: then {@link #strip} it. */
    public static boolean anothers(JsonObject event, String agent, UUID requester, String mind) {
        // A job's end kept from before this was said names nobody: the owner's alone.
        if (!(event.get(FOR) instanceof JsonPrimitive of)) return event.has(UNTRUSTED) && "job".equals(text(event, "type"));
        String person = of.getAsString();
        return !ua.zentix.almighty.policy.Gate.answers(agent, requester, mind, text(event, "agent"), person.isEmpty() ? null : UUID.fromString(person), text(event, "scope"));
    }

    private static String text(JsonObject event, String key) {
        return ua.zentix.almighty.platform.JsonFields.string(event, key);
    }

    /** {@code event} holds the words of {@code authors} (none: nobody's, nothing is said). Returns it. */
    public static JsonObject by(JsonObject event, List<Actor> authors) {
        if (!authors.isEmpty()) event.add(AUTHORS, json(authors));
        return event;
    }

    /** {@code fields} of {@code event} hold words whose author the server does not know. Returns it. */
    public static JsonObject unknown(JsonObject event, String... fields) {
        event.add(UNTRUSTED, Inbox.untrusted(fields));
        return by(event, List.of(Actor.FLOOR));
    }

    /** What a script emits: the words of {@code by}, whose script it is, and, when it holds free text, of whoever the script read it from. */
    public static JsonObject emitted(JsonObject event, Json.Read data, List<Actor> by) {
        event.add("data", data.json());
        List<Actor> authors = new ArrayList<>(by);
        if (data.words()) {
            event.add(UNTRUSTED, Inbox.untrusted("data"));
            authors.add(Actor.FLOOR);
        }
        return by(event, authors);
    }

    /** Whose words {@code event} holds now, a marked field that was taken out counting no more; an unknown author is {@link Actor#FLOOR}. */
    public static List<Actor> of(JsonObject event) {
        if (event == null || event.get(UNTRUSTED) instanceof JsonArray marked && marked.asList().stream().allMatch(f -> none(event.get(f.getAsString())))) return List.of();
        if (event.has(AUTHORS)) return actors(event.get(AUTHORS));
        if (!event.has(UNTRUSTED)) return List.of();
        if (event.get("uuid") instanceof JsonPrimitive id && event.get("player") instanceof JsonPrimitive name) {
            try {
                return List.of(new Actor(UUID.fromString(id.getAsString()), name.getAsString()));
            } catch (IllegalArgumentException notAPerson) {
                // Not a player's id: an unknown author.
            }
        }
        return List.of(Actor.FLOOR);
    }

    private static boolean none(JsonElement e) {
        return e == null || e.isJsonNull();
    }

    /** A copy of {@code event} that also holds words nobody is known to have written (a file's text). */
    public static JsonObject withUnknown(JsonObject event) {
        List<Actor> authors = new ArrayList<>(of(event));
        if (!authors.contains(Actor.FLOOR)) authors.add(Actor.FLOOR);
        JsonObject out = shown(event);
        out.remove(UNTRUSTED);
        return by(out, authors);
    }

    /** A copy of {@code event} whose {@code fields} are marked too, as words nobody is known to have written (an answer a rule kept). */
    public static JsonObject alsoUnknown(JsonObject event, java.util.Collection<String> fields) {
        List<Actor> authors = new ArrayList<>(of(event));
        if (!authors.contains(Actor.FLOOR)) authors.add(Actor.FLOOR);
        JsonObject out = new JsonObject();
        event.entrySet().forEach(e -> out.add(e.getKey(), e.getValue()));
        JsonArray marked = event.get(UNTRUSTED) instanceof JsonArray m ? m.deepCopy() : new JsonArray();
        fields.stream().filter(event::has).forEach(marked::add);
        out.add(UNTRUSTED, marked);
        return by(out, authors);
    }

    /** {@code event} as a reader gets it, without the server's record of the authors: itself when it has none, else a copy. */
    public static JsonObject shown(JsonObject event) {
        if (!event.has(AUTHORS) && !event.has(FOR)) return event;
        JsonObject out = new JsonObject();
        event.entrySet().forEach(e -> {
            if (!e.getKey().equals(AUTHORS) && !e.getKey().equals(FOR)) out.add(e.getKey(), e.getValue());
        });
        return out;
    }

    /** Takes what somebody wrote out of {@code event}: what is left is the server's own. */
    public static void strip(JsonObject event) {
        event.remove(AUTHORS);
        event.remove(FOR);
        if (event.remove(UNTRUSTED) instanceof JsonArray marked) marked.forEach(field -> event.remove(field.getAsString()));
    }

    /** Whether nobody wrote {@code text}: the game's own line, with nothing filled in. */
    public static boolean fixed(Component text) {
        return text.getContents() instanceof TranslatableContents t && t.getArgs().length == 0 && text.getSiblings().isEmpty();
    }

    private static final TypeToken<List<Actor>> ACTORS = new TypeToken<>() {};

    /** Actors as they are kept on an event. */
    private static JsonArray json(List<Actor> list) {
        JsonArray out = JsonFile.GSON.toJsonTree(list, ACTORS.getType()).getAsJsonArray();
        // Nearly every event has authors, and nearly none of them a limit: not said, as an absent one reads the same.
        for (JsonElement actor : out) if (actor.getAsJsonObject().getAsJsonArray("drop").isEmpty()) actor.getAsJsonObject().remove("drop");
        return out;
    }

    private static List<Actor> actors(JsonElement e) {
        return e instanceof JsonArray a ? JsonFile.GSON.fromJson(a, ACTORS) : List.of();
    }
}
