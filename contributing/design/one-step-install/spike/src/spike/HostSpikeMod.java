package spike;

import net.neoforged.fml.ModList;
import net.neoforged.fml.common.Mod;
import net.neoforged.fml.loading.FMLPaths;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.server.*;
import ua.zentix.almighty.GmServer;

/** Spike: what Almighty itself would do at ServerStarted and ServerStopping. */
@Mod("almighty_host_spike")
public final class HostSpikeMod {
    private HostRuntime host;

    public HostSpikeMod() {
        NeoForge.EVENT_BUS.addListener((ServerStartedEvent e) -> {
            String v = ModList.get().getModContainerById("almighty").orElseThrow().getModInfo().getVersion().toString();
            var h = host = new HostRuntime(FMLPaths.GAMEDIR.get(), System.getProperty("spike.version", v.replaceAll("\\+.*", "")),
                    "http://127.0.0.1:" + Integer.getInteger("spike.port", 25650));
            h.say("server started, Almighty " + v);
            h.start();
            var s = e.getServer();
            var t = new Thread(() -> {
                try {
                    for (boolean was = false; !h.stopping; Thread.sleep(100)) {
                        boolean is = s.submit(() -> { var g = GmServer.of(s); return g != null && g.minds().host().present(); }).get();
                        if (is != was) h.say(is ? "host connected" : "host gone");
                        was = is;
                    }
                } catch (Exception x) { /* the server is gone */ }
            }, "spike-watch");
            t.setDaemon(true);
            t.start();
        });
        NeoForge.EVENT_BUS.addListener((ServerStoppingEvent e) -> { if (host != null) host.stop(); });
    }
}
