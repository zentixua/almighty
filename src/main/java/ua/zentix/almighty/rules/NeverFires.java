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

    /** Refuses {@code decl} on {@code trigger} for what is known beforehand. */
    static void check(Trigger trigger, Declarative.Decl decl, Caller caller) throws RpcException {
        Set<String> asked = new LinkedHashSet<>();
        for (Declarative.Action a : decl.then().questions()) Declarative.named(a.text()).forEach(asked::add);
        asked = absent(trigger, decl, asked);
        if (!asked.isEmpty()) throw RpcException.badRequest("then: if: " + lacks(trigger, decl, asked));
        Set<String> absent = absent(trigger, decl, decl.when().paths());
        if (!absent.isEmpty() && !decl.when().mayHold(absent::contains)) throw RpcException.badRequest("when never holds: " + lacks(trigger, decl, absent));
        for (Declarative.Action a : decl.actions("say")) says(a.deliveries(), caller);
    }

    /** Those of {@code paths} that can never be there: loader events, times and ticks have the fields of their type, a rule the files it names. */
    private static Set<String> absent(Trigger trigger, Declarative.Decl decl, Set<String> paths) {
        Set<String> out = new LinkedHashSet<>(), below = null, has = has(trigger);
        for (String path : paths) {
            String[] parts = path.split("\\.");
            // Without files of its own a rule's files.<name> is a field of the event as any other.
            if (!decl.files().isEmpty() && Declarative.ofFile(path)) {
                if (parts.length < 2 || !decl.files().containsKey(parts[1])) out.add(path);
                continue;
            }
            if (has == null || has.contains(parts[0]) || parts[0].equals(Words.UNTRUSTED)) continue;
            if (below == null) below = trigger instanceof Trigger.Bus b ? ua.zentix.almighty.platform.Platform.get().events().fieldsBelow(b.event()) : Set.of();
            if (!below.contains(parts[0])) out.add(path);
        }
        return out;
    }

    /** The fields of the trigger's events, or null when they may hold anything. */
    private static Set<String> has(Trigger trigger) {
        return switch (trigger) {
            case Trigger.Bus b -> {
                try {
                    yield ua.zentix.almighty.platform.Platform.get().events().fields(b.event());
                } catch (LinkageError | RuntimeException e) {
                    // Its getters name a class that is not here.
                    yield null;
                }
            }
            case Trigger.Clock c -> Set.of("type", "time", "scheduled", "missed");
            case Trigger.Ticks t -> Set.of("type", "tick");
            case Trigger.Becomes b -> !b.says() ? Set.of("type") : Set.of("type", "player", "uuid", "x", "y", "z", "dimension");
            case Trigger.DayTime d -> Set.of("type", "time", "day");
            // What a stream's events hold is whoever appends them's to say: see note.
            case Trigger.Stream s -> null;
        };
    }

    private static String lacks(Trigger trigger, Declarative.Decl decl, Set<String> absent) {
        List<String> files = decl.files().isEmpty() ? List.of() : absent.stream().filter(Declarative::ofFile).toList();
        if (!files.isEmpty()) return "files names no " + String.join(", ", files) + "; it has " + String.join(", ", decl.files().keySet());
        String what = trigger instanceof Trigger.Bus b ? b.event().name() : trigger instanceof Trigger.Clock ? "a clock" : trigger instanceof Trigger.Ticks ? "tick:<n>" : trigger instanceof Trigger.DayTime ? "time:<ticks>" : "becomes:";
        return what + " has no field " + String.join(", ", absent) + "; it has " + String.join(", ", new TreeSet<>(has(trigger)).stream().limit(NAMED).toList())
                + (absent.stream().anyMatch(Declarative::ofFile) ? " (a file the rule reads is named in files: {\"<name>\": \"<path>\"})" : "");
    }

    /** The deliveries as {@code say} takes them, an address filled from fields standing for any it may become. */
    private static void says(JsonArray given, Caller caller) throws RpcException {
        JsonObject p = new JsonObject();
        JsonArray probe = given.deepCopy();
        for (JsonElement e : probe) {
            JsonObject d = e.getAsJsonObject();
            String to = d.get("to").getAsString();
            // A selector's parts take words and numbers, each its own: what a field makes of one is known at the fire.
            if (Declarative.hasFields(to)) d.addProperty("to", to.startsWith("{") || to.startsWith("to/@") && !to.startsWith("to/@near(") ? "to/@all" : Declarative.filledWith(to, "1"));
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
     * What to tell whoever makes a rule whose {@code when} names fields that are never there though it can hold without them, or,
     * on a stream, that no event kept there has, as {@code reader} (theirs) sees them, when it cannot; null when there is nothing to tell.
     */
    public static String note(Streams streams, RuleSpec spec, Streams.Reader reader) throws RpcException {
        Set<String> never = absent(spec.trigger(), spec.decl(), spec.decl().when().paths());
        if (!never.isEmpty()) return "when: " + lacks(spec.trigger(), spec.decl(), never) + ": it is decided without that";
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
        if (missing.isEmpty() || met[0] == 0 || spec.decl().when().mayHold(missing::contains)) return null;
        return "when: none of the " + met[0] + " events on " + s.pattern() + " so far has " + String.join(", ", missing)
                + ": if that is a slip, the rule never fires (events shows what they hold)";
    }
}
