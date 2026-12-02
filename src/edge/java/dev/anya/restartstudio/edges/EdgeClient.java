package dev.anya.restartstudio.edges;

import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.restartstudio.client.ScheduleEditScreen;
import dev.anya.restartstudio.client.StudioScreen;
import dev.anya.restartstudio.core.ScheduleSpec;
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
import net.minecraft.client.GuiMessage;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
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
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

/** Actual connected client; all product changes use native commands, fields and buttons. */
@EventBusSubscriber(modid = "restartstudio_edges", value = Dist.CLIENT)
public final class EdgeClient {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), SHOTS = new ArrayList<>(), INPUTS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String phase, captureName, captureScope;
    private static int step, ticks, snapshots, beforeSnapshots, announcements, previews, reloadAcks;
    private static long stepStart, frames, captureAfter, watchStart;
    private static boolean initialized, finished, inTick, expectDisconnect;
    private static StudioSnapshot last;
    private static EdgeSupport.Plan plan;
    private static EdgeSupport.ClientBaseline baseline;
    private static final String RELOAD_ACK = "Studio reloaded; expired occurrences will not run.";
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean settled() { return ticks >= 8 && captureName == null; }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static boolean exists(String name) { return Files.exists(EdgeSupport.exchange().resolve(name)); }
    private static StudioScreen studio() { return (StudioScreen)mc().screen; }
    private static void require(boolean value, String detail) { EdgeSupport.require(value, detail); }
    private static void signal(String name, Object value) {
        try { EdgeSupport.write(EdgeSupport.exchange().resolve(name), value); }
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
            if (mc().screen instanceof DisconnectedScreen && !expectDisconnect) throw new IllegalStateException("Unexpected disconnect, including any catch-up stop.");
            Step current = STEPS.get(step);
            require(System.nanoTime() - stepStart < 150_000_000_000L, "Timed out at " + current.name());
            require(announcements == 0 && previews == 0, "Unexpected scheduled announcement or preview during offline-edge fixture.");
            if (current.ready().getAsBoolean()) {
                System.out.println("EDGE_STEP " + phase + " " + step + " " + current.name());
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
            SHOTS.add(Map.of("file", captureName, "scope", captureScope, "phase", phase, "sha256", EdgeSupport.hash(path),
                    "capturedUtc", Instant.now().toString(), "frame", frames, "guiScale", mc().getWindow().getGuiScale(),
                    "logicalWidth", mc().getWindow().getGuiScaledWidth(), "logicalHeight", mc().getWindow().getGuiScaledHeight()));
            captureName = null; write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize() throws Exception {
        phase = EdgeSupport.phase();
        REPORT.put("phase", phase); REPORT.put("loadedArtifact", EdgeSupport.artifact());
        REPORT.put("pid", ProcessHandle.current().pid()); REPORT.put("bootId", UUID.randomUUID().toString());
        REPORT.put("checks", CHECKS); REPORT.put("screenshots", SHOTS); REPORT.put("nativeInputs", INPUTS);
        REPORT.put("inputMethod", "Actual connected operator; ChatScreen+Enter, screen mouse clicks and field keyboard events. No direct Studio packets or engine mutations.");
        REPORT.put("captureMethod", "Original Minecraft framebuffer after three rendered frames. No image editing or separate demo.");
        var oldSnapshot = StudioNetwork.clientSnapshot;
        StudioNetwork.clientSnapshot = value -> { last = value; snapshots++; oldSnapshot.accept(value); };
        var oldAnnouncement = StudioNetwork.clientAnnouncement;
        StudioNetwork.clientAnnouncement = value -> { if (value.preview()) previews++; else announcements++; oldAnnouncement.accept(value); };
        if (phase.equals("resume")) {
            plan = EdgeSupport.read("plan.json", EdgeSupport.Plan.class);
            baseline = EdgeSupport.read("initial-client.json", EdgeSupport.ClientBaseline.class);
        }
        add("connect real operator", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, () -> {
            mc().options.guiScale().set(2); mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
            mc().options.joinedFirstServer = true; mc().getTutorial().setStep(TutorialSteps.NONE); mc().resizeDisplay();
            ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                    new ServerData("Disposable offline edges", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
        });
        add("open native Studio", () -> connected() && settled(), () -> {
            require(mc().player.hasPermissions(4), "Native stop requires fixture operator level four.");
            beforeSnapshots = snapshots; command("restartstudio");
        });
        if (phase.equals("initial")) initialSteps(); else resumeSteps();
        add("complete and submit normal stop", () -> settled() && exists(phase.equals("initial") ? "initial-server.json" : "resume-server-pass.json"), () -> {
            if (phase.equals("initial")) require(plan.dueMillis() - System.currentTimeMillis() > 20_000, "Insufficient time for clean stop before deadline.");
            signal(phase + "-client-complete.json", Map.of("status", "PASS", "announcements", announcements, "utc", Instant.now().toString()));
            expectDisconnect = true; command("stop");
        });
        add("capture normal disconnect", () -> mc().screen instanceof DisconnectedScreen && settled(), () -> capture("normal-stop.png", "Actual disconnect after operator native /stop; lifecycle and exit verified separately"));
        add("finish actual client", EdgeClient::settled, () -> {
            try { finished = true; write("PASS", "Native offline/timezone workflow complete."); mc().stop(); }
            catch (Exception error) { throw new IllegalStateException(error); }
        });
        write("RUNNING", null);
    }
    private static void initialSteps() {
        add("enter configured zone in fresh Studio", EdgeClient::newSnapshot, () -> {
            goodSnapshot(); require(!last.config().enabled && last.config().revision == 0, "Not fresh/inactive.");
            plan = EdgeSupport.plan(); signal("plan.json", plan); REPORT.put("plan", plan);
            click("Clock & rules"); type("Time zone", plan.zone()); type("Warnings before a stop (seconds)", "");
            capture("01-configured-zone.png", "Actual native draft sets Asia/Kathmandu and no warnings; server JVM uses Pacific/Honolulu");
        });
        addSchedule(EdgeSupport.ONCE, ScheduleSpec.Kind.ONCE);
        addSchedule(EdgeSupport.DAILY, ScheduleSpec.Kind.DAILY);
        addSchedule(EdgeSupport.WEEKLY, ScheduleSpec.Kind.WEEKLY);
        addSchedule(EdgeSupport.SURVIVOR, ScheduleSpec.Kind.ONCE);
        add("save four real schedules", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            click("Scheduler: INACTIVE"); beforeSnapshots = snapshots; click("Save & apply");
        });
        add("verify independently planned instants", EdgeClient::newSnapshot, () -> {
            goodSnapshot(); require(last.config().enabled && last.config().revision == 1 && last.config().zoneId.equals(plan.zone())
                    && last.occurrences().size() == 4 && last.config().warningSeconds.isEmpty(), "Native approval differs.");
            require(last.occurrences().stream().allMatch(p -> Instant.parse(p.due()).toEpochMilli() == plan.dueMillis()), "Configured-zone conversion differs from explicit instant plan.");
            check("nondefault-zone-native-approval", "Four native local date/time entries map to the exact planned UTC instant despite different client/server JVM zones.");
            click("Next stops"); capture("03-before-downtime.png", "Approved occurrences before the real offline deadline; original UTC instants are in the report");
        });
        add("defer survivor through native controls", EdgeClient::settled, () -> {
            int index = occurrenceIndex(EdgeSupport.SURVIVOR); gotoOccurrence(index);
            type("Deferral minutes", "10"); beforeSnapshots = snapshots;
            clickButton(buttons("Defer this run").get(index % pendingCapacity()));
        });
        add("record deferred baseline before original time", EdgeClient::newSnapshot, () -> {
            goodSnapshot(); var survivor = occurrence(EdgeSupport.SURVIVOR);
            require(Instant.parse(survivor.originalDue()).toEpochMilli() == plan.dueMillis()
                    && Instant.parse(survivor.due()).toEpochMilli() == plan.deferredMillis()
                    && survivor.deferrals() == 1 && survivor.deferredMinutes() == 10, "Native deferred baseline differs.");
            baseline = new EdgeSupport.ClientBaseline(last.config(), last.occurrences());
            signal("initial-client.json", baseline); signal("initial-client-ready.json", Map.of("ready", true));
            REPORT.put("approvedBaseline", baseline); gotoOccurrence(occurrenceIndex(EdgeSupport.SURVIVOR));
            capture("04-deferred-survivor.png", "Native ten-minute deferral remains future when the original deadline later passes offline");
        });
    }
    private static void addSchedule(String name, ScheduleSpec.Kind kind) {
        add("open native schedule form: " + name, () -> mc().screen instanceof StudioScreen && settled(), () -> {
            if (studio().currentTab() != StudioScreen.Tab.SCHEDULES) click("Schedules");
            click("Add schedule");
        });
        add("fill native schedule: " + name, () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            if (kind != ScheduleSpec.Kind.DAILY) click("Type: DAILY");
            if (kind == ScheduleSpec.Kind.ONCE) click("Type: WEEKLY");
            type("Schedule name", name); type("Local time (24-hour HH:mm)", plan.time());
            if (kind == ScheduleSpec.Kind.ONCE) type("One-off date (yyyy-MM-dd)", plan.date());
            if (kind == ScheduleSpec.Kind.WEEKLY) type("Days: Mon=1 ... Sun=7", Integer.toString(plan.weekday()));
            type("Reason", "Disposable offline edge");
            if (kind == ScheduleSpec.Kind.WEEKLY) capture("02-weekly-local-day.png", "Native weekly form uses the weekday of the configured-zone deadline, independent of server JVM date");
        });
        add("keep schedule draft: " + name, EdgeClient::settled, () -> click("Keep in draft"));
    }
    private static void resumeSteps() {
        add("inspect reconciled native next stops", EdgeClient::newSnapshot, () -> {
            assertResumed(); REPORT.put("rejoinedSnapshot", last); click("Next stops");
            capture("01-rejoined-next-stops.png", "New game JVM: expired one-off absent, deferred survivor retained, recurring next local day/week shown");
        });
        add("inspect retained configured zone", EdgeClient::settled, () -> {
            click("Clock & rules"); require(field("Time zone").getValue().equals(plan.zone()), "Native zone field changed with JVM timezone.");
            capture("02-retained-zone.png", "Actual reopened Studio retains Asia/Kathmandu while the new server JVM uses Pacific/Auckland");
        });
        add("submit actual reload", EdgeClient::settled, () -> { reloadAcks = chatCount(RELOAD_ACK); command("restartstudio reload"); });
        add("observe native reload acknowledgement", () -> settled() && chatCount(RELOAD_ACK) > reloadAcks, () -> {
            mc().setScreen(new ChatScreen("")); capture("03-reload-acknowledgement.png", "Actual reload acknowledgement after offline reconciliation; expired runs are not caught up");
        });
        add("reopen after reload", EdgeClient::settled, () -> { beforeSnapshots = snapshots; command("restartstudio"); });
        add("verify unchanged results after reload", EdgeClient::newSnapshot, () -> {
            assertResumed(); REPORT.put("afterReloadSnapshot", last); click("Next stops");
            signal("resume-client-ready.json", Map.of("ready", true)); watchStart = System.nanoTime();
        });
        add("observe no catch-up after real restart and reload", () -> settled() && System.nanoTime() - watchStart >= 10_000_000_000L
                && exists("resume-reload-proof.json") && exists("resume-server-pass.json"), () -> {
            assertResumed(); require(connected() && announcements == 0 && previews == 0, "Unexpected catch-up effects.");
            check("missed-and-deferred-native-rejoin", "Rejoined native snapshots retain approved settings and deferred identity; expired one-off absent, daily/weekly next dates exact.");
            check("reload-and-observation", "Native reload acknowledgement, unchanged reconciled snapshot, ten seconds of continued connection and zero announcements/previews.");
            capture("04-after-reload-observation.png", "Actual Next stops after native reload and ten-second observation; no catch-up stop or duplicate expired occurrence");
        });
    }
    private static void assertResumed() {
        goodSnapshot(); require(EdgeSupport.JSON.toJsonTree(last.config()).equals(EdgeSupport.JSON.toJsonTree(baseline.config())), "Approved config changed across process/timezone/reload.");
        require(last.occurrences().size() == 3 && last.occurrences().stream().noneMatch(p -> p.scheduleName().equals(EdgeSupport.ONCE)), "Expired one-off revived or wrong future count.");
        for (String name : List.of(EdgeSupport.DAILY, EdgeSupport.WEEKLY, EdgeSupport.SURVIVOR)) {
            var now = occurrence(name); var prior = baseline.occurrences().stream().filter(p -> p.scheduleName().equals(name)).findFirst().orElseThrow();
            long expected = name.equals(EdgeSupport.DAILY) ? plan.nextDailyMillis() : name.equals(EdgeSupport.WEEKLY) ? plan.nextWeeklyMillis() : plan.deferredMillis();
            require(Instant.parse(now.due()).toEpochMilli() == expected && now.scheduleId().equals(prior.scheduleId()), "Next due or schedule identity differs: " + name);
            if (name.equals(EdgeSupport.SURVIVOR)) require(now.occurrenceId().equals(prior.occurrenceId()) && now.originalDue().equals(prior.originalDue())
                    && now.deferrals() == 1 && now.deferredMinutes() == 10, "Deferred identity/counters changed after original deadline.");
            else require(!now.occurrenceId().equals(prior.occurrenceId()) && now.originalDue().equals(now.due()) && now.deferrals() == 0, "Recurring identity not advanced correctly.");
        }
    }
    private static boolean newSnapshot() { return snapshots > beforeSnapshots && last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(); }
    private static void goodSnapshot() { require(last != null && !last.error() && !last.denied() && last.config() != null, "Expected successful authorized snapshot."); }
    private static StudioSnapshot.Occurrence occurrence(String name) { return last.occurrences().stream().filter(p -> p.scheduleName().equals(name)).findFirst().orElseThrow(); }
    private static int occurrenceIndex(String name) { return last.occurrences().indexOf(occurrence(name)); }
    private static int pendingCapacity() { return Math.max(1, (mc().screen.height - 92 - 65) / 66); }
    private static void gotoOccurrence(int index) {
        if (studio().currentTab() != StudioScreen.Tab.PENDING) click("Next stops");
        int page = index / pendingCapacity();
        while (studio().currentPage() < page) click(">");
        while (studio().currentPage() > page) click("<");
    }
    private static void command(String value) {
        require(List.of("restartstudio", "restartstudio reload", "stop").contains(value), "Unknown fixture command.");
        mc().setScreen(new ChatScreen("/" + value)); require(mc().screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Chat did not handle Enter.");
        INPUTS.add(Map.of("command", value, "utc", Instant.now().toString()));
    }
    private static List<Button> buttons(String label) { return mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).filter(b -> b.getMessage().getString().equals(label)).toList(); }
    private static void click(String label) { require(buttons(label).size() == 1, "Ambiguous/missing button: " + label); clickButton(buttons(label).getFirst()); }
    private static void clickButton(Button button) {
        require(button.active && button.visible, "Button unavailable: " + button.getMessage().getString());
        String label = button.getMessage().getString();
        require(mc().screen.mouseClicked(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0, 0), "Native click failed.");
        INPUTS.add(Map.of("button", label, "utc", Instant.now().toString()));
    }
    private static EditBox field(String name) { return mc().screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).filter(f -> f.getMessage().getString().equals(name)).findFirst().orElseThrow(); }
    private static void type(String name, String value) {
        EditBox box = field(name); require(mc().screen.mouseClicked(box.getX() + box.getWidth() / 2.0, box.getY() + box.getHeight() / 2.0, 0), "Field focus failed.");
        require(mc().screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "Field End failed.");
        int existing = box.getValue().length();
        for (int i = 0; i < existing; i++) require(mc().screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0), "Field Backspace failed.");
        for (char c : value.toCharArray()) require(mc().screen.charTyped(c, 0), "Field char input failed.");
        require(box.getValue().equals(value), "Native field content differs.");
        INPUTS.add(Map.of("field", name, "value", value, "method", "Native mouse focus and keyboard events"));
    }
    @SuppressWarnings("unchecked") private static int chatCount(String text) {
        try {
            var field = ChatComponent.class.getDeclaredField("allMessages"); field.setAccessible(true);
            return (int)((List<GuiMessage>)field.get(mc().gui.getChat())).stream().filter(m -> m.content().getString().equals(text)).count();
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
    }
    private static void add(String name, BooleanSupplier ready, Runnable action) { STEPS.add(new Step(name, ready, action)); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail)); }
    private static void capture(String name, String scope) { require(captureName == null, "Capture pending."); captureName = name; captureScope = scope; captureAfter = frames + 3; }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("announcements", announcements); REPORT.put("previews", previews);
        REPORT.put("updatedUtc", Instant.now().toString()); REPORT.put("currentStep", step < STEPS.size() ? STEPS.get(step).name() : "complete");
        EdgeSupport.write(output().resolve("client.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failure.printStackTrace(); finished = true;
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
        mc().stop();
    }
}
