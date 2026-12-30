package ua.zentix.almighty.clienttest;

//? if neoforge {
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

@Mod(value = "almighty_clienttest", dist = Dist.CLIENT)
public final class ClientTestMod {
    public ClientTestMod() {
        NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> ClientTests.tick());
    }
}
//?} else {
/*import net.fabricmc.api.ClientModInitializer;
import net.fabricmc.fabric.api.client.event.lifecycle.v1.ClientTickEvents;

public final class ClientTestMod implements ClientModInitializer {
    @Override
    public void onInitializeClient() {
        ClientTickEvents.END_CLIENT_TICK.register(client -> ClientTests.tick());
    }
}
*///?}
