package dev.anya.restartstudio.text;

import net.minecraft.ChatFormatting;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.MutableComponent;
import net.minecraft.network.chat.Style;
import net.minecraft.network.chat.TextColor;

/** Literal text only. No JSON component parser, links, click actions, obfuscation, or command evaluation. */
public final class MessageStyler {
    private MessageStyler() { }

    public static MutableComponent render(String text) {
        MutableComponent result = Component.empty();
        Style style = Style.EMPTY;
        StringBuilder part = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            if ((c == '&' || c == '\u00a7') && i + 1 < text.length()) {
                char code = Character.toLowerCase(text.charAt(i + 1));
                Style next = null;
                int consumed = 1;
                if (code == '#' && i + 7 < text.length()) {
                    String hex = text.substring(i + 2, i + 8);
                    if (hex.matches("[0-9a-fA-F]{6}")) {
                        next = style.withColor(TextColor.fromRgb(Integer.parseInt(hex, 16)));
                        consumed = 7;
                    }
                } else {
                    ChatFormatting format = ChatFormatting.getByCode(code);
                    if (format != null && format != ChatFormatting.OBFUSCATED) {
                        next = format == ChatFormatting.RESET ? Style.EMPTY : style.applyFormat(format);
                    }
                }
                if (next != null) {
                    if (!part.isEmpty()) result.append(Component.literal(part.toString()).setStyle(style));
                    part.setLength(0);
                    style = next;
                    i += consumed;
                    continue;
                }
                // Drop raw section sign codes that could bypass the styling whitelist.
                if (c == '\u00a7') { i++; continue; }
            }
            if (c == '\n') { part.append(' '); continue; }
            if (!Character.isISOControl(c) && c != '\u202e' && c != '\u202d'
                    && c != '\u202a' && c != '\u202b' && c != '\u202c'
                    && !(c >= '\u2066' && c <= '\u2069')) part.append(c);
        }
        if (!part.isEmpty()) result.append(Component.literal(part.toString()).setStyle(style));
        return result;
    }

    /** Fallback remains readable even on vanilla clients with no resource-pack glyphs. */
    public static String plain(String text) {
        String value = text.replaceAll("(?i)[&\u00a7]#[0-9a-f]{6}", "")
                .replaceAll("(?i)[&\u00a7][0-9a-fklmnor]", "")
                .replaceAll(":([a-zA-Z0-9_+\\-]+):", "[$1]");
        StringBuilder result = new StringBuilder();
        value.codePoints().forEach(cp -> {
            if (cp >= 32 && cp <= 126) result.append((char) cp);
            else if (cp == '\n' || cp == '\r' || cp == '\t') result.append(' ');
        });
        String cleaned = result.toString().strip();
        return cleaned.isEmpty() ? "[Server] Scheduled maintenance." : cleaned;
    }
}
