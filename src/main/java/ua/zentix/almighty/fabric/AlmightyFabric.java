package ua.zentix.almighty.fabric;

import net.fabricmc.api.ModInitializer;
import net.fabricmc.fabric.api.command.v2.CommandRegistrationCallback;
import net.fabricmc.fabric.api.entity.event.v1.ServerEntityLevelChangeEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents;
import net.fabricmc.fabric.api.entity.event.v1.ServerPlayerEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerLifecycleEvents;
import net.fabricmc.fabric.api.event.lifecycle.v1.ServerTickEvents;
import net.fabricmc.fabric.api.message.v1.ServerMessageEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.core.Registry;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.server.level.ServerPlayer;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.command.AlmightyCommand;
import ua.zentix.almighty.feed.FeedListeners;
import ua.zentix.almighty.feed.GmCommand;
import ua.zentix.almighty.mcp.signin.SignInCommand;
import ua.zentix.almighty.platform.Platform;
import ua.zentix.almighty.world.Areas;

/**
 * Fabric entry point: sets the {@link Platform}, loads {@code config/almighty-common.toml}, registers the GM chunk
 * ticket type and routes Fabric API callbacks to the common core ({@link Almighty}). What Fabric API has no callback
 * for comes from this package's mixins: advancements ({@code PlayerAdvancementsMixin}) and player commands
 * ({@code CommandsMixin}); bot name markers are the bot's own ({@code BotPlayer}).
 */
public final class AlmightyFabric implements ModInitializer {
    @Override
    public void onInitialize() {
        Platform.set(new FabricPlatform());
        FabricConfig.load(FabricLoader.getInstance().getConfigDir().resolve(Almighty.ID + "-common.toml"));
        Registry.register(BuiltInRegistries.TICKET_TYPE, Areas.TICKET_ID, Areas.TICKET);
        FabricUi.register();

        CommandRegistrationCallback.EVENT.register((dispatcher, context, selection) -> {
            GmCommand.register(dispatcher);
            SignInCommand.register(dispatcher);
            ua.zentix.almighty.voice.VoiceCommand.register(dispatcher);
            AlmightyCommand.register(dispatcher);
            ua.zentix.almighty.act.ChatActions.register(dispatcher);
        });
        // A real player's login takes a bot's name back first, then the feed sees the join (NeoForge: HIGHEST, LOWEST).
        // Fabric API fires these where NeoForge fires its logged-in/out events: the end of PlayerList.placeNewPlayer and
        // the start of PlayerList.remove (bots and test players included, which have no network connection to close).
        ServerPlayerEvents.JOIN.register(player -> {
            Bots.onLogin(player);
            FeedListeners.onLogin(player);
        });
        ServerPlayerEvents.LEAVE.register(FeedListeners::onLogout);
        ServerMessageEvents.CHAT_MESSAGE.register((message, sender, params) -> FeedListeners.onChat(sender, message.signedContent()));
        ServerLivingEntityEvents.AFTER_DEATH.register((entity, source) -> {
            if (entity instanceof ServerPlayer p) FeedListeners.onDeath(p, source);
        });
        ServerEntityLevelChangeEvents.AFTER_PLAYER_CHANGE_LEVEL.register((player, from, to) ->
                FeedListeners.onDimension(player, from.dimension(), to.dimension()));

        ServerLifecycleEvents.SERVER_STARTED.register(Almighty::started);
        ServerTickEvents.START_SERVER_TICK.register(server -> {
            if (server.getTickCount() % 40 == 0) FabricConfig.reloadIfChanged();
            Almighty.tickStart(server);
        });
        ServerTickEvents.END_SERVER_TICK.register(Almighty::tickEnd);
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_LOAD.register((level, chunk, generated) -> Almighty.chunkLoaded(level, chunk));
        net.fabricmc.fabric.api.event.lifecycle.v1.ServerChunkEvents.CHUNK_UNLOAD.register(Almighty::chunkUnloading);
        // A player's own breaking and use are never a strike's to take back (F8b); the use callback only listens (PASS).
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.AFTER.register((level, player, pos, state, be) -> Almighty.playerBroke(level, pos));
        net.fabricmc.fabric.api.event.player.UseBlockCallback.EVENT.register((player, level, hand, hit) -> {
            // E2.12 (ADR-15): a GM bot's use decided first; Fabric API has no place event, so a block in hand is also decided
            // as a placement where it would land (the clicked block, or the one beside it when that is not replaceable).
            if (Almighty.botActRefused(player, ua.zentix.almighty.bot.Bots.Act.USE_BLOCK, level, hit.getBlockPos(), null)) {
                return net.minecraft.world.InteractionResult.FAIL;
            }
            if (player.getItemInHand(hand).getItem() instanceof net.minecraft.world.item.BlockItem) {
                net.minecraft.core.BlockPos lands = new net.minecraft.world.item.context.BlockPlaceContext(player, hand, player.getItemInHand(hand), hit).getClickedPos();
                if (Almighty.botActRefused(player, ua.zentix.almighty.bot.Bots.Act.PLACE, level, lands, null)) return net.minecraft.world.InteractionResult.FAIL;
            }
            Almighty.playerUsed(level, hit.getBlockPos());
            return net.minecraft.world.InteractionResult.PASS;
        });
        net.fabricmc.fabric.api.event.player.PlayerBlockBreakEvents.BEFORE.register((level, player, pos, state, be) ->
                !Almighty.botActRefused(player, ua.zentix.almighty.bot.Bots.Act.BREAK, level, pos, null));
        // G62: what a GM bot shot, threw or lit hurts someone: decided as its own blow on them would be.
        net.fabricmc.fabric.api.entity.event.v1.ServerLivingEntityEvents.ALLOW_DAMAGE.register((entity, source, amount) ->
                !Almighty.botDamageRefused(entity, source));
        net.fabricmc.fabric.api.event.player.AttackEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
                Almighty.botActRefused(player, ua.zentix.almighty.bot.Bots.Act.ATTACK, level, entity.blockPosition(), entity)
                        ? net.minecraft.world.InteractionResult.FAIL : net.minecraft.world.InteractionResult.PASS);
        net.fabricmc.fabric.api.event.player.UseItemCallback.EVENT.register((player, level, hand) ->
                Almighty.botActRefused(player, ua.zentix.almighty.bot.Bots.Act.USE_ITEM, level, player.blockPosition(), null)
                        ? net.minecraft.world.InteractionResult.FAIL : net.minecraft.world.InteractionResult.PASS);
        net.fabricmc.fabric.api.event.player.UseEntityCallback.EVENT.register((player, level, hand, entity, hit) ->
                Almighty.botActRefused(player, ua.zentix.almighty.bot.Bots.Act.USE_ENTITY, level, entity.blockPosition(), entity)
                        ? net.minecraft.world.InteractionResult.FAIL : net.minecraft.world.InteractionResult.PASS);
        // Before other mods' stopping listeners (NeoForge: normal priority, before LOWEST): GM tickets go first, so a
        // mod waiting for generation at shutdown does not wait on them.
        net.minecraft.resources.ResourceLocation first = net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(Almighty.ID, "first");
        ServerLifecycleEvents.SERVER_STOPPING.addPhaseOrdering(first, net.fabricmc.fabric.api.event.Event.DEFAULT_PHASE);
        ServerLifecycleEvents.SERVER_STOPPING.register(first, Almighty::stopping);
        ServerLifecycleEvents.SERVER_STOPPED.register(Almighty::stopped);
    }
}
