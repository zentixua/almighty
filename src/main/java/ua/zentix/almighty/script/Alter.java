package ua.zentix.almighty.script;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import net.minecraft.core.BlockPos;
import net.minecraft.world.phys.Vec3;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.query.Condition;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.util.Arrays;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/**
 * Changes an event while it happens, the mirror of how {@link Json#fields} reads it: a property {@code x} the event has a setter for
 * ({@code setX}) takes a number, true or false, a name of a fixed choice or a position; a list it hands out is shortened by the
 * elements a condition holds for, each seen as {@code fields} shows it. What an event says ({@code String}, a chat line) is never
 * changed: it would put words into somebody's mouth.
 */
public final class Alter {
    private Alter() {}

    /** What a rule does to one property: {@code value} it gets, or {@code remove}, the elements that go (the other is null). */
    public record Change(String property, JsonElement value, Condition remove) {}

    /**
     * Applies {@code c} to {@code event}. {@code less}: only as far as a cancel would go anyway, so a number comes no further from zero and
     * a list only gets shorter. Throws {@link IllegalStateException} with what the event does take when it does not take this. Server thread.
     */
    public static void apply(Object event, Change c, boolean less) {
        Object now = read(event, c.property());
        if (c.remove() != null) {
            if (!(now instanceof Collection<?> list)) throw new IllegalStateException(c.property() + " is no list: remove takes elements out of one" + lists(event));
            try {
                list.removeIf(x -> c.remove().holds(Json.from(x, Json.EVENT_DEPTH)));
            } catch (UnsupportedOperationException fixed) {
                throw new IllegalStateException("this event does not let " + c.property() + " be shortened" + lists(event));
            }
            return;
        }
        if (less && !lessThan(now, c.value())) {
            throw new IllegalStateException(c.property() + ": a rule made below the owner only brings a number of an event nearer to zero or takes elements out of its lists; more is the owner's");
        }
        IllegalStateException last = null;
        for (Method m : setters(event)) {
            if (!name(m).equals(c.property())) continue;
            try {
                Object v = as(c.value(), m.getParameterTypes()[0], c.property());
                m.trySetAccessible();
                m.invoke(event, v);
                return;
            } catch (IllegalStateException e) {
                last = e;
            } catch (InvocationTargetException e) {
                throw new IllegalStateException(c.property() + ": the event refuses it: " + e.getCause());
            } catch (ReflectiveOperationException | RuntimeException e) {
                throw new IllegalStateException(c.property() + ": " + e);
            }
        }
        if (last != null) throw last;
        String takes = String.join(", ", setters(event).stream().map(Alter::name).distinct().sorted().toList());
        throw new IllegalStateException("this event does not let " + c.property() + " be set" + (takes.isEmpty() ? "" : "; it takes " + takes) + lists(event));
    }

    private static Object read(Object event, String property) {
        for (Json.Getter g : Json.getters(event)) {
            if (!g.property().equals(property)) continue;
            try {
                return g.method().invoke(event);
            } catch (ReflectiveOperationException | RuntimeException e) {
                // Unreadable without context: as if it had none.
            }
        }
        Map<String, Object> more = Platform.present() ? Platform.get().events().properties(event) : Map.of();
        return more.get(property);
    }

    /** The event's lists by name, for a refusal. */
    private static String lists(Object event) {
        List<String> names = Json.getters(event).stream().filter(g -> Collection.class.isAssignableFrom(g.method().getReturnType())).map(Json.Getter::property).distinct().toList();
        return names.isEmpty() ? "" : "; its lists: " + String.join(", ", names);
    }

    private static List<Method> setters(Object event) {
        return Arrays.stream(event.getClass().getMethods()).filter(m -> m.getParameterCount() == 1 && !Modifier.isStatic(m.getModifiers())
                && m.getName().length() > 3 && m.getName().startsWith("set") && Character.isUpperCase(m.getName().charAt(3))
                && m.getDeclaringClass() != Object.class && !(Platform.present() && m.getDeclaringClass() == Platform.get().events().base())).toList();
    }

    private static String name(Method setter) {
        return Character.toLowerCase(setter.getName().charAt(3)) + setter.getName().substring(4);
    }

    private static boolean lessThan(Object now, JsonElement value) {
        if (!(now instanceof Number n) || !(value instanceof JsonPrimitive p) || !p.isNumber()) return false;
        double was = n.doubleValue(), will = p.getAsDouble();
        return was >= 0 ? will >= 0 && will <= was : will <= 0 && will >= was;
    }

    /** {@code e} as a value of {@code type}. */
    private static Object as(JsonElement e, Class<?> type, String property) {
        if (e instanceof JsonPrimitive p) {
            if (p.isBoolean() && (type == boolean.class || type == Boolean.class)) return p.getAsBoolean();
            if (p.isNumber() && Double.isFinite(p.getAsDouble())) {
                double d = p.getAsDouble();
                if (type == float.class || type == Float.class) return (float) d;
                if (type == double.class || type == Double.class) return d;
                if (d == Math.rint(d)) {
                    if ((type == int.class || type == Integer.class) && d == (int) d) return (int) d;
                    if ((type == long.class || type == Long.class) && Math.abs(d) < 9e15) return (long) d;
                }
            }
            if (p.isString() && type.isEnum()) {
                for (Object x : type.getEnumConstants()) if (((Enum<?>) x).name().equalsIgnoreCase(p.getAsString())) return x;
            }
        }
        if (e.isJsonArray() && e.getAsJsonArray().size() == 3 && e.getAsJsonArray().asList().stream().allMatch(x -> x instanceof JsonPrimitive p && p.isNumber())) {
            double[] at = e.getAsJsonArray().asList().stream().mapToDouble(JsonElement::getAsDouble).toArray();
            if (type == BlockPos.class) return BlockPos.containing(at[0], at[1], at[2]);
            if (type == Vec3.class) return new Vec3(at[0], at[1], at[2]);
        }
        throw new IllegalStateException(property + " takes " + (type.isEnum() ? "one of " + String.join(", ", Arrays.stream(type.getEnumConstants()).map(String::valueOf).toList())
                : type == BlockPos.class || type == Vec3.class ? "[x, y, z]"
                : type.isPrimitive() || Number.class.isAssignableFrom(type) || type == Boolean.class ? "a " + type.getSimpleName().toLowerCase(java.util.Locale.ROOT)
                : "a " + type.getSimpleName() + ", which no rule can give") + ", not " + e);
    }

    /** Whether {@code given} is a list's {@code {"remove": condition}}. */
    public static boolean removes(JsonElement given) {
        return given instanceof JsonObject o && o.size() == 1 && o.has("remove");
    }
}
