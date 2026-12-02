package dev.anya.restartstudio.behavior;

import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.restartstudio.client.ScheduleEditScreen;
import dev.anya.restartstudio.client.StudioScreen;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.BooleanSupplier;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.tutorial.TutorialSteps;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

/** Only native operator inputs mutate the product; snapshots are observed after the normal handler. */
@EventBusSubscriber(modid = "restartstudio_behavior", value = Dist.CLIENT)
public final class BehaviorClient {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), SHOTS = new ArrayList<>(), INPUTS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String captureName, captureScope;
    private static int step, ticks, snapshots, beforeSnapshots, announcements, previews;
    private static long stepStart, frames, captureAfter;
    private static boolean initialized, finished, inTick, expectDisconnect;
    private static StudioSnapshot last, saved, deferred;
    private static BehaviorSupport.Plan plan;
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean settled() { return ticks >= 8 && captureName == null; }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static boolean exists(String name) { return Files.exists(BehaviorSupport.exchange().resolve(name)); }
    private static StudioScreen studio() { return (StudioScreen)mc().screen; }
    private static void require(boolean value, String detail) { BehaviorSupport.require(value, detail); }
    private static void signal(String name, Object value) {
        try { BehaviorSupport.write(BehaviorSupport.exchange().resolve(name), value); }
        catch (Exception failure) { throw new IllegalStateException(failure); }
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
            if (mc().screen instanceof DisconnectedScreen && !expectDisconnect) throw new IllegalStateException("Unexpected disconnect.");
            Step current = STEPS.get(step);
            long timeout = current.name().equals("wait past cancelled deadlines") ? 260_000_000_000L : 120_000_000_000L;
            require(System.nanoTime() - stepStart < timeout, "Timed out at " + current.name());
            require(announcements == 0 && previews == 0, "Unexpected announcement or preview in this behavior fixture.");
            if (current.ready().getAsBoolean()) {
                System.out.println("BEHAVIOR_STEP " + step + " " + current.name());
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
            SHOTS.add(Map.of("file", captureName, "scope", captureScope, "sha256", BehaviorSupport.hash(path),
                    "capturedUtc", Instant.now().toString(), "frame", frames, "guiScale", mc().getWindow().getGuiScale(),
                    "logicalWidth", mc().getWindow().getGuiScaledWidth(), "logicalHeight", mc().getWindow().getGuiScaledHeight()));
            captureName = null; write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize() throws Exception {
        REPORT.put("loadedArtifact", BehaviorSupport.artifact()); REPORT.put("pid", ProcessHandle.current().pid());
        REPORT.put("bootId", UUID.randomUUID().toString()); REPORT.put("checks", CHECKS); REPORT.put("screenshots", SHOTS);
        REPORT.put("nativeInputs", INPUTS);
        REPORT.put("inputMethod", "Connected operator; ChatScreen and Enter, actual screen mouse clicks, field keyboard events and native page buttons. No direct Studio packets or engine mutations.");
        REPORT.put("captureMethod", "Original Minecraft framebuffer after five rendered frames. Same connected test, not a separate visual demo.");
        REPORT.put("scope", "One beta.3 active schedule save, one-minute deferral, explicit cancel and real-time observation past both deadlines. No visual matrix or preview rerun.");
        var oldSnapshot = StudioNetwork.clientSnapshot;
        StudioNetwork.clientSnapshot = value -> { oldSnapshot.accept(value); last = value; snapshots++; };
        var oldAnnouncement = StudioNetwork.clientAnnouncement;
        StudioNetwork.clientAnnouncement = value -> { if (value.preview()) previews++; else announcements++; oldAnnouncement.accept(value); };
        add("connect real operator", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, () -> {
            mc().options.guiScale().set(2); mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
            mc().options.joinedFirstServer = true; mc().getTutorial().setStep(TutorialSteps.NONE); mc().resizeDisplay();
            ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                    new ServerData("Disposable beta.3 scheduler behavior", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
        });
        add("open native Studio", () -> connected() && ticks >= 100, () -> {
            require(mc().player.hasPermissions(4), "Fixture operator level four required for final native stop.");
            beforeSnapshots = snapshots; command("restartstudio");
        });
        add("enter native rules", BehaviorClient::newSnapshot, () -> {
            require(!last.denied() && !last.error() && !last.config().enabled && last.config().revision == 0, "Not fresh/inactive.");
            plan = BehaviorSupport.plan(); signal("plan.json", plan); REPORT.put("plan", plan);
            click("Clock & rules"); typePaged("Time zone", "UTC"); typePaged("Warnings before a stop (seconds)", "");
            typePaged("Maximum total deferral (minutes)", "1"); typePaged("Maximum deferral actions", "1");
            require(buttons("Cancel current run: allowed").size() == 1, "Explicit cancellation must be allowed.");
            click("Schedules"); click("Add schedule");
        });
        add("fill native one-off", () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            click("Type: DAILY"); click("Type: WEEKLY"); typePaged("Schedule name", BehaviorSupport.NAME);
            typePaged("Local time (24-hour HH:mm)", plan.time()); typePaged("One-off date (yyyy-MM-dd)", plan.date());
            typePaged("Reason", BehaviorSupport.REASON); click("<");
            capture("00-native-schedule-draft.png", "Actual one-off editor before approval; native date/time fields set for the disposable future run.");
        });
        add("keep and approve native settings", () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            click("Keep in draft"); require(studio().hasUnsavedChanges(), "Expected private draft before save.");
            click("Scheduler: INACTIVE"); beforeSnapshots = snapshots; click("Save & apply");
        });
        add("verify authoritative active save", BehaviorClient::newSnapshot, () -> {
            response(BehaviorSupport.SAVED);
            require(last.config().enabled && last.config().revision == 1 && last.config().zoneId.equals("UTC")
                    && last.config().warningSeconds.isEmpty() && last.config().maxDeferralMinutes == 1
                    && last.config().maxDeferrals == 1 && last.config().allowCancel && last.config().schedules.size() == 1
                    && last.occurrences().size() == 1, "Native approved settings differ.");
            var occurrence = last.occurrences().getFirst();
            require(occurrence.scheduleName().equals(BehaviorSupport.NAME) && occurrence.deferrals() == 0 && occurrence.deferredMinutes() == 0
                    && Instant.parse(occurrence.originalDue()).toEpochMilli() == plan.dueMillis()
                    && Instant.parse(occurrence.due()).toEpochMilli() == plan.dueMillis()
                    && plan.dueMillis() - System.currentTimeMillis() >= 45_000, "Initial future occurrence differs or has insufficient time.");
            saved = last; REPORT.put("savedSnapshot", saved); signal("01-save-result.json", saved); click("Next stops");
        });
        add("capture durable native save", () -> settled() && exists("01-save-proof.json"), () -> {
            proof("01-save-proof.json"); check("native-save-to-disk", "Enabled one-off and approved rules match authoritative response, live engine and disk.");
            capture("01-native-save-persisted.png", "Native Save & apply persisted the enabled one-off; Next stops shows its original deadline and zero deferrals.");
        });
        add("prepare native deferral", BehaviorClient::settled, () -> {
            typePaged("Deferral minutes", "1"); signal("02-defer-intent.json", Map.of("occurrenceId", saved.occurrences().getFirst().occurrenceId(), "minutes", 1));
        });
        add("click native deferral", () -> settled() && exists("02-defer-ready.json"), () -> {
            beforeSnapshots = snapshots; click("Defer this run");
        });
        add("verify authoritative deferral", BehaviorClient::newSnapshot, () -> {
            response(BehaviorSupport.DEFERRED);
            JsonObject expected = BehaviorSupport.snapshotState(saved);
            var original = saved.occurrences().getFirst();
            var pending = expected.getAsJsonObject("pending").getAsJsonObject(original.occurrenceId());
            pending.addProperty("due", Instant.ofEpochMilli(plan.deferredDueMillis()).toString());
            pending.addProperty("deferrals", 1); pending.addProperty("deferredMinutes", 1);
            require(expected.equals(BehaviorSupport.snapshotState(last)), "Deferral changed identity/config or failed its exact one-minute delta.");
            deferred = last; REPORT.put("deferredSnapshot", last); signal("02-defer-result.json", last);
        });
        add("capture durable native deferral", () -> settled() && exists("02-defer-proof.json"), () -> {
            proof("02-defer-proof.json"); check("native-deferral-to-disk", "Same occurrence moved exactly 60000 ms; counters are one minute/one action and config revision stays one.");
            capture("02-native-deferral-persisted.png", "Native one-minute deferral persisted: later deadline, one minute and one action, unchanged approved schedule.");
        });
        add("prepare native cancellation", BehaviorClient::settled, () -> {
            signal("03-cancel-intent.json", Map.of("occurrenceId", deferred.occurrences().getFirst().occurrenceId()));
        });
        add("click native cancellation", () -> settled() && exists("03-cancel-ready.json"), () -> {
            beforeSnapshots = snapshots; click("Cancel this run");
        });
        add("verify authoritative cancellation", BehaviorClient::newSnapshot, () -> {
            response(BehaviorSupport.CANCELLED);
            require(last.occurrences().isEmpty() && BehaviorSupport.JSON.toJsonTree(saved.config()).equals(BehaviorSupport.JSON.toJsonTree(last.config())),
                    "Cancellation retained pending work or changed approved configuration.");
            REPORT.put("cancelledSnapshot", last); signal("03-cancel-result.json", last);
        });
        add("capture durable native cancellation", () -> settled() && exists("03-cancel-proof.json"), () -> {
            proof("03-cancel-proof.json"); check("native-cancel-to-disk", "Pending identity consumed once with CANCELLED history; approved one-off remains enabled without a pending stop.");
            capture("03-native-cancel-persisted.png", "Native explicit cancellation persisted; empty Next stops and the actual cancellation feedback.");
        });
        add("wait past cancelled deadlines", () -> settled() && exists("04-deadlines-proof.json"), () -> {
            proof("04-deadlines-proof.json"); require(connected(), "Disconnected while observing cancelled deadlines.");
            beforeSnapshots = snapshots; click("Refresh");
        });
        add("verify native refresh after deadlines", BehaviorClient::newSnapshot, () -> {
            require(!last.denied() && !last.error() && last.status().startsWith("Active.") && last.occurrences().isEmpty()
                    && System.currentTimeMillis() >= plan.observeUntilMillis()
                    && BehaviorSupport.JSON.toJsonTree(last.config()).equals(BehaviorSupport.JSON.toJsonTree(saved.config())), "Cancelled run reappeared or server became unhealthy.");
            require(!studio().hasUnsavedChanges() && Boolean.FALSE.equals(uiField("waiting")), "Refresh left a pending draft/request.");
            REPORT.put("afterDeadlinesSnapshot", last); signal("04-client-after-deadlines.json", last);
            check("cancelled-deadlines-stay-consumed", "Same connected server remained active past both original and deferred deadlines; native Refresh still shows no pending stop.");
            capture("04-native-after-deadlines.png", "Same connected client after both cancelled deadlines; native Refresh shows no upcoming stop. Timing and live/disk proof are in server logs/results.");
        });
        add("complete and stop disposable fixture", () -> settled() && exists("server-pass.json"), () -> {
            signal("client-complete.json", Map.of("status", "PASS", "announcements", announcements, "previews", previews, "utc", Instant.now().toString()));
            expectDisconnect = true; command("stop");
        });
        add("capture normal disconnect", () -> mc().screen instanceof DisconnectedScreen && settled(),
                () -> capture("05-normal-fixture-stop.png", "Normal disconnect after the fixture operator's final /stop; not scheduled shutdown or host relaunch evidence."));
        add("finish actual client", BehaviorClient::settled, () -> {
            try { finished = true; write("PASS", "Exact beta.3 native active save, deferral and cancellation persisted; cancelled deadlines passed without a stop."); mc().stop(); }
            catch (Exception error) { throw new IllegalStateException(error); }
        });
        write("RUNNING", null);
    }
    private static void response(String expected) {
        require(!last.denied() && !last.error() && last.status().startsWith("Active.") && expected.equals(last.message())
                && expected.equals(uiField("feedback")) && Boolean.FALSE.equals(uiField("error")) && Boolean.FALSE.equals(uiField("waiting")), "Native footer/error/waiting state differs from server response.");
        require(BehaviorSupport.snapshotState((StudioSnapshot)uiField("snapshot")).equals(BehaviorSupport.snapshotState(last))
                && !studio().hasUnsavedChanges(), "Visible state differs or native action dirtied the draft.");
    }
    private static void proof(String file) {
        try { require(BehaviorSupport.read(file, JsonObject.class).get("status").getAsString().equals("PASS"), "Server proof failed: " + file); }
        catch (Exception error) { throw new IllegalStateException(error); }
    }
    private static Object uiField(String name) {
        try { var field = StudioScreen.class.getDeclaredField(name); field.setAccessible(true); return field.get(studio()); }
        catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }
    private static boolean newSnapshot() { return snapshots > beforeSnapshots && last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(); }
    private static void command(String value) {
        require(List.of("restartstudio", "stop").contains(value), "Unknown fixture command.");
        mc().setScreen(new ChatScreen("/" + value)); require(mc().screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Chat did not handle Enter.");
        INPUTS.add(Map.of("command", value, "utc", Instant.now().toString()));
    }
    private static List<Button> buttons(String label) { return mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).filter(b -> b.getMessage().getString().equals(label)).toList(); }
    private static void click(String label) {
        require(buttons(label).size() == 1, "Ambiguous/missing button: " + label);
        Button button = buttons(label).getFirst(); require(button.active && button.visible, "Unavailable button: " + label);
        require(mc().screen.mouseClicked(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0, 0), "Native click failed.");
        INPUTS.add(Map.of("button", label, "utc", Instant.now().toString()));
    }
    private static EditBox field(String name) { return mc().screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).filter(f -> f.getMessage().getString().equals(name)).findFirst().orElse(null); }
    private static void typePaged(String name, String value) {
        for (int i = 0; i < 8 && field(name) == null; i++) click(">");
        EditBox box = field(name); require(box != null, "Missing field: " + name);
        require(mc().screen.mouseClicked(box.getX() + 3, box.getY() + 8, 0), "Field focus failed.");
        require(mc().screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "Field End failed.");
        for (int i = box.getValue().length(); i > 0; i--) require(mc().screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0), "Field Backspace failed.");
        for (char c : value.toCharArray()) require(mc().screen.charTyped(c, 0), "Field input failed.");
        require(box.getValue().equals(value), "Native field differs."); INPUTS.add(Map.of("field", name, "value", value));
    }
    private static void movePointerOutside() {
        double x = 2.0 * mc().getWindow().getScreenWidth() / mc().screen.width;
        double y = 2.0 * mc().getWindow().getScreenHeight() / mc().screen.height;
        try {
            var callback = mc().mouseHandler.getClass().getDeclaredMethod("onMove", long.class, double.class, double.class);
            callback.setAccessible(true); callback.invoke(mc().mouseHandler, mc().getWindow().getWindow(), x, y);
            require(Math.abs(mc().mouseHandler.xpos() - x) < .01 && Math.abs(mc().mouseHandler.ypos() - y) < .01, "Native cursor did not move.");
        } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }
    private static void add(String name, BooleanSupplier ready, Runnable action) { STEPS.add(new Step(name, ready, action)); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail)); }
    private static void capture(String name, String scope) {
        require(captureName == null, "Capture pending."); movePointerOutside();
        captureName = name; captureScope = scope; captureAfter = frames + 5;
    }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("announcements", announcements); REPORT.put("previews", previews);
        REPORT.put("updatedUtc", Instant.now().toString()); REPORT.put("currentStep", step < STEPS.size() ? STEPS.get(step).name() : "complete");
        BehaviorSupport.write(output().resolve("client.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failure.printStackTrace(); finished = true;
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
        mc().stop();
    }
}
