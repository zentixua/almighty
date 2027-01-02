package ua.zentix.almighty.bot;

import net.minecraft.world.level.LevelAccessor;
import net.minecraft.world.level.LevelWriter;
import net.minecraft.world.ticks.BlackholeTickAccess;
import net.minecraft.world.ticks.LevelTickAccess;

import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Proxy;

/**
 * A world that can be read and not written: for asking a block what its neighbours would make of it. Some answer by changing the world
 * (bamboo ages what stands in the cell; many set a tick), and the question comes before any click, so no right was asked and nothing could be
 * undone. A block gets a world like this one, not the level itself, while land is generated too. It is a proxy since the methods differ with the
 * game's version and a loader adds its own: what writes is told by its kind, not by a list of names.
 */
final class Unwritten {
    private Unwritten() {}

    static LevelAccessor of(LevelAccessor level) {
        return (LevelAccessor) Proxy.newProxyInstance(Unwritten.class.getClassLoader(), new Class<?>[] {LevelAccessor.class}, (self, method, args) -> {
            // Every method of a level without an answer does something: a sound, an event, a tick.
            if (method.getReturnType() == void.class) return null;
            if (method.getDeclaringClass() == LevelWriter.class) return false;
            if (method.getReturnType() == LevelTickAccess.class) return BlackholeTickAccess.emptyLevelList();
            try {
                return method.invoke(level, args);
            } catch (InvocationTargetException e) {
                throw e.getCause();
            }
        });
    }
}
