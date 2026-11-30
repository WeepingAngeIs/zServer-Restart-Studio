package dev.anya.restartstudio.client;

import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.net.StudioNetwork;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/** A paged native form, so even a small GUI scale never clips schedule controls. */
public final class ScheduleEditScreen extends Screen {
    private record FieldSpec(String key, String name, String help, int max) { }
    private record Label(int y, String text) { }
    private final StudioScreen previous;
    private final ScheduleSpec schedule;
    private final Map<String, String> values = new LinkedHashMap<>();
    private final List<Label> labels = new ArrayList<>();
    private int page;
    private int pages;
    private String feedback = "These changes stay in your draft until Save & apply.";
    private boolean error;

    public ScheduleEditScreen(StudioScreen previous, ScheduleSpec existing) {
        super(Component.literal(existing == null ? "Add a schedule" : "Edit schedule"));
        this.previous = previous;
        if (existing == null) {
            schedule = new ScheduleSpec();
            schedule.id = UUID.randomUUID().toString();
            schedule.name = "Maintenance";
            schedule.enabled = true;
            schedule.kind = ScheduleSpec.Kind.DAILY;
            schedule.time = "09:00";
            schedule.date = LocalDate.now().plusDays(1).toString();
            schedule.days = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));
            schedule.reason = "Scheduled maintenance";
        } else schedule = StudioNetwork.GSON.fromJson(StudioNetwork.GSON.toJson(existing), ScheduleSpec.class);
        values.put("name", schedule.name);
        values.put("time", schedule.time);
        values.put("date", schedule.date == null ? LocalDate.now().plusDays(1).toString() : schedule.date);
        values.put("days", schedule.days == null ? "1, 2, 3, 4, 5, 6, 7" : schedule.days.stream().map(String::valueOf).collect(Collectors.joining(", ")));
        values.put("reason", schedule.reason);
    }

    @Override protected void init() {
        labels.clear();
        addRenderableWidget(new SilentButton(8, 30, Math.min(142, (width - 24) / 2), "Type: " + schedule.kind, () -> {
            ScheduleSpec.Kind[] kinds = ScheduleSpec.Kind.values();
            schedule.kind = kinds[(schedule.kind.ordinal() + 1) % kinds.length];
            page = 0;
            rebuildWidgets();
        }));
        addRenderableWidget(new SilentButton(width - 132, 30, 124, schedule.enabled ? "Schedule enabled" : "Schedule disabled", () -> {
            schedule.enabled = !schedule.enabled;
            rebuildWidgets();
        }));
        List<FieldSpec> specs = new ArrayList<>();
        specs.add(new FieldSpec("name", "Schedule name", "A short name shown to operators and in the {schedule} placeholder.", 64));
        specs.add(new FieldSpec("time", "Local time (24-hour HH:mm)", "This is interpreted in the Studio's configured server time zone, not your client zone.", 5));
        if (schedule.kind == ScheduleSpec.Kind.ONCE)
            specs.add(new FieldSpec("date", "One-off date (yyyy-MM-dd)", "The date in the Studio's configured time zone. Already-past runs are not caught up.", 10));
        if (schedule.kind == ScheduleSpec.Kind.WEEKLY)
            specs.add(new FieldSpec("days", "Days: Mon=1 ... Sun=7", "Comma-separated weekdays. For example 1, 3, 5 means Monday, Wednesday and Friday.", 30));
        specs.add(new FieldSpec("reason", "Reason", "Inserted literally in {reason}; never executed as a command.", 160));
        int capacity = Math.max(1, (height - 143) / 42);
        pages = Math.max(1, (specs.size() + capacity - 1) / capacity);
        page = Math.max(0, Math.min(page, pages - 1));
        for (int i = page * capacity, row = 0; i < Math.min(specs.size(), (page + 1) * capacity); i++, row++) {
            FieldSpec spec = specs.get(i);
            int y = 62 + row * 42;
            labels.add(new Label(y, spec.name()));
            EditBox box = new EditBox(font, 8, y + 13, width - 16, 19, Component.literal(spec.name()));
            box.setMaxLength(spec.max());
            box.setValue(values.get(spec.key()) == null ? "" : values.get(spec.key()));
            box.setResponder(value -> values.put(spec.key(), value));
            box.setTooltip(Tooltip.create(Component.literal(spec.help())));
            addRenderableWidget(box);
        }
        SilentButton left = new SilentButton(8, height - 80, 30, "<", () -> { page--; rebuildWidgets(); });
        left.active = page > 0;
        addRenderableWidget(left);
        SilentButton right = new SilentButton(90, height - 80, 30, ">", () -> { page++; rebuildWidgets(); });
        right.active = page + 1 < pages;
        addRenderableWidget(right);
        addRenderableWidget(new SilentButton(8, height - 26, 126, "Keep in draft", this::apply));
        addRenderableWidget(new SilentButton(width - 100, height - 26, 92, "Cancel edit", this::onClose));
    }

    private void apply() {
        try {
            schedule.name = values.get("name").trim();
            if (schedule.name.isBlank()) throw new IllegalArgumentException("Give this schedule a name.");
            schedule.time = values.get("time").trim();
            if (!schedule.time.matches("\\d{2}:\\d{2}")) throw new IllegalArgumentException("Use a 24-hour time such as 09:00.");
            LocalTime.parse(schedule.time);
            schedule.date = values.get("date").trim();
            if (schedule.kind == ScheduleSpec.Kind.ONCE) LocalDate.parse(schedule.date);
            schedule.days = Arrays.stream(values.get("days").split(",", -1)).map(String::trim).map(Integer::parseInt)
                    .distinct().sorted().collect(Collectors.toCollection(ArrayList::new));
            if (schedule.days.stream().anyMatch(day -> day < 1 || day > 7)) throw new IllegalArgumentException("Weekdays must be 1 to 7.");
            schedule.reason = values.get("reason").trim();
            schedule.validate();
            previous.putSchedule(schedule);
            minecraft.setScreen(previous);
        } catch (RuntimeException invalid) {
            error = true;
            feedback = invalid.getMessage() == null ? "Check your schedule values." : invalid.getMessage();
        }
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        graphics.fill(0, 0, width, height, 0xFF111625);
        graphics.fill(0, 0, width, 54, 0xFF1B2236);
        graphics.drawString(font, title, 9, 10, 0xFFE0C8FF, false);
        for (Label label : labels) graphics.drawString(font, label.text(), 10, label.y(), 0xFFD5DCEC, false);
        graphics.drawString(font, (page + 1) + " / " + pages, 46, height - 74, 0xFFB7C4D7, false);
        List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(feedback), width - 18);
        for (int i = 0; i < Math.min(2, lines.size()); i++) graphics.drawString(font, lines.get(i), 9, height - 53 + i * 10, error ? 0xFFFFB5BB : 0xFFB7C4D7, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }
    @Override public void renderBackground(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) { }
    @Override public boolean isPauseScreen() { return false; }
    @Override public void onClose() { minecraft.setScreen(previous); }
    @Override public boolean keyPressed(int key, int scan, int modifiers) {
        if (key == GLFW.GLFW_KEY_PAGE_DOWN && page + 1 < pages) { page++; rebuildWidgets(); return true; }
        if (key == GLFW.GLFW_KEY_PAGE_UP && page > 0) { page--; rebuildWidgets(); return true; }
        return super.keyPressed(key, scan, modifiers);
    }
    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (y > 55 && y < height - 60 && dy != 0) {
            int next = Math.max(0, Math.min(pages - 1, page + (dy < 0 ? 1 : -1)));
            if (next != page) { page = next; rebuildWidgets(); return true; }
        }
        return super.mouseScrolled(x, y, dx, dy);
    }
}
