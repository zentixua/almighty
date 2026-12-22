package ua.zentix.almighty.mixin;

//? if >=26.4 {
/*import com.mojang.brigadier.CommandDispatcher;
import net.minecraft.commands.CommandBox;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// The tree inside vanilla's 26.4 command box, which has no getter: what reads a command's parse needs one with its
// source (platform/CommandTree). An accessor for the reason EntitySelectorAccess gives; listed by platform/MixinPlugin,
// as older versions have no such class.
@Mixin(CommandBox.class)
public interface CommandBoxAccess {
    @Accessor("dispatcher")
    <C> CommandDispatcher<C> almighty$dispatcher();
}
*///?}
