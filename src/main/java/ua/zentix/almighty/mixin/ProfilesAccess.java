package ua.zentix.almighty.mixin;

import net.minecraft.server.players.GameProfileCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;

/**
 * The names the server's profile cache holds ({@code usercache.json}), by lower-case name. An accessor because vanilla's
 * only reader by name asks Mojang for a name it does not hold, on the thread that asks ({@code platform/Mc.cachedProfile}).
 */
@Mixin(GameProfileCache.class)
public interface ProfilesAccess {
    @Accessor("profilesByName")
    Map<String, ?> almighty$byName();
}
