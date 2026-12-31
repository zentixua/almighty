package ua.zentix.almighty.rules;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.act.Deliveries;
import ua.zentix.almighty.bridge.Args;
import ua.zentix.almighty.bridge.Caller;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.query.Fields;
import ua.zentix.almighty.stream.Streams;
import ua.zentix.almighty.stream.Words;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.TreeSet;

/**
 * What of a rule can never come true, said as it is made: a {@code when} on a field its event does not have, a {@code say}
 * that would be refused at every fire. Asked of a rule somebody gives, never of a saved one, which goes on as it was. Off the server thread.
 */
public final class NeverFires {
    /** Fields named in a refusal. */
    private static final int NAMED = 40;

    private NeverFires() {}

    /** Refuses {@code decl} on {@code trigger} for what is known beforehand: loader events, times and ticks have fields of their type. */
    static void check(Trigger trigger, Declarative.Decl decl, Caller caller) throws RpcException {
        for (String path : decl.when().paths()) {
            // Without files of its own a rule's files.<name> is a field of the event as any other.
            if (decl.files().isEmpty() || !Declarative.ofFile(path) || decl.files().containsKey(path.split("\\.")[1])) continue;
            throw RpcException.badRequest("when: " + path + ": files names no such file; it has " + String.join(", ", decl.files().keySet()));
        }
        Set<String> has = switch (trigger) {
            case Trigger.Bus b -> ua.zentix.almighty.platform.Platform.get().events().fields(b.event());
            case Trigger.Clock c -> Set.of("type", "time", "scheduled", "missed");
            case Trigger.Ticks t -> Set.of("type", "tick");
            // What a stream's events hold is whoever appends them's to say: see note.
            case Trigger.Stream s -> null;
        };
        if (has != null) {
            for (String field : decl.asked()) {
                if (has.contains(field) || field.equals(Words.UNTRUSTED)) continue;
                if (trigger instanceof Trigger.Bus b && ua.zentix.almighty.platform.Platform.get().events().subtypeHas(b.event(), field)) continue;
                String what = trigger instanceof Trigger.Bus b ? b.event().name() : trigger instanceof Trigger.Clock ? "a clock" : "tick:<n>";
                throw RpcException.badRequest("when: " + what + " has no field " + field + "; it has "
                        + String.join(", ", new TreeSet<>(has).stream().limit(NAMED).toList())
                        + (field.equals(Declarative.FILES) ? " (a file the rule reads is named in files: {\"<name>\": \"<path>\"})" : ""));
            }
        }
        for (Declarative.Action a : decl.actions("say")) says(a.deliveries(), caller);
    }

    /** The deliveries as {@code say} takes them, an address filled from fields standing for any it may become. */
    private static void says(JsonArray given, Caller caller) throws RpcException {
        JsonObject p = new JsonObject();
        JsonArray probe = given.deepCopy();
        for (JsonElement e : probe) {
            JsonObject d = e.getAsJsonObject();
            String to = d.get("to").getAsString();
            if (Declarative.hasFields(to)) d.addProperty("to", to.startsWith("{") ? "to/@all" : Declarative.filledWith(to, "1"));
        }
        p.add("deliveries", probe);
        try {
            Deliveries.parse(new Args(p, caller));
        } catch (RpcException e) {
            if (e.status() != 400) throw e;
            throw RpcException.badRequest("then: say: " + e.getMessage());
        }
    }

    /**
     * What to tell whoever makes a rule on a stream whose {@code when} names fields that no event kept there has, as {@code reader}
     * (theirs) sees them; null when every field was met, or no event came yet.
     */
    public static String note(Streams streams, RuleSpec spec, Streams.Reader reader) throws RpcException {
        if (!(spec.trigger() instanceof Trigger.Stream s)) return null;
        Set<String> missing = new LinkedHashSet<>(spec.decl().when().paths());
        missing.removeIf(p -> !spec.decl().files().isEmpty() && Declarative.ofFile(p) || p.split("\\.", 2)[0].equals(Words.UNTRUSTED));
        if (missing.isEmpty()) return null;
        String kind = s.pattern().split("/", 2)[0];
        int[] met = {0};
        try {
            streams.read(List.of(s.pattern().replaceAll("\\{[a-z0-9_]+}", "*"), kind), 0, 1, 0, e -> {
                JsonObject seen = s.match(Trigger.Stream.names(e)) == null ? null : reader.view(e);
                if (seen == null) return null;
                met[0]++;
                JsonObject f = Rules.fields(seen, s.match(Trigger.Stream.names(e)));
                missing.removeIf(p -> Fields.at(f, p) != null);
                return missing.isEmpty() ? seen : null;
            });
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw RpcException.unavailable("The bridge is stopping");
        }
        if (missing.isEmpty() || met[0] == 0) return null;
        return "when: none of the " + met[0] + " events on " + s.pattern() + " so far has " + String.join(", ", missing)
                + ": if that is a slip, the rule never fires (events shows what they hold)";
    }
}
