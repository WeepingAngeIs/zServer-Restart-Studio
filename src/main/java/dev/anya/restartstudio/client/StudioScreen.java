package dev.anya.restartstudio.client;

import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.core.StudioConfig;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.Tooltip;
import net.minecraft.network.chat.Component;
import org.lwjgl.glfw.GLFW;

import java.time.Instant;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Consumer;
import java.util.stream.Collectors;

/** Server-approved snapshots with a private local draft; no authority lives in this screen. */
public final class StudioScreen extends StudioPanelScreen {
    public enum Tab { SCHEDULES, CLOCK, MESSAGES, PENDING }
    private record Label(int x, int y, String text, int color) { }
    private record FieldSpec(String label, String key, String help, int limit) { }
    private static final int TEXT = 0xFFD5DCEC;
    private static final int MUTED = 0xFFA9B6CD;
    private static final int ACCENT = 0xFFE0C8FF;
    private final List<Label> labels = new ArrayList<>();
    private final Map<String, String> text = new LinkedHashMap<>();
    private StudioSnapshot snapshot;
    private StudioConfig draft;
    private Tab tab = Tab.SCHEDULES;
    private int page;
    private int pages = 1;
    private boolean dirty;
    private boolean waiting;
    private boolean error;
    private String feedback;
    private String previewSeconds = "300";
    private String deferMinutes = "5";
    private String previewScheduleId = "";

    public StudioScreen(StudioSnapshot snapshot) {
        super(Component.literal("Server Restart Studio"));
        reset(snapshot);
    }

    private static StudioConfig copy(StudioConfig config) {
        return StudioNetwork.GSON.fromJson(StudioNetwork.GSON.toJson(config), StudioConfig.class);
    }

    private void reset(StudioSnapshot next) {
        snapshot = next;
        draft = copy(next.config());
        text.clear();
        text.put("zone", draft.zoneId);
        text.put("warnings", draft.warningSeconds.stream().map(String::valueOf).collect(Collectors.joining(", ")));
        text.put("deferMinutes", Integer.toString(draft.maxDeferralMinutes));
        text.put("deferCount", Integer.toString(draft.maxDeferrals));
        text.put("warningMessage", draft.warningMessage);
        text.put("warningFallback", draft.warningFallback);
        text.put("finalMessage", draft.finalMessage);
        text.put("finalFallback", draft.finalFallback);
        dirty = false;
        waiting = false;
        error = next.error();
        feedback = next.message();
    }

    public void accept(StudioSnapshot next) {
        waiting = false;
        if (next.error()) {
            error = true;
            feedback = next.message();
            // Keep the revision that this draft was based on. Adopting the newer
            // error snapshot would turn a retry into an unreviewed lost update.
        } else if (next.config() != null) {
            reset(next);
        }
        rebuildWidgets();
    }

    @Override protected void init() {
        layoutPanel(420, 288);
        labels.clear();
        int tabWidth = (panelWidth - 19) / 4;
        String[] names = { "Schedules", "Clock & rules", "Messages", "Next stops" };
        for (Tab item : Tab.values()) {
            String fullName = names[item.ordinal()];
            String visibleName = item == Tab.CLOCK && font.width(fullName) > tabWidth - 8 ? "Clock" : fullName;
            SilentButton button = button(8 + item.ordinal() * (tabWidth + 1), 37, tabWidth,
                    visibleName, () -> { tab = item; page = 0; rebuildWidgets(); });
            if (!visibleName.equals(fullName)) tip(button, fullName);
            button.active = !waiting && tab != item;
        }
        switch (tab) {
            case SCHEDULES -> schedules();
            case CLOCK -> clock();
            case MESSAGES -> messages();
            case PENDING -> pending();
        }
        pagination();
        int footer = panelHeight - 26;
        button(8, footer, 91, waiting ? "Saving..." : "Save & apply", this::save);
        button(104, footer, 68, "Refresh", this::refresh);
        button(panelWidth - 76, footer, 68, "Close", this::onClose);
    }

    private SilentButton button(int x, int y, int w, String value, Runnable action) {
        SilentButton button = new SilentButton(panelLeft + x, panelTop + y, w, value, action);
        button.active = !waiting;
        addRenderableWidget(button);
        return button;
    }

