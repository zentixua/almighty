package ua.zentix.almighty.neoforge;

import com.mojang.blaze3d.platform.InputConstants;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.ModContainer;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.config.ModConfig;
import net.neoforged.neoforge.client.event.ClientPlayerNetworkEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RegisterKeyMappingsEvent;
import net.neoforged.neoforge.client.event.ScreenEvent;
import net.neoforged.neoforge.client.gui.ConfigurationScreen;
import net.neoforged.neoforge.client.gui.IConfigScreenFactory;
import net.neoforged.neoforge.client.settings.KeyConflictContext;
import net.neoforged.neoforge.client.settings.KeyModifier;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
//? if <26.1
import net.neoforged.neoforge.network.PacketDistributor;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.client.AlmightyClient;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.client.ClientHooks;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.StatusLine;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.client.program.ProgramsScreen;
import ua.zentix.almighty.ui.UiPayload;

/**
 * The optional client part on NeoForge (FML loads this class only on a client): the "Talk to Almighty" key, the
 * status line above the hotbar, Esc to cancel, the client config ({@code almighty-client.toml}, with a screen in the
 * mod list) and the channel's client end.
 */
@Mod(value = Almighty.ID, dist = Dist.CLIENT)
public final class AlmightyNeoForgeClient {
    public AlmightyNeoForgeClient(IEventBus modBus, ModContainer container) {
        ModConfigSpec spec = NeoForgeConfig.build(ClientConfig.ALL, "client");
        container.registerConfig(ModConfig.Type.CLIENT, spec, Almighty.ID + "-client.toml");
        ClientConfig.save = () -> {
            if (spec.isLoaded()) spec.save();
        };
        container.registerExtensionPoint(IConfigScreenFactory.class, (mod, parent) -> new ConfigurationScreen(mod, parent));
        AlmightyClient.init(new ClientHooks() {
            @Override
            public boolean connected() {
                var c = Minecraft.getInstance().getConnection();
                return c != null && c.hasChannel(UiPayload.TYPE);
            }

            @Override
            public void send(String message) {
                //? if >=26.1 {
                /*net.neoforged.neoforge.client.network.ClientPacketDistributor.sendToServer(new UiPayload(message));
                *///?} else
                PacketDistributor.sendToServer(new UiPayload(message));
            }

            @Override
            public boolean takes(KeyMapping mapping, InputConstants.Key key, boolean now) {
                var context = mapping.getKeyConflictContext();
                return key.equals(mapping.getKey()) && context != KeyConflictContext.GUI
                        && (mapping.getKeyModifier() == KeyModifier.NONE || now && mapping.getKeyModifier().isActive(context));
            }
        });
        modBus.addListener((RegisterKeyMappingsEvent e) -> {
            //? if >=26.1
            /*e.registerCategory(ClientMc.CATEGORY);*/
            e.register(AlmightyClient.TALK);
        });
        //? if >=26.4 {
        /*modBus.addListener((net.neoforged.neoforge.client.event.RegisterHudLayersEvent e) -> e.registerAbove(
                net.neoforged.neoforge.client.gui.VanillaHudLayers.OVERLAY_MESSAGE,
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(Almighty.ID, "status_line"),
                graphics -> {
        *///?} else {
        modBus.addListener((net.neoforged.neoforge.client.event.RegisterGuiLayersEvent e) -> e.registerAbove(
                net.neoforged.neoforge.client.gui.VanillaGuiLayers.OVERLAY_MESSAGE,
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(Almighty.ID, "status_line"),
                (graphics, delta) -> {
        //?}
                    Minecraft mc = Minecraft.getInstance();
                    if (!ClientMc.hudHidden()) StatusLine.render(graphics, mc.font);
                }));
        NeoForgePages.register(modBus);
        IEventBus bus = NeoForge.EVENT_BUS;
        bus.addListener((ClientTickEvent.Post e) -> AlmightyClient.tick());
        bus.addListener((ClientPlayerNetworkEvent.LoggingIn e) -> AlmightyClient.joined());
        bus.addListener((ClientPlayerNetworkEvent.LoggingOut e) -> AlmightyClient.left());
        bus.addListener((net.neoforged.neoforge.client.event.RenderFrameEvent.Pre e) -> Programs.frame());
        bus.addListener((ScreenEvent.Opening e) -> Programs.opening(e.getNewScreen()));
        //? if <26.1 {
        // The first to hear it, and also when another listener stops it.
        bus.addListener(net.neoforged.bus.api.EventPriority.HIGHEST, true, (ScreenEvent.KeyPressed.Pre e) -> {
            if (e.getKeyCode() == com.mojang.blaze3d.platform.InputConstants.KEY_ESCAPE) Programs.escapePressed();
        });
        //?}
        bus.addListener((ScreenEvent.Init.Post e) -> {
            if (!(e.getScreen() instanceof PauseScreen)) return;
            var button = ProgramsScreen.button(e.getScreen());
            if (button != null) e.addListener(button);
        });
        // Esc while talking cancels the message instead of opening the pause menu (a pause on lost focus still opens).
        bus.addListener((ScreenEvent.Opening e) -> {
            if (e.getNewScreen() instanceof PauseScreen && ClientMc.escapeDown() && AlmightyClient.escape()) e.setCanceled(true);
        });
    }
}
