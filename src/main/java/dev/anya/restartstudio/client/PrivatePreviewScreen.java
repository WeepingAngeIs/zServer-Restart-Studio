package dev.anya.restartstudio.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

/**
 * A separate vanilla chat renderer, with no command box, broadcasts or live-history writes.
 * It has no networking methods and never owns scheduler state.
 */
public final class PrivatePreviewScreen extends Screen {
    private final Screen previous;
    private final String text;
    private final String fallback;
    private ChatComponent chat;
    private String resolved;
    private String explanation = "Preparing private chat preview";
    private int ticks;

    public PrivatePreviewScreen(Screen previous, String text, String fallback) {
        super(Component.literal("Private announcement preview"));
        this.previous = previous;
        this.text = text;
        this.fallback = fallback;
    }

    @Override protected void init() {
        chat = new ChatComponent(minecraft);
        resolved = null;
        updateMessage();
        addRenderableWidget(new SilentButton(width / 2 - 75, height - 26, 150, "Return to Studio", this::onClose));
    }

    @Override public void tick() {
        if (++ticks % 10 == 0) updateMessage();
        chat.tick();
    }

    private void updateMessage() {
        ClientAnnouncements.Rendered rendered = ClientAnnouncements.render(text, fallback);
        explanation = rendered.explanation();
        String newResolved = rendered.component().getString() + rendered.fallback();
        if (!newResolved.equals(resolved)) {
            chat.clearMessages(false);
            chat.addMessage(StudioChatSequences.own(rendered.component()));
            resolved = newResolved;
        }
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        int cardWidth = Math.min(420, width - (width >= 400 ? 48 : 24));
        int cardLeft = (width - cardWidth) / 2;
        int cardTop = 15;
        // Only this small header and vanilla chat's own local line backing are
        // tinted. The preview never covers or blurs the full live world.
        graphics.fill(cardLeft, cardTop, cardLeft + cardWidth, cardTop + 54, 0xD81B2236);
        graphics.drawCenteredString(font, title, width / 2, cardTop + 7, 0xFFE1D4FF);
        graphics.drawCenteredString(font, font.plainSubstrByWidth("Only you can see this. No stop is scheduled.", cardWidth - 16), width / 2, cardTop + 22, 0xFFC4C9D9);
        graphics.drawCenteredString(font, font.plainSubstrByWidth(explanation, cardWidth - 16), width / 2, cardTop + 37, 0xFFBAC7D8);
        graphics.enableScissor(0, cardTop + 59, width, height - 34);
        try {
            // The same vanilla chat renderer uses the same Font mixins as real announcements.
            chat.render(graphics, minecraft.gui.getGuiTicks(), mouseX, mouseY, true);
        } finally {
            graphics.disableScissor();
        }
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) { }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(previous); }
    @Override public boolean keyPressed(int keyCode, int scanCode, int modifiers) {
        if (keyCode == GLFW.GLFW_KEY_ESCAPE) { onClose(); return true; }
        return super.keyPressed(keyCode, scanCode, modifiers);
    }
    @Override public boolean mouseScrolled(double mouseX, double mouseY, double dx, double dy) {
        chat.scrollChat((int)Math.copySign(3, dy));
        return true;
    }

    public String explanation() { return explanation; }
    public String resolvedText() { return resolved == null ? "" : resolved; }
}
