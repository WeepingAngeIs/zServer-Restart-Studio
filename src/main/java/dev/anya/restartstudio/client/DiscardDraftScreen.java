package dev.anya.restartstudio.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Local draft protection, with no packet or server-side action of its own. */
final class DiscardDraftScreen extends StudioPanelScreen {
    private final Screen previous;
    private final Runnable discard;

    DiscardDraftScreen(Screen previous, Runnable discard) {
        super(Component.literal("Discard your unsaved draft?"));
        this.previous = previous;
        this.discard = discard;
    }

    @Override protected void init() {
        layoutPanel(340, 132);
        int w = Math.min(130, (panelWidth - 25) / 2);
        addRenderableWidget(new SilentButton(panelLeft + panelWidth / 2 - w - 4, panelTop + panelHeight / 2 + 16, w, "Keep editing", this::onClose));
        addRenderableWidget(new SilentButton(panelLeft + panelWidth / 2 + 4, panelTop + panelHeight / 2 + 16, w, "Discard draft", discard));
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        paintPanel(graphics, 0, 0);
        String heading = font.plainSubstrByWidth(title.getString(), panelWidth - 20);
        String explanation = font.plainSubstrByWidth("Approved server settings will stay as they are.", panelWidth - 20);
        backedLabel(graphics, heading, (panelWidth - font.width(heading)) / 2, panelHeight / 2 - 24, 0xFFE0C8FF);
        backedLabel(graphics, explanation, (panelWidth - font.width(explanation)) / 2, panelHeight / 2 - 8, 0xFFB7C4D7);
        super.render(graphics, mouseX, mouseY, partialTick);
    }
    @Override public void onClose() { minecraft.setScreen(previous); }
}
