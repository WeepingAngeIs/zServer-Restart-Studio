package dev.anya.restartstudio.client;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** A local, non-pausing panel. Pixels outside it are left to the live world. */
abstract class StudioPanelScreen extends Screen {
    protected int panelLeft, panelTop, panelWidth, panelHeight;

    protected StudioPanelScreen(Component title) { super(title); }

    protected final void layoutPanel(int preferredWidth, int preferredHeight) {
        int horizontalMargin = width >= 400 ? 24 : 12;
        int verticalMargin = height >= 240 ? 15 : 8;
        panelWidth = Math.min(preferredWidth, width - horizontalMargin * 2);
        panelHeight = Math.min(preferredHeight, height - verticalMargin * 2);
        panelLeft = (width - panelWidth) / 2;
        panelTop = (height - panelHeight) / 2;
    }

    protected final void paintPanel(GuiGraphics graphics, int headerHeight, int footerHeight) {
        // The body retains 56% of the world color. Stronger backing is local to
        // headings, feedback, text labels and the native widgets themselves.
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0x70111625);
        if (headerHeight > 0) graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + headerHeight, 0xD81B2236);
        if (footerHeight > 0) graphics.fill(panelLeft, panelTop + panelHeight - footerHeight,
                panelLeft + panelWidth, panelTop + panelHeight, 0xD81B2236);
        graphics.fill(panelLeft, panelTop, panelLeft + panelWidth, panelTop + 1, 0xA08898B6);
        graphics.fill(panelLeft, panelTop + panelHeight - 1, panelLeft + panelWidth, panelTop + panelHeight, 0xA08898B6);
        graphics.fill(panelLeft, panelTop, panelLeft + 1, panelTop + panelHeight, 0xA08898B6);
        graphics.fill(panelLeft + panelWidth - 1, panelTop, panelLeft + panelWidth, panelTop + panelHeight, 0xA08898B6);
    }

    protected final void panelText(GuiGraphics graphics, String text, int x, int y, int color) {
        graphics.drawString(font, font.plainSubstrByWidth(text, panelWidth - x - 8), panelLeft + x, panelTop + y, color, false);
    }

    protected final void backedLabel(GuiGraphics graphics, String text, int x, int y, int color) {
        String clipped = font.plainSubstrByWidth(text, panelWidth - x - 8);
        graphics.fill(panelLeft + x - 2, panelTop + y - 1,
                panelLeft + x + font.width(clipped) + 2, panelTop + y + font.lineHeight + 1, 0xBB111625);
        graphics.drawString(font, clipped, panelLeft + x, panelTop + y, color, false);
    }

    protected final boolean inPanelContent(double x, double y, int top, int bottom) {
        return x >= panelLeft && x < panelLeft + panelWidth && y >= panelTop + top && y < panelTop + bottom;
    }

    // Never call vanilla's full-screen menu background, blur or dim pass.
    @Override public final void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) { }
    @Override public final boolean isPauseScreen() { return false; }
}
