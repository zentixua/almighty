package ua.zentix.almighty.scope;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

/**
 * Work held because its principal lost a right it needs (06.12 P1): a rule whose creator, or a build whose requester,
 * no longer holds what it encodes waits in place instead of acting above them or ending. It goes on by itself once
 * their rights come back (each artifact re-checks them where it acts), or when someone whose own rights cover it
 * adopts it ({@code /gm adopt <scope>}). The person and the server's owners and admins are told once per scope and
 * person ({@link Notice}), not at every refused step. Any thread; the notice runs outside the lock.
 */
public final class Held {
    /** One held artifact: its kind ({@code rule}, {@code job}), id, the scope it joined, its principal and why. */
    public record Item(String kind, String id, String scope, UUID person, String name, String reason) {
        String key() {
            return kind + ":" + id;
        }

        String told() {
            return scope + "|" + person;
        }

        public JsonObject json() {
            JsonObject o = new JsonObject();
            o.addProperty("kind", kind);
            o.addProperty("id", id);
            if (scope != null) o.addProperty("scope", scope);
            if (person != null) o.addProperty("person", person.toString());
            if (name != null) o.addProperty("name", name);
            o.addProperty("reason", reason);
            return o;
        }
    }

    /** Told the first time a scope holds work of a person: the person, the owners and admins hear it. */
    @FunctionalInterface
    public interface Notice {
        void held(Item first);
    }

    private final Map<String, Item> items = new LinkedHashMap<>();
    private final Set<String> told = new HashSet<>();
    private volatile Notice notice = i -> {};

    public void notice(Notice n) {
        this.notice = n;
    }

    /** Hold an artifact (again: its reason is updated); the notice runs once per scope and person while any is held. */
    public void hold(Item i) {
        boolean tell;
        synchronized (this) {
            tell = items.put(i.key(), i) == null && told.add(i.told());
        }
        if (tell) notice.held(i);
    }

    /** It acts again (rights came back, adopted, ended). */
    public synchronized void release(String kind, String id) {
        Item i = items.remove(kind + ":" + id);
        if (i == null) return;
        for (Item x : items.values()) if (x.told().equals(i.told())) return;
        told.remove(i.told());
    }

    public synchronized boolean isHeld(String kind, String id) {
        return items.containsKey(kind + ":" + id);
    }

    /** Held artifacts in {@code path} and below (null: all). */
    public synchronized List<Item> in(String path) {
        List<Item> out = new ArrayList<>();
        for (Item i : items.values()) if (path == null || i.scope() != null && ScopePaths.within(i.scope(), path)) out.add(i);
        return out;
    }

    public synchronized JsonArray json(String path) {
        JsonArray a = new JsonArray();
        for (Item i : in(path)) a.add(i.json());
        return a;
    }
}
