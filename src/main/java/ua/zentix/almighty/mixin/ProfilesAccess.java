package ua.zentix.almighty.mixin;

import net.minecraft.server.players.GameProfileCache;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.Map;
import java.util.UUID;

/**
 * What the server's profile cache holds ({@code usercache.json}), by lower-case name and by UUID. An accessor because vanilla's
 * only reader by name asks Mojang for a name it does not hold, on the thread that asks ({@code platform/Mc.cachedProfile}),
 * and none takes an entry out ({@code bot/BotLogin}).
 */
@Mixin(GameProfileCache.class)
public interface ProfilesAccess {
    @Accessor("profilesByName")
    Map<String, ?> almighty$byName();

    @Accessor("profilesByUUID")
    Map<UUID, ?> almighty$byUuid();
}
