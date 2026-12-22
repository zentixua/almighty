package ua.zentix.almighty.fabric;

import net.minecraft.world.item.ItemStack;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertSame;

/** What a rule sees of a callback beside its arguments: a shortcut never hides an argument of the same name. */
class FabricEventTest {
    /** Shaped as {@code EnchantmentEvents.ALLOW_ENCHANTING}: a stack, and no hand. */
    interface Stacked {
        boolean allow(ItemStack itemStack);
    }

    interface Bare {
        void run(String text);
    }

    @Test
    void aStackArgumentIsTheItemStack() throws Exception {
        ItemStack given = ItemStack.EMPTY;
        FabricEvent e = new FabricEvent("Stacked", Stacked.class.getMethod("allow", ItemStack.class), new Object[] {given});
        assertSame(given, e.getItemStack());
        FabricEvent bare = new FabricEvent("Bare", Bare.class.getMethod("run", String.class), new Object[] {"x"});
        assertNull(bare.getItemStack());
        assertNull(bare.getSource());
    }
}
