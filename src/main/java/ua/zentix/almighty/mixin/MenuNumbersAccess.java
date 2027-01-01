package ua.zentix.almighty.mixin;

import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.DataSlot;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

import java.util.List;

/** The numbers a menu sends its viewer's screen (a furnace's progress, an anvil's cost); vanilla keeps the list to itself. */
@Mixin(AbstractContainerMenu.class)
public interface MenuNumbersAccess {
    @Accessor("dataSlots")
    List<DataSlot> almighty$numbers();
}
