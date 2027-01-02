package spike;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.TitleScreen;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.common.NeoForge;

/** Spike, question 4: opens world A, leaves it after 15 s, opens B, leaves it, opens A again and quits from inside it. */
@Mod(value = "almighty_host_spike", dist = Dist.CLIENT)
public final class ClientDrive {
    private final String[] worlds = System.getProperty("spike.worlds", "").split(",");
    private int next, ticks;
    private boolean in;

    public ClientDrive() {
        if (!worlds[0].isEmpty()) NeoForge.EVENT_BUS.addListener((ClientTickEvent.Post e) -> tick(Minecraft.getInstance()));
    }

    private void tick(Minecraft mc) {
        if (mc.level != null && mc.player != null) {
            if (!in) { in = true; ticks = 0; System.out.println("[spike] in world " + worlds[next]); }
            if (++ticks < 300) return;
            System.out.println("[spike] leaving " + worlds[next]);
            in = false; ticks = 0;
            if (++next == worlds.length) { mc.stop(); return; }
            mc.level.disconnect();
            mc.disconnect(new TitleScreen());
            System.out.println("[spike] world closed");
        } else if (mc.screen instanceof TitleScreen && ++ticks == 60) {
            System.out.println("[spike] opening " + worlds[next]);
            mc.createWorldOpenFlows().openWorld(worlds[next], () -> System.out.println("[spike] not opened"));
        }
    }
}
