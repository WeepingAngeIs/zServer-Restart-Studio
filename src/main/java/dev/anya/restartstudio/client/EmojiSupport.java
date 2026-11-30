package dev.anya.restartstudio.client;

import net.neoforged.fml.ModList;
import dev.anya.restartstudio.client.mixin.FontAccess;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.font.glyphs.SpecialGlyphs;
import net.minecraft.network.chat.Style;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.Collection;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Optional, fail-closed adapter for the installed Emojiful 5.2.4 public API.
 * No classes from that mod are linked into this JAR and no image is downloaded by us.
 * Emojiful retains ownership of its catalog, cache, animation and renderer.
 */
public final class EmojiSupport {
    private static final Pattern ALIAS = Pattern.compile(":([^\\s:]{1,96}):");
    private static final String EMOJI_LIST = "com.hrznstudio.emojiful.Constants";
    private static final String SERVICES = "com.hrznstudio.emojiful.platform.Services";

    private EmojiSupport() { }

    public record Choice(String text, boolean fallback, String explanation) { }

    /** Must be called on the client/render thread: checkLoad belongs to Emojiful. */
    public static Choice choose(String rich, String fallback) {
        String safeFallback = readableFallback(plainAliases(fallback == null || fallback.isBlank() ? rich : fallback));
        if (rich == null || rich.isBlank()) return new Choice(safeFallback, true, "Plain text");
        if (!supportsText(ALIAS.matcher(rich).replaceAll("")))
            return new Choice(safeFallback, true, "Plain text — a character is missing from the active chat font");
        Matcher aliases = ALIAS.matcher(rich);
        if (!aliases.find()) return new Choice(rich, false, "Standard chat styling");
        if (!ModList.get().isLoaded("emojiful"))
            return new Choice(safeFallback, true, "Plain text — Emojiful is not installed");
        try {
            Class<?> services = Class.forName(SERVICES);
            Object config = services.getField("CONFIG").get(null);
            Class<?> configInterface = Class.forName("com.hrznstudio.emojiful.platform.services.IConfigHelper");
            if (!Boolean.TRUE.equals(configInterface.getMethod("renderEmoji").invoke(config)))
                return new Choice(safeFallback, true, "Plain text — emoji rendering is disabled");
            boolean gifs = Boolean.TRUE.equals(configInterface.getMethod("loadGifEmojis").invoke(config));
            Object catalog = Class.forName(EMOJI_LIST).getField("EMOJI_LIST").get(null);
            if (!(catalog instanceof Collection<?> entries))
                return new Choice(safeFallback, true, "Plain text — emoji catalog is unavailable");
            aliases.reset();
            while (aliases.find()) {
                String alias = aliases.group();
                Object match = null;
                for (Object entry : entries) {
                    Object names = entry.getClass().getField("strings").get(entry);
                    if (names instanceof Collection<?> strings && strings.stream().anyMatch(name -> alias.equalsIgnoreCase(String.valueOf(name)))) {
                        match = entry;
                        break;
                    }
                }
                if (match == null)
                    return new Choice(safeFallback, true, "Plain text — " + alias + " is not in the installed catalog");
                Method request = match.getClass().getMethod("checkLoad");
                request.invoke(match);
                Field finished = match.getClass().getField("finishedLoading");
                Object resources = match.getClass().getField("frames").get(match);
                if (!finished.getBoolean(match) || !(resources instanceof List<?> frames) || frames.isEmpty())
                    return new Choice(safeFallback, true, "Plain text — " + alias + " is still loading");
                for (Object frame : frames) {
                    String path = String.valueOf(frame);
                    if (path.contains("textures/gui/26d4.png") || path.contains("textures/gui/26a0.png"))
                        return new Choice(safeFallback, true, "Plain text — " + alias + " could not load");
                }
                if (frames.size() > 1 && !gifs)
                    return new Choice(safeFallback, true, "Plain text — animated emoji are disabled");
            }
            return new Choice(rich, false, "Installed Emojiful chat renderer");
        } catch (ReflectiveOperationException | LinkageError | RuntimeException unavailable) {
            return new Choice(safeFallback, true, "Plain text — this emoji bridge is not supported");
        }
    }

    private static String plainAliases(String value) {
        if (value == null) return "Server stopping for maintenance.";
        return ALIAS.matcher(value).replaceAll("[$1]");
    }

    private static boolean supportsText(String value) {
        return value.codePoints().allMatch(EmojiSupport::hasGlyph);
    }

    private static boolean hasGlyph(int point) {
        if (Character.isWhitespace(point)) return true;
        try {
            var set = ((FontAccess)Minecraft.getInstance().font).restartstudio$getFontSet(Style.DEFAULT_FONT);
            return set.getGlyphInfo(point, false) != SpecialGlyphs.MISSING;
        } catch (RuntimeException | LinkageError unavailable) {
            // Text fallback still works if a replacement font does not retain vanilla lookup.
            return point >= 32 && point <= 126;
        }
    }

    private static String readableFallback(String value) {
        StringBuilder readable = new StringBuilder();
        value.codePoints().forEach(point -> {
            if (hasGlyph(point)) readable.appendCodePoint(point);
            else readable.append("[U+").append(Integer.toHexString(point).toUpperCase(java.util.Locale.ROOT)).append(']');
        });
        return readable.toString();
    }
}
