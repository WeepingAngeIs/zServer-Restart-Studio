package dev.anya.restartstudio.ui;

import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.restartstudio.client.PrivatePreviewScreen;
import dev.anya.restartstudio.client.ScheduleEditScreen;
import dev.anya.restartstudio.client.StudioScreen;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
import dev.anya.restartstudio.text.MessageStyler;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.network.chat.Component;
import net.minecraft.sounds.SoundSource;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.sound.PlaySoundEvent;
import org.lwjgl.glfw.GLFW;

/** Actual connected clients; production actions use native chat, fields and buttons only. */
@EventBusSubscriber(modid = "restartstudio_ui", value = Dist.CLIENT)
public final class UiClient {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), SHOTS = new ArrayList<>(), INPUTS = new ArrayList<>(), PAYLOADS = new ArrayList<>(), SOUNDS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String role, captureName, captureScope, draftBefore, approvedJson;
    private static int step, ticks, previews, announcements, snapshots, beforeSnapshots, beforePreviews, sounds;
    private static long stepStart, frames, captureAfter;
    private static boolean initialized, finished, inTick, previewWindow, expectDisconnect, witnessPassed;
    private static StudioSnapshot last;
    private static StudioNetwork.AnnouncementPayload lastPreview;
    private static List<String> chatBefore, overlaysBefore;
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean exists(String name) { return Files.exists(UiSupport.exchange().resolve(name)); }
    private static boolean settled() { return ticks >= 8 && captureName == null; }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static StudioScreen studio() { return (StudioScreen)mc().screen; }
    private static void require(boolean value, String detail) { UiSupport.require(value, detail); }
    private static void signal(String name, Object value) {
        try { UiSupport.write(UiSupport.exchange().resolve(name), value); }
        catch (Exception e) { throw new IllegalStateException(e); }
    }
    @SubscribeEvent public static void sound(PlaySoundEvent event) {
        if (!previewWindow) return;
        var sound = event.getSound();
        List<String> callers = StackWalker.getInstance().walk(frames -> frames.map(StackWalker.StackFrame::getClassName).distinct().toList());
        // Minecraft requests its background music even when that category is
        // already muted in options.txt. Record it, without attributing it to UI.
        // Every Studio-origin or otherwise unaccounted-for request still fails.
        boolean mutedBackgroundMusic = sound != null && sound.getSource() == SoundSource.MUSIC
                && mc().options.getSoundSourceVolume(SoundSource.MUSIC) == 0.0F
                && callers.contains("net.minecraft.client.sounds.MusicManager")
                && callers.stream().noneMatch(name -> name.startsWith("dev.anya.restartstudio.client."));
        SOUNDS.add(Map.of("utc", Instant.now().toString(), "location", sound == null ? "null" : sound.getLocation().toString(),
                "source", sound == null ? "null" : sound.getSource().name(), "callers", callers,
                "configuredMusicVolume", mc().options.getSoundSourceVolume(SoundSource.MUSIC),
                "excludedAsAlreadyMutedBackgroundMusic", mutedBackgroundMusic));
        if (!mutedBackgroundMusic) sounds++;
    }
    @SubscribeEvent public static void beforeFrame(RenderFrameEvent.Pre event) {
        if (initialized && !finished) SystemToast.forceHide(mc().getToasts(), SystemToast.SystemToastId.UNSECURE_SERVER_WARNING);
    }
    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (finished || inTick) return;
        inTick = true;
        try {
            if (!initialized) { initialized = true; initialize(); stepStart = System.nanoTime(); }
            ticks++;
            if (role.equals("witness")) { witness(); return; }
            if (mc().screen instanceof DisconnectedScreen && !expectDisconnect) throw new IllegalStateException("Unexpected operator disconnect.");
            Step current = STEPS.get(step);
            require(System.nanoTime() - stepStart < 150_000_000_000L, "Timed out at " + current.name());
            if (current.ready().getAsBoolean()) {
                System.out.println("UI_STEP " + step + " " + current.name());
                current.action().run(); step++; ticks = 0; stepStart = System.nanoTime();
            }
        } catch (Throwable failure) { fail(failure); }
        finally { inTick = false; }
    }
    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (!initialized || finished) return;
        frames++;
        if (captureName == null || frames < captureAfter) return;
        try {
            Path path = output().resolve(captureName); Files.createDirectories(output());
            try (NativeImage pixels = Screenshot.takeScreenshot(mc().getMainRenderTarget())) { pixels.writeToFile(path); }
            SHOTS.add(Map.of("file", captureName, "scope", captureScope, "role", role, "sha256", UiSupport.hash(path),
                    "capturedUtc", Instant.now().toString(), "frame", frames, "guiScale", mc().getWindow().getGuiScale(),
                    "logicalWidth", mc().getWindow().getGuiScaledWidth(), "logicalHeight", mc().getWindow().getGuiScaledHeight()));
            captureName = null; write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize() throws Exception {
        role = System.getProperty("restartstudio.uiRole");
        require(List.of("operator", "witness").contains(role), "Unknown role.");
        REPORT.put("role", role); REPORT.put("loadedArtifact", UiSupport.artifact());
        REPORT.put("checks", CHECKS); REPORT.put("screenshots", SHOTS); REPORT.put("nativeInputs", INPUTS); REPORT.put("previewPayloads", PAYLOADS);
        REPORT.put("observedSoundRequests", SOUNDS);
        REPORT.put("soundObservationScope", "Every request is recorded. Only already-muted MUSIC from Minecraft MusicManager with no Studio client caller is excluded; Studio-origin and unattributed requests fail.");
        REPORT.put("inputMethod", "Native ChatScreen + Enter; screen mouse clicks; field keyboard events. No direct Studio requests or engine mutations.");
        REPORT.put("captureMethod", "Original Minecraft framebuffer PNG after three rendered frames; no image editing or demo substitution.");
        REPORT.put("scope", "Focused candidate UI: save wording, preview schedule selection and privacy. No emoji dependency or host supervision in this fixture.");
        var oldSnapshot = StudioNetwork.clientSnapshot;
        StudioNetwork.clientSnapshot = value -> { last = value; snapshots++; oldSnapshot.accept(value); };
        var oldAnnouncement = StudioNetwork.clientAnnouncement;
        StudioNetwork.clientAnnouncement = value -> {
            if (value.preview()) { previews++; lastPreview = value; PAYLOADS.add(Map.of("payload", value, "utc", Instant.now().toString())); }
            else announcements++;
            oldAnnouncement.accept(value);
        };
        add("connect operator", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, UiClient::connect);
        add("open actual Studio command", () -> connected() && settled(), () -> {
            require(mc().player.hasPermissions(4), "Operator needs native /stop permission.");
            REPORT.put("operatorLevel", 4); beforeSnapshots = snapshots; command("restartstudio");
        });
        add("fresh command-opened Studio", UiClient::newSnapshot, () -> {
            require(!last.config().enabled && last.config().revision == 0, "Fixture not fresh/inactive.");
            click("Add schedule");
        });
        scheduleSteps("Alpha window", "Alpha literal reason");
        add("add second schedule", () -> mc().screen instanceof StudioScreen && settled(), () -> click("Add schedule"));
        scheduleSteps("Beta window", "/stop is literal text");
        add("save inactive native pair", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            click("Clock & rules"); type("Warnings before a stop (seconds)", "");
            beforeSnapshots = snapshots; click("Save & apply");
        });
        add("confirm accurate inactive footer", UiClient::newSnapshot, () -> {
            require(!last.error() && !last.config().enabled && last.config().revision == 1 && last.config().schedules.size() == 2, "Inactive save differs.");
            require(last.message().equals("Saved. Scheduler is inactive."), "Inactive footer remains misleading.");
            approvedJson = UiSupport.JSON.toJson(last.config()); click("Schedules"); bounds();
            check("inactive-save-footer", "Native Save returned inactive wording and approved enabled=false at revision one.");
            capture("01-inactive-save.png", "Correct inactive-save wording and actual inactive control after native Save");
        });
        add("start independent preview observation", UiClient::settled, () -> {
            chatBefore = chat(mc().gui.getChat()); overlaysBefore = overlays(); sounds = 0; previewWindow = true;
            signal("preview-begin.json", Map.of("startedUtc", Instant.now().toString()));
        });
        add("prepare unsaved native templates", () -> settled() && exists("preview-server-ready.json") && exists("preview-witness-ready.json"), () -> {
            click("Messages");
            type("Warning message (styled / installed emoji)", "&a{schedule} &f{remaining} &7{reason} &bseconds={seconds}");
            type("Final message (styled / installed emoji)", "&dFINAL &f{schedule} &7{reason} &bseconds={seconds}");
            require(studio().hasUnsavedChanges(), "Preview fixture must be an unsaved draft.");
            bounds(); capture("02-preview-selector-normal.png", "New native schedule selector and unsaved styled templates at GUI scale two");
        });
        invalidCountdown("-1"); invalidCountdown("86401");
        previewSteps("03-alpha-300.png", "Alpha window", 300, "5m 0s", "Normal GUI: first schedule, five-minute warning example");
        add("select second schedule", UiClient::settled, () -> { clickPrefix("Preview schedule ("); require(selector().contains("Beta window"), "Selector did not reach second schedule."); });
        previewSteps("04-beta-65.png", "Beta window", 65, "1m 5s", "Normal GUI: second schedule with its own literal reason and 65-second example");
        previewSteps("05-beta-final-zero.png", "Beta window", 0, "FINAL", "Zero-second private final-message preview; server remains running");
        add("resize to compact GUI", UiClient::settled, () -> {
            mc().options.guiScale().set(3); mc().resizeDisplay();
            require(selector().contains("Beta window"), "Selected schedule lost on resize."); bounds();
            capture("06-preview-selector-compact.png", "Compact GUI scale three: selector, countdown, pagination and preview controls remain separate");
        });
        add("check compact message pagination", UiClient::settled, () -> {
            int before = studio().currentPage(); click(">"); require(studio().currentPage() == before + 1, "Compact pagination missed native hit.");
            require(selector().contains("Beta window"), "Page change lost selected schedule.");
            click("<"); bounds();
        });
        previewSteps("07-beta-compact-one.png", "Beta window", 1, "1s", "Compact GUI: second schedule survives resize and native paging, one-second example");
        add("remove selected schedule only in draft", UiClient::settled, () -> {
            click("Schedules"); clickOccurrence("Del", 1); click("Messages");
            require(selector().contains("Alpha window"), "Deleting selected schedule did not choose remaining draft schedule.");
            require(!buttonPrefix("Preview schedule").active, "Single remaining schedule should not cycle."); bounds();
        });
        previewSteps("08-selected-deletion-fallback.png", "Alpha window", 60, "1m 0s", "Deleted selection falls back to the remaining draft schedule without saving deletion");
        add("empty draft schedule fallback", UiClient::settled, () -> {
            click("Schedules"); clickOccurrence("Del", 0); click("Messages");
            require(selector().equals("Preview schedule: example") && !buttonPrefix("Preview schedule").active, "Empty draft selector is invalid.");
        });
        previewSteps("09-empty-draft-example.png", "Example schedule", 5, "5s", "No draft schedules: safe generic private example, no schedule is created");
        add("finish isolated preview interval", UiClient::settled, () -> {
            require(previews == 6 && announcements == 0, "Unexpected delivery counts.");
            assertPrivate(); previewWindow = false;
            signal("preview-end.json", Map.of("previews", previews, "unexpectedSoundRequests", sounds, "finishedUtc", Instant.now().toString()));
        });
        add("confirm independent privacy checks", () -> settled() && exists("preview-server-pass.json") && exists("preview-witness-pass.json"), () -> {
            check("private-native-preview", "Six previews used selected schedule/countdown data, preserved draft state on return, and left live chat/overlays unchanged with zero Studio-origin or unattributed sound requests; separate witness and server checkpoints passed.");
            REPORT.put("previewIsolationUnexpectedSoundRequests", sounds);
            mc().options.guiScale().set(2); mc().resizeDisplay(); click("Refresh");
        });
        add("confirm draft discard through native dialog", () -> settled() && buttonExists("Discard draft"), () -> { beforeSnapshots = snapshots; click("Discard draft"); });
        add("verify previews never saved draft", UiClient::newSnapshot, () -> {
            require(approvedJson.equals(UiSupport.JSON.toJson(last.config())), "Private preview/draft deletion leaked into approved config.");
            require(!studio().hasUnsavedChanges(), "Refresh failed to discard local draft.");
            click("Schedules"); capture("10-approved-pair-restored.png", "Native refresh restores both approved schedules and original templates after unsaved previews/deletions");
        });
        add("enable through actual native control", UiClient::settled, () -> { click("Scheduler: INACTIVE"); beforeSnapshots = snapshots; click("Save & apply"); });
        add("confirm enabled footer", UiClient::newSnapshot, () -> {
            require(!last.error() && last.config().enabled && last.config().revision == 2 && last.message().equals("Saved. Scheduler is enabled."), "Enabled save wording/state differs.");
            check("enabled-save-footer", "Native enabled Save returned truthful enabled wording and revision two.");
            capture("11-enabled-save.png", "Correct enabled-save wording and authoritative enabled control");
        });
        add("disable through actual native control", UiClient::settled, () -> { click("Scheduler: ENABLED"); beforeSnapshots = snapshots; click("Save & apply"); });
        add("confirm final inactive footer", UiClient::newSnapshot, () -> {
            require(!last.error() && !last.config().enabled && last.config().revision == 3 && last.message().equals("Saved. Scheduler is inactive."), "Final inactive wording/state differs.");
            capture("12-final-inactive-save.png", "Disabling an enabled scheduler also returns the corrected inactive footer");
        });
        add("normal operator stop", UiClient::settled, () -> {
            require(announcements == 0, "Focused UI workflow unexpectedly broadcast.");
            signal("ui-complete.json", Map.of("completed", true)); expectDisconnect = true; command("stop");
        });
        add("observe native disconnect", () -> mc().screen instanceof DisconnectedScreen && settled(), () -> capture("13-normal-stop.png", "Actual client disconnect after native /stop; server exit checked separately"));
        add("finish operator", UiClient::settled, () -> finish("Native UI checks complete."));
        write("RUNNING", null);
    }
    private static void connect() {
        mc().options.guiScale().set(2); mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
        mc().options.joinedFirstServer = true; mc().getTutorial().setStep(TutorialSteps.NONE); mc().resizeDisplay();
        ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                new ServerData("Disposable UI verification", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
    }
    private static void witness() throws Exception {
        require(System.nanoTime() - stepStart < 600_000_000_000L, "Witness timeout.");
        if (mc().screen instanceof TitleScreen && mc().getOverlay() == null && ticks > 10) { connect(); ticks = 0; }
        if (connected() && !exists("witness-ready.json") && ticks > 20) {
            require(!mc().player.hasPermissions(2), "Witness must be non-operator.");
            REPORT.put("operatorLevel", 0); signal("witness-ready.json", Map.of("ready", true));
        }
        if (exists("preview-begin.json") && !previewWindow && !witnessPassed && connected()) {
            chatBefore = chat(mc().gui.getChat()); overlaysBefore = overlays(); sounds = 0; previewWindow = true;
            signal("preview-witness-ready.json", Map.of("observing", true));
        }
        if (previewWindow) {
            require(connected() && previews == 0 && announcements == 0 && !(mc().screen instanceof PrivatePreviewScreen), "Witness received a private preview or effect.");
            assertPrivate();
            if (exists("preview-end.json")) {
                previewWindow = false; witnessPassed = true;
                check("second-client-preview-isolation", "Real non-operator client received zero previews/announcements and unchanged live chat/overlays with zero Studio-origin or unattributed sound requests throughout all six native operator previews.");
                signal("preview-witness-pass.json", Map.of("status", "PASS", "previews", previews, "announcements", announcements, "unexpectedSoundRequests", sounds));
                capture("witness-01-private-preview-isolation.png", "Actual second non-operator client after the operator's six private previews; counters and unchanged-chat checks are in its report");
            }
        }
        if (mc().screen instanceof DisconnectedScreen) {
            require(witnessPassed && exists("ui-complete.json"), "Witness disconnected before UI completion.");
            if (captureName == null) finish("Witness observed private isolation and normal stop disconnect.");
        }
    }
    private static void scheduleSteps(String name, String reason) {
        add("fill native schedule " + name, () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            click("Type: DAILY"); click("Type: WEEKLY");
            type("Schedule name", name); type("Local time (24-hour HH:mm)", "12:00");
            type("One-off date (yyyy-MM-dd)", LocalDate.now(ZoneOffset.UTC).plusDays(2).toString());
            type("Reason", reason); click("Keep in draft");
        });
    }
    private static void invalidCountdown(String value) {
        add("reject native example " + value, UiClient::settled, () -> { beforePreviews = previews; type("Example seconds", value); click("Preview"); });
        add("confirm invalid example stays local " + value, UiClient::settled, () -> {
            require(mc().screen instanceof StudioScreen && previews == beforePreviews, "Invalid example produced a preview.");
            require(String.valueOf(readField(studio(), "feedback")).contains("0–86400"), "Invalid example lacks useful feedback.");
            check("countdown-validation-" + value, "Native Preview rejected the out-of-range example locally without a preview response.");
        });
    }
    private static void previewSteps(String image, String schedule, int seconds, String countdown, String scope) {
        add("native preview " + image, UiClient::settled, () -> {
            type("Example seconds", Integer.toString(seconds)); bounds(); beforePreviews = previews;
            draftBefore = UiSupport.JSON.toJson(studio().draftForReview()); click("Preview");
        });
        add("inspect actual preview " + image, () -> mc().screen instanceof PrivatePreviewScreen && previews == beforePreviews + 1 && settled(), () -> {
            require(lastPreview.text().contains(schedule) && lastPreview.text().contains(countdown)
                    && lastPreview.text().contains("seconds=" + seconds), "Preview selected wrong schedule/countdown: " + lastPreview);
            if (schedule.equals("Beta window")) require(lastPreview.text().contains("/stop is literal text"), "Second schedule reason lost.");
            var screen = (PrivatePreviewScreen)mc().screen;
            ChatComponent previewChat = (ChatComponent)readField(screen, "chat");
            require(chat(previewChat).equals(List.of(MessageStyler.plain(lastPreview.text()))), "Actual private chat rendered wrong message.");
            require(screen.explanation().equals("Standard chat styling"), "Expected native styled chat rendering.");
            assertPrivate(); bounds();
            check("selected-preview-" + image, scope + "; actual private ChatComponent content verified.");
            capture(image, scope);
        });
        add("return natively from " + image, UiClient::settled, () -> click("Return to Studio"));
        add("preserve draft after " + image, () -> mc().screen instanceof StudioScreen && settled(), () -> {
            require(draftBefore.equals(UiSupport.JSON.toJson(studio().draftForReview())) && studio().hasUnsavedChanges(), "Return lost or saved the private draft.");
            require(field("Example seconds").getValue().equals(Integer.toString(seconds)), "Example countdown lost on return.");
            require("Private preview leaves server settings unchanged.".equals(readField(studio(), "feedback")), "Return retained misleading preview-progress feedback.");
            check("return-feedback-" + image, "Native return retains a truthful neutral preview status, the unsaved draft and its countdown.");
            assertPrivate();
        });
    }
    private static boolean newSnapshot() { return snapshots > beforeSnapshots && last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(); }
    private static void assertPrivate() {
        require(announcements == 0 && chatBefore.equals(chat(mc().gui.getChat())) && overlaysBefore.equals(overlays()) && sounds == 0,
                "Preview changed broadcast/live chat/overlay/sound state; sounds=" + sounds);
    }
    private static Object readField(Object object, String name) {
        try { var f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object); }
        catch (Exception e) { throw new IllegalStateException("Cannot observe " + name, e); }
    }
    @SuppressWarnings("unchecked") private static List<String> chat(ChatComponent component) {
        return ((List<GuiMessage>)readField(component, "allMessages")).stream().map(x -> x.content().getString()).toList();
    }
    private static List<String> overlays() {
        List<String> result = new ArrayList<>();
        List<String> fields = new ArrayList<>();
        for (Class<?> owner = mc().gui.getClass(); owner != null; owner = owner.getSuperclass()) {
            for (var field : owner.getDeclaredFields()) {
                if (java.lang.reflect.Modifier.isStatic(field.getModifiers()) || !Component.class.isAssignableFrom(field.getType())) continue;
                try {
                    field.setAccessible(true);
                    Object value = field.get(mc().gui);
                    String name = owner.getSimpleName() + "." + field.getName();
                    fields.add(name);
                    result.add(name + "=" + (value instanceof Component c ? c.getString() : String.valueOf(value)));
                } catch (ReflectiveOperationException e) { throw new IllegalStateException("Cannot observe GUI component " + field.getName(), e); }
            }
        }
        require(fields.size() >= 3, "Expected title, subtitle and action-bar component observations.");
        fields.sort(String::compareTo); result.sort(String::compareTo);
        REPORT.put("observedOverlayFields", fields);
        return result;
    }
    private static void command(String value) {
        require(List.of("restartstudio", "stop").contains(value), "Unknown harness command.");
        mc().setScreen(new ChatScreen("/" + value));
        require(mc().screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Chat did not accept Enter.");
        INPUTS.add(Map.of("command", value, "utc", Instant.now().toString()));
    }
    private static List<Button> buttons(String label) { return mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).filter(b -> b.getMessage().getString().equals(label)).toList(); }
    private static boolean buttonExists(String label) { return mc().screen != null && !buttons(label).isEmpty(); }
    private static Button buttonPrefix(String prefix) { return mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).filter(b -> b.getMessage().getString().startsWith(prefix)).findFirst().orElseThrow(); }
    private static String selector() { return buttonPrefix("Preview schedule").getMessage().getString(); }
    private static void clickPrefix(String prefix) { clickButton(buttonPrefix(prefix)); }
    private static void click(String label) { require(buttons(label).size() == 1, "Ambiguous/missing native button: " + label); clickButton(buttons(label).getFirst()); }
    private static void clickOccurrence(String label, int index) { clickButton(buttons(label).get(index)); }
    private static void clickButton(Button button) {
        require(button.active && button.visible, "Native button unavailable: " + button.getMessage().getString());
        String label = button.getMessage().getString();
        require(mc().screen.mouseClicked(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0, 0), "Native click failed: " + label);
        INPUTS.add(Map.of("button", label, "utc", Instant.now().toString()));
    }
    private static EditBox field(String name) { return mc().screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).filter(f -> f.getMessage().getString().equals(name)).findFirst().orElseThrow(() -> new IllegalStateException("Missing native field " + name)); }
    private static void type(String name, String value) {
        EditBox box = field(name);
        require(mc().screen.mouseClicked(box.getX() + 3, box.getY() + 8, 0), "Field focus failed.");
        require(mc().screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "End failed.");
        for (int n = box.getValue().length(); n > 0; n--) require(mc().screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0), "Backspace failed.");
        for (char c : value.toCharArray()) require(mc().screen.charTyped(c, 0), "Native typed character rejected.");
        require(box.getValue().equals(value), "Native field mismatch.");
        INPUTS.add(Map.of("field", name, "value", value, "method", "Mouse focus and keyboard events"));
    }
    private static void bounds() {
        List<AbstractWidget> widgets = mc().screen.children().stream().filter(AbstractWidget.class::isInstance).map(AbstractWidget.class::cast).filter(w -> w.visible).toList();
        for (AbstractWidget w : widgets) {
            require(w.getX() >= 0 && w.getY() >= 0 && w.getX() + w.getWidth() <= mc().screen.width && w.getY() + w.getHeight() <= mc().screen.height, "Control clipped: " + w.getMessage().getString());
            for (AbstractWidget other : widgets) if (w != other) require(!(w.getX() < other.getX() + other.getWidth() && w.getX() + w.getWidth() > other.getX() && w.getY() < other.getY() + other.getHeight() && w.getY() + w.getHeight() > other.getY()), "Native controls overlap.");
        }
    }
    private static void add(String name, BooleanSupplier ready, Runnable action) { STEPS.add(new Step(name, ready, action)); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail)); }
    private static void capture(String name, String scope) { require(captureName == null, "Capture pending."); captureName = name; captureScope = scope; captureAfter = frames + 3; }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("previews", previews); REPORT.put("announcements", announcements);
        REPORT.put("soundRequests", SOUNDS.size()); REPORT.put("unexpectedSoundRequests", sounds); REPORT.put("excludedMutedMusicRequests", SOUNDS.size() - sounds);
        REPORT.put("updatedUtc", Instant.now().toString()); REPORT.put("currentStep", step < STEPS.size() ? STEPS.get(step).name() : "complete");
        UiSupport.write(output().resolve(role + ".json"), REPORT);
    }
    private static void finish(String detail) {
        try { finished = true; write("PASS", detail); mc().stop(); } catch (Exception e) { fail(e); }
    }
    private static void fail(Throwable failure) {
        failure.printStackTrace(); finished = true;
        try { write("FAIL", failure.toString()); } catch (Exception e) { e.printStackTrace(); }
        mc().stop();
    }
}
