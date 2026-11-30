package dev.anya.restartstudio.client;

import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
import net.minecraft.client.Minecraft;
import net.minecraft.network.chat.Component;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.fml.event.lifecycle.FMLClientSetupEvent;

@EventBusSubscriber(modid = "serverrestartstudio", value = Dist.CLIENT, bus = EventBusSubscriber.Bus.MOD)
public final class ClientRuntime {
    private ClientRuntime() { }

    @SubscribeEvent public static void setup(FMLClientSetupEvent event) {
        event.enqueueWork(() -> {
            StudioNetwork.clientSnapshot = ClientRuntime::acceptSnapshot;
            StudioNetwork.clientAnnouncement = ClientAnnouncements::deliver;
        });
    }

    public static void acceptSnapshot(StudioSnapshot snapshot) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return;
        if (snapshot.denied()) {
            if (minecraft.screen instanceof StudioScreen || minecraft.screen instanceof ScheduleEditScreen
                    || minecraft.screen instanceof PrivatePreviewScreen) minecraft.setScreen(null);
            minecraft.gui.getChat().addMessage(Component.literal(snapshot.message()));
            return;
        }
        if (minecraft.screen instanceof StudioScreen studio) {
            studio.accept(snapshot);
        } else if (snapshot.config() != null) {
            minecraft.setScreen(new StudioScreen(snapshot));
        } else if (!snapshot.message().isBlank()) {
            minecraft.gui.getChat().addMessage(Component.literal(snapshot.message()));
        }
    }
}