    private void tip(SilentButton button, String help) { button.setTooltip(Tooltip.create(Component.literal(help))); }
    private void label(int x, int y, String value, int color) { labels.add(new Label(x, y, value, color)); }
    private int contentBottom() { return panelHeight - 92; }

    private EditBox field(String name, String value, int x, int y, int w, int limit, Consumer<String> set, String help) {
        EditBox box = new EditBox(font, panelLeft + x, panelTop + y, w, 19, Component.literal(name));
        box.setMaxLength(limit);
        box.setValue(value == null ? "" : value);
        box.setResponder(set);
        box.setEditable(!waiting);
        box.setTooltip(Tooltip.create(Component.literal(help)));
        addRenderableWidget(box);
        return box;
    }

    private void schedules() {
        SilentButton add = button(8, 64, 97, "Add schedule", () -> minecraft.setScreen(new ScheduleEditScreen(this, null)));
        add.active = !waiting && draft.schedules.size() < StudioConfig.MAX_SCHEDULES;
        tip(add,
                "Add a schedule to your draft. It becomes active only after Save & apply.");
        tip(button(110, 64, Math.min(panelWidth - 118, 155), draft.enabled ? "Scheduler: ENABLED" : "Scheduler: INACTIVE", () -> {
            draft.enabled = !draft.enabled;
            changed();
            rebuildWidgets();
        }), "This stages the server scheduler switch. Save & apply commits it.");
        int capacity = Math.max(1, (contentBottom() - 96) / 26);
        pages = Math.max(1, (draft.schedules.size() + capacity - 1) / capacity);
        clampPage();
        if (draft.schedules.isEmpty()) {
            if (panelHeight >= 232) {
                label(10, 102, "No schedules yet. Fresh installations are inactive.", MUTED);
                label(10, 118, "Add a schedule, choose a zone, then Save & apply.", MUTED);
            } else label(10, 98, "No schedules yet. Add one, then Save & apply.", MUTED);
        }
        for (int i = page * capacity, row = 0; i < Math.min(draft.schedules.size(), (page + 1) * capacity); i++, row++) {
            ScheduleSpec schedule = draft.schedules.get(i);
            int y = 94 + row * 26;
            String summary = schedule.name + " · " + schedule.time;
            SilentButton edit = button(8, y, panelWidth - 102, font.plainSubstrByWidth(summary, panelWidth - 114),
                    () -> minecraft.setScreen(new ScheduleEditScreen(this, schedule)));
            tip(edit, schedule.name + " — " + schedule.kind + " at " + schedule.time + ". Click to edit.");
            tip(button(panelWidth - 90, y, 43, schedule.enabled ? "On" : "Off", () -> {
                schedule.enabled = !schedule.enabled;
                changed();
                rebuildWidgets();
            }), "Enable or disable this schedule in the draft.");
            tip(button(panelWidth - 43, y, 35, "Del", () -> {
                draft.schedules.remove(schedule);
                changed();
                rebuildWidgets();
            }), "Remove this schedule from the draft. Save & apply commits removal.");
        }
    }

    private void clock() {
        List<FieldSpec> fields = List.of(
                new FieldSpec("Time zone", "zone", "IANA time zone, such as UTC or America/Jamaica. No host time zone is assumed.", 80),
                new FieldSpec("Warnings before a stop (seconds)", "warnings", "Comma-separated seconds, e.g. 600, 300, 60, 10. Each warning is sent at most once.", 180),
                new FieldSpec("Maximum total deferral (minutes)", "deferMinutes", "Hard maximum cumulative deferral for each occurrence.", 6),
                new FieldSpec("Maximum deferral actions", "deferCount", "How many times an operator may defer one occurrence.", 3));
        formFields(fields, 65, contentBottom() - 27);
        tip(button(8, contentBottom() - 20, Math.min(panelWidth - 16, 185), draft.allowCancel ? "Cancel current run: allowed" : "Cancel current run: disabled", () -> {
            draft.allowCancel = !draft.allowCancel;
            changed();
            rebuildWidgets();
        }), "This controls explicit cancellation of one upcoming occurrence. Recurring schedules continue afterward.");
    }

