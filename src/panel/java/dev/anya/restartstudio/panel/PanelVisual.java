package dev.anya.restartstudio.panel;

import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.restartstudio.client.PrivatePreviewScreen;
import dev.anya.restartstudio.client.ScheduleEditScreen;
import dev.anya.restartstudio.client.StudioScreen;
import java.lang.reflect.Field;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;

/** Read-only geometry and original-framebuffer checks; never edits screenshots. */
public final class PanelVisual {
    public record Rect(int x, int y, int width, int height, String kind, String text) {
        int right() { return x + width; }
        int bottom() { return y + height; }
        boolean intersects(Rect other) { return x < other.right() && right() > other.x && y < other.bottom() && bottom() > other.y; }
        boolean covers(double px, double py, int margin) { return px >= x - margin && px < right() + margin && py >= y - margin && py < bottom() + margin; }
    }
    public record Layout(String screen, Rect panel, List<Rect> controls, List<Rect> text) { }
    private PanelVisual() { }
    public static Object field(Object object, String name) {
        for (Class<?> type = object.getClass(); type != null; type = type.getSuperclass()) {
            try { Field field = type.getDeclaredField(name); field.setAccessible(true); return field.get(object); }
            catch (NoSuchFieldException next) { }
            catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
        }
        throw new IllegalStateException("Missing observed field: " + name);
    }
    public static Rect panel(Screen screen) {
        if (screen instanceof PrivatePreviewScreen) {
            int w = Math.min(420, screen.width - (screen.width >= 400 ? 48 : 24));
            return new Rect((screen.width - w) / 2, 15, w, 54, "preview header", "");
        }
        return new Rect((int)field(screen, "panelLeft"), (int)field(screen, "panelTop"),
                (int)field(screen, "panelWidth"), (int)field(screen, "panelHeight"), "settings panel", "");
    }
    public static Layout inspect(Screen screen) {
        var mc = Minecraft.getInstance(); var font = mc.font;
        Rect panel = panel(screen);
        PanelSupport.require(panel.x >= 12 && panel.y >= 12 && panel.right() <= screen.width - 12
                && panel.bottom() <= screen.height - 12, "Panel leaves insufficient visible world margin.");
        PanelSupport.require(panel.width <= 420 && panel.height <= 288
                && (double)panel.width * panel.height / (screen.width * screen.height) < .81, "Panel is not compact.");
        List<Rect> controls = new ArrayList<>(), labels = new ArrayList<>();
        for (var child : screen.children()) if (child instanceof AbstractWidget w && w.visible) {
            Rect rect = new Rect(w.getX(), w.getY(), w.getWidth(), w.getHeight(), w.getClass().getSimpleName(), w.getMessage().getString());
            PanelSupport.require(rect.x >= 0 && rect.y >= 0 && rect.right() <= screen.width && rect.bottom() <= screen.height, "Control clipped: " + rect.text);
            if (!(screen instanceof PrivatePreviewScreen)) PanelSupport.require(rect.x >= panel.x && rect.y >= panel.y
                    && rect.right() <= panel.right() && rect.bottom() <= panel.bottom(), "Control escaped local panel: " + rect.text);
            if (w instanceof Button) PanelSupport.require(font.width(rect.text) <= rect.width - 4, "Button label exceeds its backing: " + rect.text);
            controls.add(rect);
        }
        if (screen instanceof StudioScreen || screen instanceof ScheduleEditScreen) {
            for (Object value : (List<?>)field(screen, "labels")) {
                String text = (String)field(value, "text"); int y = (int)field(value, "y");
                int x = screen instanceof StudioScreen ? (int)field(value, "x") : 10;
                String clipped = font.plainSubstrByWidth(text, panel.width - x - 8);
                labels.add(new Rect(panel.x + x, panel.y + y, font.width(clipped), font.lineHeight, "label", clipped));
            }
            String feedback = (String)field(screen, "feedback");
            var lines = font.split(Component.literal(feedback == null ? "" : feedback), panel.width - 18);
            int top = screen instanceof StudioScreen ? 55 : 53;
            for (int i = 0; i < Math.min(2, lines.size()); i++) labels.add(new Rect(panel.x + 9,
                    panel.bottom() - top + i * 10, font.width(lines.get(i)), font.lineHeight, "feedback", feedback));
            if (screen instanceof ScheduleEditScreen) {
                String page = ((int)field(screen, "page") + 1) + " / " + field(screen, "pages");
                labels.add(new Rect(panel.x + 46, panel.bottom() - 74, font.width(page), font.lineHeight, "pagination", page));
            }
        }
        for (int i = 0; i < controls.size(); i++) for (int j = i + 1; j < controls.size(); j++)
            PanelSupport.require(!controls.get(i).intersects(controls.get(j)), "Controls overlap: " + controls.get(i).text + " / " + controls.get(j).text);
        for (int i = 0; i < labels.size(); i++) {
            Rect label = labels.get(i);
            PanelSupport.require(label.x >= panel.x && label.y >= panel.y && label.right() <= panel.right()
                    && label.bottom() <= panel.bottom(), "Text escaped local backing: " + label.text);
            for (Rect control : controls) PanelSupport.require(!label.intersects(control), "Text overlaps control: " + label.text + " / " + control.text);
            for (int j = i + 1; j < labels.size(); j++) PanelSupport.require(!label.intersects(labels.get(j)), "Text rows overlap.");
        }
        return new Layout(screen.getClass().getSimpleName(), panel, controls, labels);
    }
    public static Map<String, Object> outsideWorld(NativeImage current, Path original, Layout layout) throws Exception {
        var mc = Minecraft.getInstance(); double scale = mc.getWindow().getGuiScale();
        try (var stream = Files.newInputStream(original); NativeImage baseline = NativeImage.read(stream)) {
            PanelSupport.require(baseline.getWidth() == current.getWidth() && baseline.getHeight() == current.getHeight(), "World comparison dimensions differ.");
            long count = 0, close = 0, totalError = 0;
            int y0 = current.getHeight() / 5, y1 = current.getHeight() * 3 / 5;
            int leftEnd = (int)((layout.panel.x - 4) * scale), rightStart = (int)((layout.panel.right() + 4) * scale);
            for (int y = y0; y < y1; y += 2) for (int x = 8; x < current.getWidth() - 8; x += 2) {
                if (x >= leftEnd && x <= rightStart) continue;
                int a = baseline.getPixelRGBA(x, y), b = current.getPixelRGBA(x, y), max = 0;
                for (int shift : new int[] {0, 8, 16}) {
                    int error = Math.abs((a >>> shift & 255) - (b >>> shift & 255));
                    totalError += error; max = Math.max(max, error);
                }
                count++; if (max <= 10) close++;
            }
            double mean = (double)totalError / Math.max(1, count * 3), fraction = (double)close / Math.max(1, count);
            PanelSupport.require(count >= 500 && mean < 4 && fraction >= .97,
                    "World outside panel was altered or obscured: mean=" + mean + ", unchanged=" + fraction);
            return Map.of("baseline", original.getFileName().toString(), "sampledPixels", count,
                    "meanChannelDifference", mean, "fractionWithin10", fraction, "status", "PASS",
                    "scope", "Actual original framebuffer flank pixels compared with the same stationary connected world; no full-screen tint/blur allowed.");
        }
    }
    public static Map<String, Object> behindPanel(NativeImage current, Path original, Layout layout) throws Exception {
        double scale = Minecraft.getInstance().getWindow().getGuiScale();
        try (var stream = Files.newInputStream(original); NativeImage baseline = NativeImage.read(stream)) {
            long samples = 0; double retained = 0;
            Rect p = layout.panel;
            for (int y = (int)((p.y + 61) * scale); y < (p.bottom() - 61) * scale; y += 3)
                for (int x = (int)((p.x + 5) * scale); x < (p.right() - 5) * scale; x += 3) {
                    final double logicalX = x / scale, logicalY = y / scale;
                    if (layout.controls.stream().anyMatch(r -> r.covers(logicalX, logicalY, 3))
                            || layout.text.stream().anyMatch(r -> r.covers(logicalX, logicalY, 3))) continue;
                    int a = baseline.getPixelRGBA(x, y), b = current.getPixelRGBA(x, y);
                    int[] backing = {17, 22, 37};
                    for (int channel = 0; channel < 3; channel++) {
                        int world = a >>> (channel * 8) & 255, seen = b >>> (channel * 8) & 255;
                        if (world - backing[channel] < 35) continue;
                        retained += (double)(seen - backing[channel]) / (world - backing[channel]); samples++;
                    }
                }
            double fraction = retained / Math.max(1, samples);
            PanelSupport.require(samples >= 500 && fraction > .35 && fraction < .78,
                    "Panel body does not retain readable world detail: fraction=" + fraction + ", samples=" + samples);
            return Map.of("status", "PASS", "sampledChannels", samples, "meanWorldColorRetained", fraction,
                    "scope", "Original framebuffer body pixels, excluding local text/control backing, compared with the same unaltered world capture.");
        }
    }
}
