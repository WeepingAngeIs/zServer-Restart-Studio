package dev.anya.restartstudio.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Local draft protection, with no packet or server-side action of its own. */
final class DiscardDraftScreen extends Screen {
    private final Screen previous;
    private final Runnable discard;

    DiscardDraftScreen(Screen previous, Runnable discard) {
        super(Component.literal("Discard your unsaved draft?"));
        this.previous = previous;
        this.discard = discard;
    }

    @Override protected void init() {
        int w = Math.min(130, (width - 25) / 2);
        addRenderableWidget(new SilentButton(width / 2 - w - 4, height / 2 + 16, w, "Keep editing", this::onClose));
        addRenderableWidget(new SilentButton(width / 2 + 4, height / 2 + 16, w, "Discard draft", discard));
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xFF111625);
        graphics.drawCenteredString(font, title, width / 2, height / 2 - 24, 0xFFE0C8FF);
        graphics.drawCenteredString(font, "Approved server settings will stay as they are.", width / 2, height / 2 - 8, 0xFFB7C4D7);
        super.render(graphics, mouseX, mouseY, partialTick);
    }
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) { }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(previous); }
}
