package ua.zentix.almighty.client.door;

import net.minecraft.client.gui.components.events.ContainerEventHandler;
import net.minecraft.client.gui.components.events.GuiEventListener;

import java.lang.reflect.Field;
import java.lang.reflect.Modifier;
import java.util.ArrayDeque;
import java.util.Collections;
import java.util.Deque;
import java.util.IdentityHashMap;
import java.util.Set;
import java.util.function.Predicate;

/** What a window is made of: the widgets in its lists, and those (and the text helpers) it keeps in fields of its own. */
final class Windows {
    private Windows() {}

    private static final int MANY = 2000;

    static boolean holds(Object window, Predicate<Object> like) {
        Deque<Object> next = new ArrayDeque<>();
        next.add(window);
        Set<Object> been = Collections.newSetFromMap(new IdentityHashMap<>());
        while (!next.isEmpty() && been.size() < MANY) {
            Object o = next.poll();
            if (!been.add(o)) continue;
            if (like.test(o)) return true;
            if (o instanceof ContainerEventHandler in) next.addAll(in.children());
            for (Class<?> c = o.getClass(); c != null && c != Object.class; c = c.getSuperclass()) {
                for (Field f : c.getDeclaredFields()) {
                    if (Modifier.isStatic(f.getModifiers()) || f.getType().isPrimitive() || !f.trySetAccessible()) continue;
                    try {
                        Object v = f.get(o);
                        // Another window it knows (the one before it) is none of its parts.
                        if (v != null && !(v instanceof net.minecraft.client.gui.screens.Screen) && (v instanceof GuiEventListener || HELPER.contains(v.getClass().getName()))) next.add(v);
                    } catch (IllegalAccessException e) {
                        throw new IllegalStateException(e);
                    }
                }
            }
        }
        return false;
    }

    /** They keep a text for a widget and are none. The first is gone from 26.4 on. */
    private static final Set<String> HELPER = Set.of("net.minecraft.client.gui.font.TextFieldHelper", "net.minecraft.client.gui.components.MultilineTextField");
}
