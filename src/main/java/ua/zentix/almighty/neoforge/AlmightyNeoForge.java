package ua.zentix.almighty.neoforge;

import net.minecraft.server.level.ServerPlayer;
import net.neoforged.bus.api.EventPriority;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.RegisterCommandsEvent;
import net.neoforged.neoforge.event.ServerChatEvent;
import net.neoforged.neoforge.event.entity.living.LivingDeathEvent;
import net.neoforged.neoforge.event.entity.player.AdvancementEvent;
import net.neoforged.neoforge.event.entity.player.PlayerEvent;
import net.neoforged.neoforge.event.server.ServerStartedEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;
import net.neoforged.neoforge.server.permission.events.PermissionGatherEvent;
import net.neoforged.neoforge.server.permission.nodes.PermissionNode;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.bot.BotLabels;
import ua.zentix.almighty.bot.Bots;
import ua.zentix.almighty.command.AlmightyCommand;
import ua.zentix.almighty.feed.FeedListeners;
import ua.zentix.almighty.feed.GmCommand;
import ua.zentix.almighty.mcp.signin.SignInCommand;
import ua.zentix.almighty.platform.Platform;

/**
 * NeoForge entry point: sets the {@link Platform}, registers the config and routes NeoForge events to the common
 * core ({@link Almighty}).
 */
