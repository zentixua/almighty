package ua.zentix.almighty.platform;

import net.minecraft.core.BlockPos;
import net.minecraft.server.level.ServerLevel;
import ua.zentix.almighty.bridge.RpcException;

import java.util.List;
import java.util.Map;
import java.util.function.Consumer;

/**
 * The loader's game event bus as rules see it: discover event types by name, subscribe and unsubscribe, cancel,
 * read an event's place. Events are plain objects to the core; {@link ua.zentix.almighty.script.Json} reads their
 * getters up to {@link #base()}.
 */
public interface GameEvents {
    enum Priority { HIGHEST, HIGH, NORMAL, LOW, LOWEST }

    /**
     * A discovered event type: its class (NeoForge: the event class; Fabric: the callback interface), short name, source
     * mod, and the loader's own handle for subscribing (NeoForge: none; Fabric: the {@code Event} field).
     */
    record Found(Class<?> type, String name, String mod, Object handle) {
        public Found(Class<?> type, String name, String mod) {
            this(type, name, mod, null);
        }
    }

    /** Event by short or full name; {@code tick} is the end of each server tick. Missing or ambiguous: an error naming similar ones. */
    Found resolve(String name) throws RpcException;

    /** Events whose names contain {@code query}: name, class, mod, cancellable (and loader-specific flags). */
    List<Map<String, Object>> search(String query, int limit);

    /** The names of the properties events of this type have ({@link ua.zentix.almighty.script.Json#fields}). */
    java.util.Set<String> fields(Found event);

    /** What the types of event below this one, which its listeners get too, have besides. */
    default java.util.Set<String> fieldsBelow(Found event) {
        return java.util.Set.of();
    }

    /** Whether {@link #search} finds an event of this name: the query is part of it, case and {@code $} for a dot aside. */
    static boolean matches(String name, String query) {
        return name.replace('$', '.').toLowerCase(java.util.Locale.ROOT).contains(query.replace('$', '.').toLowerCase(java.util.Locale.ROOT));
    }

    /** How many events {@link #search} finds with no limit. */
    default int matched(String query) {
        return (int) all().keySet().stream().filter(name -> matches(name, query)).count();
    }

    /** Short name: class without its package, nested classes separated by dots ({@code BlockEvent.BreakEvent}). */
    static String shortName(String className) {
        return className.substring(className.lastIndexOf('.') + 1).replace('$', '.');
    }

    /** All events: class name (with {@code $}) to mod id, sorted. */
    Map<String, String> all();

    /**
     * Subscribe {@code listener} to {@code type}; returns the handle for {@link #unsubscribe}.
     * @throws IllegalArgumentException if the bus does not accept the type
     */
    Object subscribe(Found event, Priority priority, boolean receiveCanceled, Consumer<Object> listener);

    void unsubscribe(Object handle);

    boolean cancellable(Object event);

    /** Cancel the event; the caller checked {@link #cancellable}. */
    void cancel(Object event);

    /** Whether a value is an event of this bus (scripts and the feed turn it into its properties). */
    boolean isEvent(Object value);

    /** A command about to run, as its source gave it. */
    record Command(net.minecraft.commands.CommandSourceStack source, String text) {}

    /** The command of a command event (a player's or the server's), or null for any other event. */
    default Command command(Object event) {
        return null;
    }

    /**
     * Properties an event has beyond its getters (Fabric: the callback's arguments by name, so a tick rule sees
     * {@code server} as on NeoForge); the feed and declarative rules read them as fields, scripts as properties.
     */
    default Map<String, Object> properties(Object event) {
        return Map.of();
    }

    /** Whether an object of the loader's own says no more than ids and places: nobody's words ({@code stream/Words}). */
    default boolean plain(Object value) {
        return false;
    }

    /** Whether an event's property is the loader's name for the event, not something it holds. */
    default boolean names(String property) {
        return false;
    }

    /** The bus's event base class: its getters and those above it are not event properties. */
    Class<?> base();

    /** An event's place in the world: a block event's or interaction's target position, else its entity's; null if none. */
    record Place(ServerLevel level, BlockPos pos) {}

    Place place(Object event);

    /**
     * Where an event's acting player stands, for events without a {@link #place}: a rule's commands run there (zones
     * are checked there), but a cancel never counts it as the event's place. Null if none.
     */
    default Place actor(Object event) {
        return null;
    }

    /** The player who acts in an event (a player event's, a break's, a placement's), or null (told of a cancel). */
    default net.minecraft.world.entity.player.Player player(Object event) {
        return null;
    }

    /** Every player an event has in it: who gave a command, and whatever its getters hand out (another mod's event too). */
    default java.util.List<net.minecraft.server.level.ServerPlayer> people(Object event) {
        java.util.List<net.minecraft.server.level.ServerPlayer> out = new java.util.ArrayList<>(2);
        Command command = command(event);
        if (command != null && command.source().getEntity() instanceof net.minecraft.server.level.ServerPlayer p) out.add(p);
        for (var m : People.GETTERS.get(event.getClass())) {
            try {
                if (m.invoke(event) instanceof net.minecraft.server.level.ServerPlayer p) out.add(p);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // Unreadable without context: nobody in it.
            }
        }
        return out;
    }

    /** The player behind the damage an event tells of, or null. */
    default net.minecraft.server.level.ServerPlayer behind(Object event) {
        for (var m : People.DAMAGE.get(event.getClass())) {
            try {
                if (m.invoke(event) instanceof net.minecraft.world.damagesource.DamageSource d && d.getEntity() instanceof net.minecraft.server.level.ServerPlayer p) return p;
            } catch (ReflectiveOperationException | RuntimeException e) {
                // Unreadable without context: nobody behind it.
            }
        }
        for (Object v : properties(event).values()) {
            if (v instanceof net.minecraft.world.damagesource.DamageSource d && d.getEntity() instanceof net.minecraft.server.level.ServerPlayer p) return p;
        }
        return null;
    }

    /** The getters of an event's class that may hand out a player. */
    final class People {
        private static final ClassValue<java.util.List<java.lang.reflect.Method>> GETTERS = of(net.minecraft.world.entity.Entity.class);
        private static final ClassValue<java.util.List<java.lang.reflect.Method>> DAMAGE = of(net.minecraft.world.damagesource.DamageSource.class);

        private static ClassValue<java.util.List<java.lang.reflect.Method>> of(Class<?> what) {
            return new ClassValue<>() {
                @Override
                protected java.util.List<java.lang.reflect.Method> computeValue(Class<?> type) {
                    return java.util.Arrays.stream(type.getMethods()).filter(m -> m.getParameterCount() == 0 && m.getName().startsWith("get")
                            && !java.lang.reflect.Modifier.isStatic(m.getModifiers())
                            && what.isAssignableFrom(m.getReturnType()) && m.trySetAccessible()).toList();
                }
            };
        }

        private People() {}
    }

    /**
     * Whether the event is a player's click on something shown to them (a dialog's button, a slot of a window): it asks for
     * something and is no act in the world, so a rule that answers it stopped nobody.
     */
    default boolean click(Object event) {
        return false;
    }

    /** Whether the event tells of a player's join: a rule on it runs once they have logged in ({@code policy/Logins}). */
    default boolean joins(Object event) {
        return false;
    }

    /** Whether events of this type have a place ({@link #place}): a block's or an entity's. */
    boolean placed(Class<?> type);
}
