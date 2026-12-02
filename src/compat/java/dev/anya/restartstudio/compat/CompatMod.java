package dev.anya.restartstudio.compat;

import net.neoforged.fml.common.Mod;

/** New compatibility driver only; never included in or substituted for the frozen mod JAR. */
@Mod("restartstudio_compat")
public final class CompatMod {
    public CompatMod() {
        if (!Boolean.getBoolean("restartstudio.compat")) {
            throw new IllegalStateException("The disposable compatibility driver requires restartstudio.compat=true.");
        }
        CompatServerObserver.register();
    }
}