@Mod(Almighty.ID)
public final class AlmightyNeoForge {
    public AlmightyNeoForge(IEventBus modBus, ModContainer container) {
        NeoForgePlatform platform = new NeoForgePlatform();
        Platform.set(platform);
        // Before the loader reads the file: it takes unknown lines out of it.
        ua.zentix.almighty.documents.Settings.tellUnknown(platform.configDir().resolve(Almighty.ID + "-common.toml"),
                ua.zentix.almighty.voice.VoiceConfig.with(ua.zentix.almighty.GmConfig.ALL));
        // config/almighty-common.toml on every version (26.3's FML calls the unsynced type LOCAL).
        //? if >=26.3 {
        /*container.registerConfig(ModConfig.Type.LOCAL, NeoForgeConfig.build(), Almighty.ID + "-common.toml");
        *///?} else
        container.registerConfig(ModConfig.Type.COMMON, NeoForgeConfig.build(), Almighty.ID + "-common.toml");
        //? if >=26.1 {
        /*// 26.x ticket types are registry entries: the GM's chunk ticket (world/Areas).
        modBus.addListener((net.neoforged.neoforge.registries.RegisterEvent e) -> e.register(
                net.minecraft.core.registries.Registries.TICKET_TYPE, ua.zentix.almighty.world.Areas.TICKET_ID, () -> ua.zentix.almighty.world.Areas.TICKET));
        *///?}
        // The optional client part's channel (ui/UiProtocol), both sides.
        modBus.addListener(NeoForgeUi::register);
        IEventBus bus = NeoForge.EVENT_BUS;
        // Feed: observe only, last (the bus does not deliver events canceled by another mod here).
        bus.addListener(EventPriority.LOWEST, (ServerChatEvent e) -> FeedListeners.onChat(e.getPlayer(), e.getRawText()));
        bus.addListener(EventPriority.LOWEST, (PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) FeedListeners.onLogin(p);
        });
        bus.addListener(EventPriority.HIGHEST, (PlayerEvent.PlayerLoggedOutEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) FeedListeners.onLeaving(p);
        });
        bus.addListener(EventPriority.LOWEST, (PlayerEvent.PlayerLoggedOutEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) FeedListeners.onLogout(p);
        });
        bus.addListener(EventPriority.LOWEST, (LivingDeathEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) FeedListeners.onDeath(p, e.getSource());
        });
        bus.addListener(EventPriority.LOWEST, (AdvancementEvent.AdvancementEarnEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) FeedListeners.onAdvancement(p, e.getAdvancement());
        });
        bus.addListener(EventPriority.LOWEST, (PlayerEvent.PlayerChangedDimensionEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) FeedListeners.onDimension(p, e.getFrom(), e.getTo());
        });
        //? if >=26.4 {
        /*bus.addListener(EventPriority.LOWEST, (CommandEvent e) -> FeedListeners.onCommand(e.getExecutionContext(), e.getParseResults().commandString()));
        *///?} else {
        bus.addListener(EventPriority.LOWEST, (CommandEvent e) -> FeedListeners.onCommand(e.getParseResults().getContext().getSource(), e.getParseResults().getReader().getString()));
        //?}
        bus.addListener((RegisterCommandsEvent e) -> {
            GmCommand.register(e.getDispatcher());
            SignInCommand.register(e.getDispatcher());
            ua.zentix.almighty.voice.VoiceCommand.register(e.getDispatcher());
            AlmightyCommand.register(e.getDispatcher());
            ua.zentix.almighty.act.ChatActions.register(e.getDispatcher());
        });
        bus.addListener((PermissionGatherEvent.Nodes e) -> e.addNodes(platform.nodes().toArray(new PermissionNode<?>[0])));
        // Bots: marker before the name in the tab list (in chat: BotPlayer), and a real player's login takes the name back.
        bus.addListener(EventPriority.LOW, (PlayerEvent.TabListNameFormat e) -> {
            var name = BotLabels.tabName(e.getEntity(), e.getDisplayName());
            if (name != null) e.setDisplayName(name);
        });
        bus.addListener(EventPriority.HIGHEST, (PlayerEvent.PlayerLoggedInEvent e) -> {
            if (e.getEntity() instanceof ServerPlayer p) Bots.onLogin(p);
        });
        //? if >=26.1 {
        /*// The long-text dialog's submit (a custom click action; Fabric: CustomClickMixin).
        bus.addListener((net.neoforged.neoforge.event.entity.player.CustomClickActionEvent e) -> {
            if (e.getPlayer() != null && ua.zentix.almighty.feed.LongText.click(e.getPlayer(), e.getIdentifier(), e.getPayload())) e.setCanceled(true);
        });
        *///?}
        // Lifecycle.
        bus.addListener((ServerStartedEvent e) -> Almighty.started(e.getServer()));
        bus.addListener((ServerTickEvent.Pre e) -> Almighty.tickStart(e.getServer()));
        bus.addListener((ServerTickEvent.Post e) -> Almighty.tickEnd(e.getServer()));
        // A GM bot's world acts are decided at these events with the driving subject's rights; first
        // (HIGHEST), so a refused act is cancelled before anyone acts on it. Real players' events are untouched.
        //? if >=26.1 {
        /*bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.level.block.BreakBlockEvent e) -> {
        *///?} else {
        bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.level.BlockEvent.BreakEvent e) -> {
        //?}
            if (Almighty.botActRefused(e.getPlayer(), ua.zentix.almighty.bot.BotActs.Act.BREAK, e.getLevel(), e.getPos(), null)) e.setCanceled(true);
        });
        bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.level.BlockEvent.EntityPlaceEvent e) -> {
            if (e.getEntity() instanceof net.minecraft.world.entity.player.Player p
                    && Almighty.botActRefused(p, ua.zentix.almighty.bot.BotActs.Act.PLACE, e.getLevel(), e.getPos(), null)) e.setCanceled(true);
        });
        bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickBlock e) -> {
            if (Almighty.botActRefused(e.getEntity(), ua.zentix.almighty.bot.BotActs.Act.USE_BLOCK, e.getLevel(), e.getPos(), null)) {
                // FAIL, not the default PASS: a PASS lets the click go on to use the held item (a bucket pours).
                e.setCanceled(true);
                e.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
            }
        });
        bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.RightClickItem e) -> {
            if (Almighty.botActRefused(e.getEntity(), ua.zentix.almighty.bot.BotActs.Act.USE_ITEM, e.getLevel(), e.getEntity().blockPosition(), null)) {
                e.setCanceled(true);
                e.setCancellationResult(net.minecraft.world.InteractionResult.FAIL);
            }
        });
        bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.entity.player.PlayerInteractEvent.EntityInteract e) -> {
            if (Almighty.botActRefused(e.getEntity(), ua.zentix.almighty.bot.BotActs.Act.USE_ENTITY, e.getLevel(), e.getTarget().blockPosition(), e.getTarget())) e.setCanceled(true);
        });
        // What a GM bot shot, threw or lit hurts someone: decided as its own blow on them would be.
        bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.entity.living.LivingIncomingDamageEvent e) -> {
            if (Almighty.gmDamageRefused(e.getEntity(), e.getSource())) e.setCanceled(true);
        });
        bus.addListener(EventPriority.HIGHEST, (net.neoforged.neoforge.event.entity.player.AttackEntityEvent e) -> {
            if (Almighty.botActRefused(e.getEntity(), ua.zentix.almighty.bot.BotActs.Act.ATTACK, e.getEntity().level(), e.getTarget().blockPosition(), e.getTarget())) e.setCanceled(true);
        });
        // Normal priority: GM tickets are removed before Incoming's StopDrain (LOWEST) waits for generation.
        bus.addListener((ServerStoppingEvent e) -> Almighty.stopping(e.getServer()));
        bus.addListener((ServerStoppedEvent e) -> Almighty.stopped(e.getServer()));
    }
}
