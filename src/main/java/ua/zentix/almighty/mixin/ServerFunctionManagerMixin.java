package ua.zentix.almighty.mixin;

import net.minecraft.commands.CommandSourceStack;
import net.minecraft.commands.functions.CommandFunction;
import net.minecraft.server.ServerFunctionManager;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.Unique;
import org.spongepowered.asm.mixin.injection.At;
import org.spongepowered.asm.mixin.injection.Inject;
import org.spongepowered.asm.mixin.injection.callback.CallbackInfo;
import ua.zentix.almighty.audit.Journal;
import ua.zentix.almighty.packs.DataPacks;

/**
 * A GM datapack's functions record into a change (E6.3): vanilla calls a pack's {@code #load} and {@code #tick} functions
 * through {@code ServerFunctionManager.execute}, and while one of a GM pack's runs, its writes go into that pack's change
 * of the minute ({@link DataPacks#recording}), so {@code undo {change}} reverts what the pack did. Why a mixin: no loader
 * event wraps a function call (NeoForge and Fabric fire nothing around {@code execute}). One map lookup per tag function
 * call; nothing else changes.
 */
@Mixin(ServerFunctionManager.class)
abstract class ServerFunctionManagerMixin {
    /** Per thread: for each call in progress, what to put back at its end (SKIP: it entered no change). */
    @Unique
    private static final ThreadLocal<java.util.ArrayDeque<Object>> ALMIGHTY$OUTER = ThreadLocal.withInitial(java.util.ArrayDeque::new);
    @Unique
    private static final Object ALMIGHTY$SKIP = new Object(), ALMIGHTY$NO_CHANGE = new Object();

    @Inject(method = "execute", at = @At("HEAD"))
    private void almighty$enter(CommandFunction<CommandSourceStack> function, CommandSourceStack source, CallbackInfo ci) {
        Journal.Change change = DataPacks.recording(function.id().toString());
        if (change == null) {
            ALMIGHTY$OUTER.get().push(ALMIGHTY$SKIP);
            return;
        }
        Journal.Change previous = Journal.enter(change);
        ALMIGHTY$OUTER.get().push(previous == null ? ALMIGHTY$NO_CHANGE : previous);
    }

    @Inject(method = "execute", at = @At("RETURN"))
    private void almighty$exit(CommandFunction<CommandSourceStack> function, CommandSourceStack source, CallbackInfo ci) {
        Object previous = ALMIGHTY$OUTER.get().poll();
        if (previous == null || previous == ALMIGHTY$SKIP) return;
        Journal.exit(previous == ALMIGHTY$NO_CHANGE ? null : (Journal.Change) previous);
    }
}
