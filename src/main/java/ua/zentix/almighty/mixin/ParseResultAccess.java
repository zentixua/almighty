package ua.zentix.almighty.mixin;

//? if >=26.4 {
/*import com.mojang.brigadier.ParseResults;
import net.minecraft.commands.ParseBox;
import net.minecraft.commands.ParseContext;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Accessor;

// Brigadier's parse inside vanilla's 26.4 one, which has no getter: a line whose last command runs elsewhere
// (platform/CommandTree.run) needs it. An accessor for the reason EntitySelectorAccess gives; listed by platform/MixinPlugin.
@Mixin(ParseBox.Result.class)
public interface ParseResultAccess {
    @Accessor("parseResults")
    ParseResults<ParseContext> almighty$parse();
}
*///?}
