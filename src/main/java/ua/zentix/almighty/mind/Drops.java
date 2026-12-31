package ua.zentix.almighty.mind;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import ua.zentix.almighty.bridge.Method;
import ua.zentix.almighty.bridge.RpcException;
import ua.zentix.almighty.platform.JsonFields;

import java.util.Map;
import java.util.function.BiPredicate;

/**
 * A mind's {@code file:<path>} drop on the paths the {@code file} tool hands to a method of their own ({@code mcp/Tools}:
 * {@code packs/<name>}, {@code client/<name>}, {@code rights/roles/<player>}, {@code rights/lifts/<kind>}, {@code rights/asked/<id>}, {@code rights/refused/<n>}): what is hidden there is
 * missing (404) whoever names it and left out of the list, as a hidden file of the tree is ({@code FileTree.hide}).
 */
public final class Drops {
    private Drops() {}

    /** Where a method's things are among the files, the parameter that names one, and the array its list answers with (null: none). */
    private record Door(String folder, String name, String list) {
        /** As a drop has it: lowercase, like every path. */
        String path(String name) {
            return folder + name.strip().toLowerCase(java.util.Locale.ROOT);
        }
    }

    private static final Map<String, Door> DOORS = Map.of(
            "pack", new Door("packs/", "name", "packs"),
            "client", new Door("client/", "name", "programs"),
            "role", new Door("rights/roles/", "player", null),
            "rights", new Door("rights/roles/", "player", "rights"),
            "grant", new Door("rights/lifts/", "kind", null),
            "asked", new Door("rights/asked/", "id", "asked"),
            "withdraw", new Door("rights/asked/", "id", null),
            "refused", new Door("rights/refused/", "n", "refused"));

    /** Holds the methods of {@code m} to the drops: {@code hidden} says whether a mind (its name) dropped a path. */
    public static void hold(Map<String, Method> m, BiPredicate<String, String> hidden) {
        DOORS.forEach((method, door) -> m.computeIfPresent(method, (k, inner) -> a -> {
            String mind = a.caller().mind();
            if (mind == null) return inner.call(a);
            String name = JsonFields.string(a.raw(), door.name());
            // A player may be named by their UUID too.
            java.util.UUID id = name == null || !door.name().equals("player") ? null : ua.zentix.almighty.platform.Uuids.parse(name.strip());
            String known = id == null ? null : ua.zentix.almighty.policy.Nodes.nameOf(id);
            if (name != null && (hidden.test(mind, door.path(name)) || known != null && hidden.test(mind, door.path(known)))) throw RpcException.notFound("No " + door.path(name));
            return door.list() == null ? inner.call(a) : inner.call(a).thenApply(o -> without(o, door, path -> hidden.test(mind, path)
                    // Who is kept from the audit's files is kept from what it says of refusals.
                    || method.equals("refused") && hidden.test(mind, "logs/almighty")));
        }));
    }

    private static JsonElement without(JsonElement answer, Door door, java.util.function.Predicate<String> hidden) {
        if (answer instanceof JsonObject o && o.get(door.list()) instanceof com.google.gson.JsonArray all) {
            com.google.gson.JsonArray seen = new com.google.gson.JsonArray();
            for (JsonElement e : all) {
                // A right names the path that ends it; one that has none is no file.
                String at = door.list().equals("rights") ? JsonFields.string(e.getAsJsonObject(), "end") : door.path(e.getAsJsonObject().get(door.name()).getAsString());
                if (at == null || !hidden.test(at.toLowerCase(java.util.Locale.ROOT))) seen.add(e);
            }
            o.add(door.list(), seen);
        }
        return answer;
    }
}
