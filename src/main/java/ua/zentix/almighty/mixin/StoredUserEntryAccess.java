package ua.zentix.almighty.mixin;

import net.minecraft.server.players.StoredUserEntry;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/**
 * Whom an {@code ops.json} entry is about: 1.21.1 keeps the getter to its package (26.x opened it), and the list's public
 * methods give names only. The op level of a player who is away is read by their UUID ({@code Nodes.refresh}).
 */
@Mixin(StoredUserEntry.class)
public interface StoredUserEntryAccess {
    @Invoker("getUser")
    Object almighty$user();
}