    private void messages() {
        List<FieldSpec> fields = List.of(
                new FieldSpec("Warning message (styled / installed emoji)", "warningMessage", "Safe &0–&f colors, &l bold, &o italic, &n underline, &m strike, &r reset. Variables: {remaining}, {seconds}, {time}, {reason}, {schedule}. Emoji aliases must exist in your installed bridge.", StudioConfig.MAX_TEMPLATE_LENGTH),
                new FieldSpec("Warning plain-text fallback", "warningFallback", "Readable message for a client without the emoji, font, asset or companion. Variables: {remaining}, {seconds}, {time}, {reason}, {schedule}.", StudioConfig.MAX_TEMPLATE_LENGTH),
                new FieldSpec("Final message (styled / installed emoji)", "finalMessage", "Sent when the normal world-save and shutdown path begins. Never a command. Variables: {remaining}, {seconds}, {time}, {reason}, {schedule}.", StudioConfig.MAX_TEMPLATE_LENGTH),
                new FieldSpec("Final plain-text fallback", "finalFallback", "Readable final message for clients without the rendering support.", StudioConfig.MAX_TEMPLATE_LENGTH));
        // Reserve a full row for selecting the schedule used by the preview.
        // Keep this independent of the paged message fields and the countdown row.
        formFields(fields, 65, panelHeight - 119);
        ScheduleSpec selected = selectedPreviewSchedule(draft.schedules);
        int selectedIndex = selected == null ? -1 : draft.schedules.indexOf(selected);
        String selection = selected == null ? "Preview schedule: example"
                : "Preview schedule (" + (selectedIndex + 1) + "/" + draft.schedules.size() + "): " + selected.name;
        SilentButton selector = button(8, panelHeight - 112, panelWidth - 16,
                font.plainSubstrByWidth(selection, panelWidth - 30), () -> {
                    int next = (draft.schedules.indexOf(selectedPreviewSchedule(draft.schedules)) + 1) % draft.schedules.size();
                    previewScheduleId = draft.schedules.get(next).id;
                    rebuildWidgets();
                });
        selector.active = !waiting && draft.schedules.size() > 1;
        tip(selector, selected == null ? "No schedules in this draft. Preview uses a generic example."
                : "Preview uses " + selected.name + (draft.schedules.size() > 1
                ? ". Click to select the next draft schedule." : ". This is the only draft schedule.")
                + " Selection does not save or enable anything.");
        int controls = panelHeight - 86;
        int previewWidth = Math.max(66, Math.min(95, panelWidth - 210));
        tip(button(119, controls, previewWidth, "Preview", this::preview),
                "Private, silent preview with your draft and example countdown. Does not save, broadcast or schedule anything.");
        field("Example seconds", previewSeconds, panelWidth - 76, controls, 68, 6, value -> previewSeconds = value,
                "Example remaining seconds for the private preview. 300 means five minutes; 0 previews the final message.");
    }

    private void formFields(List<FieldSpec> fields, int y, int bottom) {
        int capacity = Math.max(1, (bottom - y) / 42);
        pages = Math.max(1, (fields.size() + capacity - 1) / capacity);
        clampPage();
        for (int i = page * capacity, row = 0; i < Math.min(fields.size(), (page + 1) * capacity); i++, row++) {
            FieldSpec spec = fields.get(i);
            int lineY = y + row * 42;
            label(10, lineY, spec.label(), TEXT);
            field(spec.label(), text.get(spec.key()), 8, lineY + 13, panelWidth - 16, spec.limit(), value -> {
                text.put(spec.key(), value);
                changed();
            }, spec.help());
        }
    }

    private void pending() {
        List<StudioSnapshot.Occurrence> occurrences = snapshot.occurrences() == null ? List.of() : snapshot.occurrences();
        int capacity = Math.max(1, (contentBottom() - 65) / 66);
        pages = Math.max(1, (occurrences.size() + capacity - 1) / capacity);
        clampPage();
        if (occurrences.isEmpty()) {
            label(10, 69, "No upcoming stop in the approved server settings.", MUTED);
            label(10, 85, "Changes in your draft appear here after saving.", MUTED);
        }
        for (int i = page * capacity, row = 0; i < Math.min(occurrences.size(), (page + 1) * capacity); i++, row++) {
            StudioSnapshot.Occurrence occurrence = occurrences.get(i);
            int y = 65 + row * 66;
            label(10, y, occurrence.scheduleName() + " · " + formattedTime(occurrence.due()), ACCENT);
            label(10, y + 13, "Deferred " + occurrence.deferredMinutes() + " min / " + occurrence.deferrals() + " actions", MUTED);
            tip(button(8, y + 28, 100, "Defer this run", () -> control("defer", occurrence)),
                    "Defer only this occurrence by the minutes below. Server limits apply.");
            SilentButton cancel = button(113, y + 28, 105, "Cancel this run", () -> control("cancel", occurrence));
            cancel.active = !waiting && snapshot.config().allowCancel;
            tip(cancel, "Explicitly cancel only this occurrence. It stays cancelled after a reload or restart.");
        }
        field("Deferral minutes", deferMinutes, panelWidth - 76, panelHeight - 86, 68, 6, value -> deferMinutes = value,
                "Minutes to add when you press Defer this run. Total deferral remains bounded by server settings.");
    }

