package dev.anya.restartstudio;

import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.server.StudioService;
import net.neoforged.bus.api.IEventBus;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

@Mod(RestartStudio.ID)
public final class RestartStudio {
    public static final String ID = "serverrestartstudio";
    public static final Logger LOG = LoggerFactory.getLogger("Server Restart Studio");
    public RestartStudio(IEventBus bus) {
        bus.addListener(StudioNetwork::register);
        NeoForge.EVENT_BUS.addListener(StudioService::started);
        NeoForge.EVENT_BUS.addListener(StudioService::stopped);
        NeoForge.EVENT_BUS.addListener(StudioService::tick);
        NeoForge.EVENT_BUS.addListener(StudioService::commands);
        NeoForge.EVENT_BUS.addListener(StudioNetwork::logout);
    }
}
