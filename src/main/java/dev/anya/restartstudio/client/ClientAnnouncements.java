package dev.anya.restartstudio.client;

import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.text.MessageStyler;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.network.chat.Component;

/** One component builder and the vanilla ChatComponent are used for both delivery and preview. */
public final class ClientAnnouncements {
    private ClientAnnouncements() { }

    public record Rendered(Component component, boolean fallback, String explanation) { }

    public static Rendered render(String text, String fallback) {
        EmojiSupport.Choice choice = EmojiSupport.choose(text, fallback);
        return new Rendered(MessageStyler.render(choice.text()), choice.fallback(), choice.explanation());
    }

    public static void deliver(StudioNetwork.AnnouncementPayload payload) {
        Minecraft minecraft = Minecraft.getInstance();
        if (minecraft.player == null) return;
        if (payload.preview()) {
            minecraft.setScreen(new PrivatePreviewScreen(minecraft.screen, payload.text(), payload.fallback()));
            return;
        }
        Rendered rendered = render(payload.text(), payload.fallback());
        minecraft.gui.getChat().addMessage(StudioChatSequences.own(rendered.component()));
    }

    public static void add(ChatComponent chat, String text, String fallback) {
        chat.addMessage(StudioChatSequences.own(render(text, fallback).component()));
    }
}