    private String formattedTime(String timestamp) {
        try {
            return DateTimeFormatter.ofPattern("MMM d HH:mm:ss z").format(Instant.parse(timestamp).atZone(ZoneId.of(snapshot.config().zoneId)));
        } catch (RuntimeException invalid) { return timestamp; }
    }

    private void pagination() {
        int y = panelHeight - 86;
        button(8, y, 27, "<", () -> { page--; rebuildWidgets(); }).active = !waiting && page > 0;
        label(42, y + 6, (page + 1) + " / " + pages, MUTED);
        button(85, y, 27, ">", () -> { page++; rebuildWidgets(); }).active = !waiting && page + 1 < pages;
    }

    private void clampPage() { page = Math.max(0, Math.min(page, pages - 1)); }

    private StudioConfig materialized() {
        StudioConfig result = copy(draft);
        result.zoneId = text.get("zone").trim();
        ZoneId.of(result.zoneId);
        String warnings = text.get("warnings").trim();
        result.warningSeconds = warnings.isEmpty() ? new ArrayList<>() : Arrays.stream(warnings.split(",", -1))
                .map(String::trim).map(Integer::parseInt).collect(Collectors.toCollection(ArrayList::new));
        result.maxDeferralMinutes = Integer.parseInt(text.get("deferMinutes").trim());
        result.maxDeferrals = Integer.parseInt(text.get("deferCount").trim());
        result.warningMessage = text.get("warningMessage");
        result.warningFallback = text.get("warningFallback");
        result.finalMessage = text.get("finalMessage");
        result.finalFallback = text.get("finalFallback");
        result.validate();
        return result;
    }

    private void save() {
        try {
            StudioConfig proposed = materialized();
            waiting = true;
            error = false;
            feedback = "Waiting for server validation and persistence...";
            StudioNetwork.sendRequest("save", StudioNetwork.GSON.toJson(proposed), "", 0, snapshot.config().revision);
            rebuildWidgets();
        } catch (RuntimeException invalid) { fail("Check the time zone, warning seconds and deferral numbers. " + safe(invalid)); }
    }

    private void preview() {
        try {
            StudioConfig proposed = materialized();
            int seconds = Integer.parseInt(previewSeconds.trim());
            if (seconds < 0 || seconds > 86400) throw new IllegalArgumentException("Example seconds must be 0–86400.");
            ScheduleSpec selected = selectedPreviewSchedule(proposed.schedules);
            String scheduleId = selected == null ? "" : selected.id;
            StudioNetwork.sendRequest("preview", StudioNetwork.GSON.toJson(proposed), scheduleId, seconds, snapshot.config().revision);
            feedback = "Private preview leaves server settings unchanged.";
            error = false;
        } catch (RuntimeException invalid) { fail("Could not preview. " + safe(invalid)); }
    }

    private ScheduleSpec selectedPreviewSchedule(List<ScheduleSpec> schedules) {
        if (schedules.isEmpty()) { previewScheduleId = ""; return null; }
        ScheduleSpec selected = schedules.stream().filter(schedule -> schedule.id.equals(previewScheduleId))
                .findFirst().orElse(schedules.getFirst());
        previewScheduleId = selected.id;
        return selected;
    }

