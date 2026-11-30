package dev.anya.restartstudio.client.mixin;

import com.llamalad7.mixinextras.injector.ModifyExpressionValue;
import dev.anya.restartstudio.client.StudioChatSequences;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.util.FormattedCharSequence;
import org.spongepowered.asm.mixin.Mixin;
import org.spongepowered.asm.mixin.injection.At;

import java.util.List;

@Mixin(ChatComponent.class)
public abstract class StudioChatWrappingMixin {
    // Use the enclosing GuiMessage's original Component identity. Emojiful changes
    // wrapComponents' local FormattedText argument before it returns, so an inner
    // RETURN injection cannot safely recover ownership from that changed argument.
    @ModifyExpressionValue(method = "addMessageToDisplayQueue", at = @At(value = "INVOKE",
            target = "Lnet/minecraft/client/gui/components/ComponentRenderUtils;wrapComponents(Lnet/minecraft/network/chat/FormattedText;ILnet/minecraft/client/gui/Font;)Ljava/util/List;"))
    private List<FormattedCharSequence> restartstudio$preserveStyledLetters(List<FormattedCharSequence> original,
                                                                           GuiMessage message) {
        return StudioChatSequences.afterWrap(message.content(), original);
    }
}
