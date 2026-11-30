package dev.anya.restartstudio.client.mixin;

import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.font.FontSet;
import net.minecraft.resources.ResourceLocation;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.gen.Invoker;

/** Uses mapped vanilla font lookup so an absent Unicode glyph can select readable fallback. */
@Mixin(Font.class)
public interface FontAccess {
    @Invoker("getFontSet") FontSet restartstudio$getFontSet(ResourceLocation font);
}
