package ua.zentix.almighty.scope;

import com.google.gson.JsonArray;
import com.google.gson.JsonObject;

import java.util.EnumMap;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** One node of the ownership tree ({@link Scopes}); guarded by the tree's lock. */
final class Scope {
    enum State {
        LIVE, PAUSED, STOPPED;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }

        static State of(String id) {
            return valueOf(id.toUpperCase(Locale.ROOT));
        }
    }

    final String path;
    /** Epoch ms it was opened (a root: when its principal first acted). */
    long opened;
    /** The agent whose call opened it (a root: the agent its principal acts through); {@code /almighty stop <agent>} stops its roots. */
    String agent;
    /** The person it serves (the {@code for} person at open, inherited from the parent), or null. */
    UUID serves;
    String servesName;
    /** Who adopted held work here ({@code /gm adopt}, 06.12 P1): their {@code /gm stop} reaches it too, as its person's still does. */
    final LinkedHashSet<UUID> adopters = new LinkedHashSet<>();
    State state = State.LIVE;
    /** The stop count ({@link Scopes#seq}) at its last stop; 0: never stopped. A call that began before it is fenced. */
    long stoppedAt;
    /** Epoch ms of its last stop, and who stopped it. */
    long stoppedTime;
    String stoppedBy;
    /** New calls with effects acting here are refused until {@link Scopes#lift}. */
    boolean fenced;
    /** The person whose {@code /gm stop} put the fence up: their next line lifts it (until minds' hosts confirm, WP3). */
    UUID fenceFor;
    /** Spend the host reported for minds working here (USD), and the server tick time its rules and jobs used. */
    double usd;
    long tickNanos;
    /** The most its minds may spend with everything below it (USD; 0: no budget of its own), {@code scope open {budget_usd}}. */
    double budgetUsd;
    /**
     * Made by a call's own {@code scope} (a mind's subagent, game 07.12), not by {@code scope open}: when idle and empty
     * it may be pruned ({@link Scopes#prune}). An explicit open makes it a scope like any other.
     */
    boolean implicit;
    /** Epoch ms a call last acted here or its work last ran (an implicit scope's idleness). */
    long used;
    /** Artifacts that joined by {@link Scopes#join} (kinds without a holder that stamps them): kind → ids. */
    final Map<Scopes.Kind, LinkedHashSet<String>> joined = new EnumMap<>(Scopes.Kind.class);

    Scope(String path, long opened) {
        this.path = path;
        this.opened = opened;
    }

    /** Whether this is the child the server made for work done for a person ({@code Scopes#personal}), not one somebody opened. */
    boolean personal() {
        if (serves == null || ScopePaths.isRoot(path)) return false;
        String last = path.substring(path.lastIndexOf('/') + 1);
        return last.equals(ScopePaths.forSegment(serves)) || servesName != null && last.equals(ScopePaths.forSegment(servesName));
    }

    JsonObject json() {
        JsonObject o = new JsonObject();
        o.addProperty("path", path);
        o.addProperty("opened", opened);
        if (agent != null) o.addProperty("agent", agent);
        if (serves != null) {
            o.addProperty("serves", serves.toString());
            if (servesName != null) o.addProperty("serves_name", servesName);
        }
        if (!adopters.isEmpty()) {
            JsonArray a = new JsonArray();
            adopters.forEach(u -> a.add(u.toString()));
            o.add("adopted_by", a);
        }
        o.addProperty("state", state.id());
        if (stoppedAt > 0) {
            o.addProperty("stopped_time", stoppedTime);
            if (stoppedBy != null) o.addProperty("stopped_by", stoppedBy);
        }
        if (usd > 0) o.addProperty("usd", usd);
        if (budgetUsd > 0) o.addProperty("budget_usd", budgetUsd);
        if (tickNanos > 0) o.addProperty("tick_ns", tickNanos);
        if (implicit) o.addProperty("implicit", true);
        if (used > 0) o.addProperty("used", used);
        if (!joined.isEmpty()) {
            JsonObject j = new JsonObject();
            joined.forEach((k, ids) -> {
                JsonArray a = new JsonArray();
                ids.forEach(a::add);
                j.add(k.id(), a);
            });
            o.add("joined", j);
        }
        return o;
    }

    /** As saved: a restart keeps the tree, its state and its totals; fences end with the calls they refused. */
    static Scope from(JsonObject o) {
        Scope s = new Scope(o.get("path").getAsString(), o.has("opened") ? o.get("opened").getAsLong() : 0);
        if (o.has("agent")) s.agent = o.get("agent").getAsString();
        if (o.has("serves")) s.serves = UUID.fromString(o.get("serves").getAsString());
        if (o.has("serves_name")) s.servesName = o.get("serves_name").getAsString();
        if (o.has("adopted_by")) o.getAsJsonArray("adopted_by").forEach(u -> s.adopters.add(UUID.fromString(u.getAsString())));
        if (o.has("state")) s.state = State.of(o.get("state").getAsString());
        if (o.has("stopped_time")) s.stoppedTime = o.get("stopped_time").getAsLong();
        if (o.has("stopped_by")) s.stoppedBy = o.get("stopped_by").getAsString();
        if (o.has("usd")) s.usd = o.get("usd").getAsDouble();
        if (o.has("budget_usd")) s.budgetUsd = o.get("budget_usd").getAsDouble();
        if (o.has("tick_ns")) s.tickNanos = o.get("tick_ns").getAsLong();
        s.implicit = o.has("implicit") && o.get("implicit").getAsBoolean();
        if (o.has("used")) s.used = o.get("used").getAsLong();
        if (o.get("joined") instanceof JsonObject j) {
            for (var e : j.entrySet()) {
                Scopes.Kind k = Scopes.Kind.of(e.getKey());
                if (k == null) continue;
                LinkedHashSet<String> ids = new LinkedHashSet<>();
                e.getValue().getAsJsonArray().forEach(id -> ids.add(id.getAsString()));
                s.joined.put(k, ids);
            }
        }
        return s;
    }
}
