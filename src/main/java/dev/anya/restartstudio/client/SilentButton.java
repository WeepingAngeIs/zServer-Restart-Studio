package dev.anya.restartstudio.client;

import net.minecraft.client.gui.components.Button;
import net.minecraft.client.sounds.SoundManager;
import net.minecraft.network.chat.Component;

/** Every Studio control is quiet, including the button that opens a preview. */
public final class SilentButton extends Button {
    public SilentButton(int x, int y, int width, String label, Runnable action) {
        super(x, y, width, 20, Component.literal(label), ignored -> action.run(), DEFAULT_NARRATION);
    }

    @Override public void playDownSound(SoundManager soundManager) { }
}