    private void control(String action, StudioSnapshot.Occurrence occurrence) {
        try {
            int minutes = action.equals("defer") ? Integer.parseInt(deferMinutes.trim()) : 0;
            if (action.equals("defer") && minutes <= 0) throw new IllegalArgumentException("Deferral must be positive.");
            if (dirty) { fail("Save or refresh your draft before controlling an approved occurrence."); return; }
            waiting = true;
            feedback = "Waiting for the server...";
            error = false;
            StudioNetwork.sendRequest(action, "", occurrence.occurrenceId(), minutes, snapshot.config().revision);
            rebuildWidgets();
        } catch (RuntimeException invalid) { fail(safe(invalid)); }
    }

    private void refresh() {
        if (dirty) {
            minecraft.setScreen(new DiscardDraftScreen(this, () -> { minecraft.setScreen(this); requestRefresh(); }));
        } else requestRefresh();
    }

    private void requestRefresh() {
        waiting = true;
        feedback = "Reading current approved settings...";
        error = false;
        StudioNetwork.sendRequest("open", "", "", 0, snapshot.config().revision);
        rebuildWidgets();
    }

    private static String safe(RuntimeException failure) {
        String message = failure.getMessage();
        return message == null ? "Check your input." : message;
    }

    private void fail(String message) {
        waiting = false;
        feedback = message;
        error = true;
        rebuildWidgets();
    }

    private void changed() {
        dirty = true;
        error = false;
        feedback = "Unsaved draft. Save & apply sends these settings to the server.";
    }

    public void putSchedule(ScheduleSpec schedule) {
        int position = -1;
        for (int i = 0; i < draft.schedules.size(); i++) if (draft.schedules.get(i).id.equals(schedule.id)) position = i;
        if (position >= 0) draft.schedules.set(position, schedule); else draft.schedules.add(schedule);
        changed();
    }

    @Override public void render(GuiGraphics graphics, int mouseX, int mouseY, float partialTick) {
        paintPanel(graphics, 59, 59);
        panelText(graphics, "Server Restart Studio" + (dirty ? " · draft" : ""), 9, 8, ACCENT);
        String status = snapshot.status() == null ? "" : snapshot.status();
        if (status.equals("Active. The host must be configured separately if it should relaunch after a stop."))
            status = "Active: stop only. Host controls relaunch.";
        else if (status.equals("Inactive. Review schedules and time zone before enabling."))
            status = "Inactive. Review settings before enabling.";
        panelText(graphics, status, 9, 23, MUTED);
        for (Label label : labels) backedLabel(graphics, label.text(), label.x(), label.y(), label.color());
        List<net.minecraft.util.FormattedCharSequence> lines = font.split(Component.literal(feedback == null ? "" : feedback), panelWidth - 18);
        for (int i = 0; i < Math.min(2, lines.size()); i++) graphics.drawString(font, lines.get(i), panelLeft + 9, panelTop + panelHeight - 55 + i * 10, error ? 0xFFFFB5BB : MUTED, false);
        super.render(graphics, mouseX, mouseY, partialTick);
    }

    @Override public void onClose() {
        if (dirty) minecraft.setScreen(new DiscardDraftScreen(this, () -> minecraft.setScreen(null)));
        else minecraft.setScreen(null);
    }
    @Override public boolean keyPressed(int key, int scanCode, int modifiers) {
        if (key == GLFW.GLFW_KEY_S && hasControlDown()) { if (!waiting) save(); return true; }
        if (key == GLFW.GLFW_KEY_PAGE_DOWN && page + 1 < pages) { page++; rebuildWidgets(); return true; }
        if (key == GLFW.GLFW_KEY_PAGE_UP && page > 0) { page--; rebuildWidgets(); return true; }
        return super.keyPressed(key, scanCode, modifiers);
    }
    @Override public boolean mouseScrolled(double x, double y, double dx, double dy) {
        if (inPanelContent(x, y, 60, panelHeight - 60) && dy != 0) {
            int target = Math.max(0, Math.min(pages - 1, page + (dy < 0 ? 1 : -1)));
            if (target != page) { page = target; rebuildWidgets(); return true; }
        }
        return super.mouseScrolled(x, y, dx, dy);
    }

    public Tab currentTab() { return tab; }
    public int currentPage() { return page; }
    public boolean hasUnsavedChanges() { return dirty; }
    public StudioConfig draftForReview() { return materialized(); }
    public void selectTab(Tab selected) { tab = selected; page = 0; rebuildWidgets(); }
    public void requestPreview() { preview(); }
}
