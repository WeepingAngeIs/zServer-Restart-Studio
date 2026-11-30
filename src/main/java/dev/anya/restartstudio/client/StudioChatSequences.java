package dev.anya.restartstudio.client;

import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.FormattedCharSink;
import net.neoforged.fml.ModList;

import java.lang.ref.WeakReference;
import java.util.ArrayList;
import java.util.List;

/**
 * Compatibility for Emojiful 5.2.4's wrapped styled sequences. Its emoji offset map
 * uses absolute UTF-16 positions, while vanilla's concatenated style spans can
 * restart their sink positions. Reindex only Studio-owned chat lines after the
 * normal wrapping call; preserve every code point, Style, line and renderer.
 */
public final class StudioChatSequences {
    private static final int MAX_OWNERS = 256; // vanilla retains at most 100 chat messages
    private static final List<WeakReference<Component>> OWNERS = new ArrayList<>();

    private StudioChatSequences() { }

    public static Component own(Component component) {
        OWNERS.removeIf(reference -> reference.get() == null);
        for (WeakReference<Component> reference : OWNERS) if (reference.get() == component) return component;
        if (OWNERS.size() >= MAX_OWNERS) OWNERS.removeFirst();
        OWNERS.add(new WeakReference<>(component));
        return component;
    }

    public static List<FormattedCharSequence> afterWrap(Component owner, List<FormattedCharSequence> original) {
        if (!ModList.get().isLoaded("emojiful") || !owned(owner)) return original;
        List<FormattedCharSequence> adjusted = new ArrayList<>(original.size());
        for (FormattedCharSequence line : original) adjusted.add(new IndexedLine(line));
        return adjusted;
    }

    private static boolean owned(Component candidate) {
        boolean found = false;
        for (int i = OWNERS.size() - 1; i >= 0; i--) {
            Component value = OWNERS.get(i).get();
            if (value == null) OWNERS.remove(i);
            else if (value == candidate) found = true;
        }
        return found;
    }

    private record IndexedLine(FormattedCharSequence source) implements FormattedCharSequence {
        @Override public boolean accept(FormattedCharSink sink) {
            int[] offset = { 0 };
            return source.accept((ignoredSpanOffset, style, codePoint) -> {
                int position = offset[0];
                offset[0] += Character.charCount(codePoint);
                return sink.accept(position, style, codePoint);
            });
        }
    }
}
