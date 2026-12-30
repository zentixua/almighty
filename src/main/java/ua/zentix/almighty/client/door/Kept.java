package ua.zentix.almighty.client.door;

import net.minecraft.client.KeyMapping;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;

/**
 * The player's own values of the settings programs have changed. A program's setting lives in memory only: when the game
 * writes the player's settings file, it writes the player's own ({@code OptionsMixin}), so neither a save in the middle
 * nor a crash leaves a program's value behind. The own value comes back when the last program that changed the setting
 * ends. On the client thread only.
 */
public final class Kept {
    private Kept() {}

    static final class Value {
        private final Object in;
        private final Field field;
        private final Object own;
        private final Method back;
        private int holders;

        private Value(Object in, Field field, Object own, Method back) {
            this.in = in;
            this.field = field;
            this.own = own;
            this.back = back;
        }
    }

    private static final List<Value> VALUES = new ArrayList<>();

    /**
     * The value the first program finds is the player's. Null when this program holds it already.
     *
     * @param mine  the values this program holds
     * @param field where it lies, or null: then the game's own file is not written from it
     * @param back  the method that takes it back, or null: into the field
     */
    static Value keep(Set<Value> mine, Object in, Field field, Object own, Method back) {
        Value v = VALUES.stream().filter(k -> k.in == in && Objects.equals(k.field, field)).findFirst().orElse(null);
        if (v == null) VALUES.add(v = new Value(in, field, own, back));
        if (!mine.add(v)) return null;
        v.holders++;
        return v;
    }

    static void release(Value v) throws ReflectiveOperationException {
        if (--v.holders > 0) return;
        VALUES.remove(v);
        if (v.back == null) v.field.set(v.in, v.own);
        else v.back.invoke(v.in, v.own);
        if (v.in instanceof KeyMapping) KeyMapping.resetMapping(); // the game looks keys up in a table of its own
    }

    /** Runs {@code save} with the player's own values in place. */
    public static void withOwn(Runnable save) {
        List<Value> mine = VALUES.stream().filter(v -> v.field != null).toList();
        if (mine.isEmpty()) {
            save.run();
            return;
        }
        List<Object> now = new ArrayList<>();
        try {
            for (Value v : mine) {
                now.add(v.field.get(v.in));
                v.field.set(v.in, v.own);
            }
            save.run();
        } catch (IllegalAccessException e) {
            throw new IllegalStateException(e);
        } finally {
            for (int i = 0; i < now.size(); i++) {
                try {
                    mine.get(i).field.set(mine.get(i).in, now.get(i));
                } catch (IllegalAccessException e) {
                    throw new IllegalStateException(e);
                }
            }
        }
    }
}
