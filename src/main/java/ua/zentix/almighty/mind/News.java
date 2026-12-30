package ua.zentix.almighty.mind;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.scope.ScopePaths;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;

import java.util.List;
import java.util.function.Consumer;

/**
 * The one routing point for changes the server made to a mind's work by itself. An event on any stream that carries
 * {@code unasked: true} and a {@code scope} (marked at its source: a rule turned off or failing, work held for a lost
 * right, a rule resumed, a job that ended with no call waiting, a bot the server removed) goes to the live mind whose
 * tree holds that scope, as a note on {@code mind/<m>} carrying nobody's authority: so without the fields its {@code
 * untrusted} marker lists, which may quote somebody's words ({@code events} shows them). Replies to calls and planned
 * ends carry no mark, so they make no note. Any thread (the streams' listener).
 */
final class News implements Consumer<JsonObject> {
    private static final Logger LOG = LoggerFactory.getLogger(News.class);
    private final Minds minds;

    News(Minds minds) {
        this.minds = minds;
    }

    @Override
    public void accept(JsonObject event) {
        if (!(event.get("unasked") instanceof JsonPrimitive u) || !u.isBoolean() || !u.getAsBoolean()) return;
        try {
            route(event);
        } catch (RuntimeException ex) {
            // Never into the appender's bookkeeping (a rule turning off, a job ending): the note is lost, said in the log.
            LOG.warn("Almighty: routing a server change to its mind: {}", ex.toString());
        }
    }

    private void route(JsonObject e) {
        String scope = text(e, "scope"), mind = ScopePaths.mind(scope);
        if (mind == null || !minds.isLive(mind)) return;
        JsonObject event = e.deepCopy();
        event.remove("unasked");
        Words.strip(event);
        JsonObject note = new JsonObject();
        note.addProperty("type", "note");
        note.addProperty("origin", "note");
        note.addProperty("text", "Your work changed while no call of yours waited for it (" + said(event, scope) + ")");
        note.add("event", event);
        // Nobody wrote it: no actor rides on it, so the mind's owner stands (as for a timer or the server's own rule).
        minds.note(mind, Streams.Source.SERVER, note, List.of());
    }

    /**
     * What an unasked event says, from its own fields with no per-type table: the type's head and the subject ({@code
     * name}, else the field named after the head: {@code job}, {@code rule}, {@code bot}; a head with no field of its
     * own and a {@code kind} and {@code id}, as {@code work.held}: that kind and id), the {@code change} it belongs to
     * (what the call that started it answered with), the scope, what happened ({@code state}, else {@code event}, else
     * the type's tail), then {@code reason} or {@code error} and its {@code line}. "rule chaos-autopilot in …/worker
     * off: 203.8 ms over 20 ticks", "job 38 in …/surprise-nuke failed: NullPointerException … (line 5)".
     */
    static String said(JsonObject event, String scope) {
        String type = first(text(event, "type"), "event");
        int dot = type.indexOf('.');
        String head = dot < 0 ? type : type.substring(0, dot);
        String subject;
        if (!event.has(head) && text(event, "kind") != null && text(event, "id") != null) {
            // Work of some kind (work.held: kind and id, its name the person's): the work, not the person.
            head = text(event, "kind");
            subject = text(event, "id");
        } else {
            subject = first(text(event, "name"), text(event, head));
        }
        String what = first(text(event, "state"), text(event, "event"));
        if (what == null && dot >= 0) what = type.substring(dot + 1);
        String why = first(text(event, "reason"), text(event, "error"));
        String line = text(event, "line");
        String change = text(event, "change");
        StringBuilder out = new StringBuilder(head);
        if (subject != null) out.append(' ').append(subject);
        if (change != null) out.append(" of change ").append(change);
        out.append(" in ").append(scope);
        if (what != null) out.append(' ').append(what);
        if (why != null) out.append(": ").append(why);
        if (line != null) out.append(" (line ").append(line).append(')');
        return out.toString();
    }

    private static String first(String a, String b) {
        return a != null ? a : b;
    }

    /** A field as text when it is a string or number, else null. */
    private static String text(JsonObject o, String key) {
        return o.get(key) instanceof JsonPrimitive p && !p.isBoolean() ? p.getAsString() : null;
    }
}
