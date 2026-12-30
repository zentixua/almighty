package ua.zentix.almighty.scope;

import com.google.gson.annotations.SerializedName;
import ua.zentix.almighty.platform.JsonFile;

import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;

/**
 * One node of the ownership tree ({@link Scopes}); guarded by the tree's lock. Saved field by field ({@link JsonFile#GSON}):
 * a restart keeps the tree, its state and its totals; fences end with the calls they refused.
 */
final class Scope {
    enum State {
        @SerializedName("live") LIVE, @SerializedName("paused") PAUSED, @SerializedName("stopped") STOPPED;

        String id() {
            return name().toLowerCase(Locale.ROOT);
        }
    }

    String path;
    /** Epoch ms it was opened (a root: when its principal first acted). */
    long opened;
    /** The agent whose call opened it (a root: the agent its principal acts through); {@code /almighty stop <agent>} stops its roots. */
    String agent;
    /** The person it serves (the {@code for} person at open, inherited from the parent), or null. */
    UUID serves;
    String servesName;
    /** Who adopted held work here ({@code /gm adopt}): their {@code /gm stop} reaches it too, as its person's still does. */
    @SerializedName("adopted_by")
    Set<UUID> adopters = new LinkedHashSet<>();
    State state = State.LIVE;
    /** The stop count ({@link Scopes#seq}) at its last stop; 0: never stopped. A call that began before it is fenced. */
    transient long stoppedAt;
    /** Epoch ms of its last stop, and who stopped it. */
    long stoppedTime;
    String stoppedBy;
    /** New calls with effects acting here are refused until {@link Scopes#lift}. */
    transient boolean fenced;
    /** The person whose {@code /gm stop} put the fence up: their next line lifts it (once the minds' host confirmed it, {@link Scopes#keepFence}). */
    transient UUID fenceFor;
    /** Spend the host reported for minds working here (USD), and the server tick time its rules and jobs used. */
    double usd;
    @SerializedName("tick_ns")
    long tickNanos;
    /** The most its minds may spend with everything below it (USD; 0: no budget of its own), {@code scope open {budget_usd}}. */
    double budgetUsd;
    /**
     * Made by a call's own {@code scope} (a mind's subagent), not by {@code scope open}: when idle and empty
     * it may be pruned ({@link Scopes#prune}). An explicit open makes it a scope like any other.
     */
    boolean implicit;
    /** The {@code for-<name>} child the server made for work done for a person ({@code Scopes#personal}); an explicit open makes it a scope like any other. */
    boolean personal;
    /** Epoch ms a call last acted here or its work last ran (an implicit scope's idleness). */
    long used;

    Scope(String path, long opened) {
        this.path = path;
        this.opened = opened;
    }

    private Scope() {}
}
