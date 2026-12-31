package ua.zentix.almighty.fabric;

import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;
import net.fabricmc.fabric.api.client.keymapping.v1.KeyMappingHelper;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayConnectionEvents;
import net.fabricmc.fabric.api.client.networking.v1.ClientPlayNetworking;
import net.fabricmc.fabric.api.client.rendering.v1.hud.HudElementRegistry;
import net.fabricmc.fabric.api.client.rendering.v1.hud.VanillaHudElements;
import net.fabricmc.fabric.api.client.screen.v1.ScreenEvents;
import net.fabricmc.loader.api.FabricLoader;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.PauseScreen;
import org.slf4j.LoggerFactory;
import ua.zentix.almighty.Almighty;
import ua.zentix.almighty.client.AlmightyClient;
import ua.zentix.almighty.client.ClientConfig;
import ua.zentix.almighty.client.ClientHooks;
import ua.zentix.almighty.client.ClientMc;
import ua.zentix.almighty.client.StatusLine;
import ua.zentix.almighty.client.program.Programs;
import ua.zentix.almighty.client.program.ProgramsScreen;
import ua.zentix.almighty.ui.UiChannel;
import ua.zentix.almighty.ui.UiPayload;

/**
 * The optional client part on Fabric (the {@code client} entry point; never loaded on a dedicated server): the
 * "Talk to Almighty" key, the status line above the hotbar, Esc to cancel, {@code config/almighty-client.toml} and
 * the channel's client end. The payload type itself is registered by the common entry point ({@code FabricUi}).
 */
public final class AlmightyFabricClient implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        try {
            // Its settings save themselves (Setting.set): ClientConfig.save has nothing left to do.
            new FabricConfig(FabricLoader.getInstance().getConfigDir().resolve(Almighty.ID + "-client.toml"), ClientConfig.ALL);
        } catch (RuntimeException e) {
            // A player's game starts whatever the file holds: the defaults this session, the file stays as it is.
            LoggerFactory.getLogger(Almighty.ID).warn("config/{}-client.toml cannot be read ({}); using the defaults", Almighty.ID, e.toString());
        }
        AlmightyClient.init(new ClientHooks() {
            @Override
            public boolean connected() {
                return Minecraft.getInstance().getConnection() != null && ClientPlayNetworking.canSend(UiPayload.TYPE);
            }

            @Override
            public void send(String message) {
                ClientPlayNetworking.send(new UiPayload(message));
            }
        });
        ClientPlayNetworking.registerGlobalReceiver(UiPayload.TYPE, (payload, context) -> {
            var client = UiChannel.client;
            if (client != null) client.accept(payload.json());
        });
        KeyMapping.Category.register(ClientMc.CATEGORY.id());
        KeyMappingHelper.registerKeyMapping(AlmightyClient.TALK);
        HudElementRegistry.attachElementAfter(VanillaHudElements.OVERLAY_MESSAGE,
                net.minecraft.resources.ResourceLocation.fromNamespaceAndPath(Almighty.ID, "status_line"),
                //? if >=26.4 {
                /*graphics -> {
                *///?} else {
                (graphics, delta) -> {
                //?}
                    if (!ClientMc.hudHidden()) StatusLine.render(graphics, Minecraft.getInstance().font);
                });
        FabricPages.register();
        ClientTickEvents.END_CLIENT_TICK.register(client -> AlmightyClient.tick());
        ClientPlayConnectionEvents.JOIN.register((handler, sender, client) -> AlmightyClient.joined());
        ClientPlayConnectionEvents.DISCONNECT.register((handler, client) -> client.execute(AlmightyClient::left));
        // Its frames: MinecraftMixin.
        ScreenEvents.BEFORE_INIT.register((client, screen, width, height) -> Programs.opening(screen));
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            var button = screen instanceof PauseScreen ? ProgramsScreen.button(screen) : null;
            if (button != null) net.fabricmc.fabric.api.client.screen.v1.Screens.getWidgets(screen).add(button);
        });
        // Esc while talking cancels the message; Fabric API cannot stop the pause menu opening, so it closes at once.
        ScreenEvents.AFTER_INIT.register((client, screen, width, height) -> {
            if (screen instanceof PauseScreen && ClientMc.screen(client) == screen && ClientMc.escapeDown() && AlmightyClient.escape()) {
                client.execute(() -> {
                    if (ClientMc.screen(client) == screen) ClientMc.closeScreen(client);
                });
            }
        });
    }
}
