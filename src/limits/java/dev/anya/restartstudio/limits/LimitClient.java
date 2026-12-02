package dev.anya.restartstudio.limits;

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

/** Actual native operator input. No direct requests, product mutations or synthetic screens. */
@EventBusSubscriber(modid = "restartstudio_limits", value = Dist.CLIENT)
public final class LimitClient {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), SHOTS = new ArrayList<>(), INPUTS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String captureName, captureScope;
    private static int step, ticks, snapshots, beforeSnapshots, announcements, previews;
    private static long stepStart, frames, captureAfter;
    private static boolean initialized, finished, inTick, expectDisconnect;
    private static StudioSnapshot last, beforeRequest;
    private static LimitSupport.Plan plan;
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean settled() { return ticks >= 8 && captureName == null; }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static boolean exists(String name) { return Files.exists(LimitSupport.exchange().resolve(name)); }
    private static StudioScreen studio() { return (StudioScreen)mc().screen; }
    private static void require(boolean value, String detail) { LimitSupport.require(value, detail); }
    private static void signal(String name, Object value) {
        try { LimitSupport.write(LimitSupport.exchange().resolve(name), value); }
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
            require(System.nanoTime() - stepStart < 120_000_000_000L, "Timed out at " + current.name());
            require(announcements == 0 && previews == 0, "Unexpected announcement or preview in the limit fixture.");
            if (current.ready().getAsBoolean()) {
                System.out.println("LIMIT_STEP " + step + " " + current.name());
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
            SHOTS.add(Map.of("file", captureName, "scope", captureScope, "sha256", LimitSupport.hash(path),
                    "capturedUtc", Instant.now().toString(), "frame", frames, "guiScale", mc().getWindow().getGuiScale(),
                    "logicalWidth", mc().getWindow().getGuiScaledWidth(), "logicalHeight", mc().getWindow().getGuiScaledHeight()));
            captureName = null; write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize() throws Exception {
        REPORT.put("loadedArtifact", LimitSupport.artifact()); REPORT.put("pid", ProcessHandle.current().pid());
        REPORT.put("bootId", UUID.randomUUID().toString()); REPORT.put("checks", CHECKS); REPORT.put("screenshots", SHOTS);
        REPORT.put("nativeInputs", INPUTS); REPORT.put("cases", LimitSupport.CASES);
        REPORT.put("inputMethod", "Connected operator; ChatScreen and Enter, actual screen mouse clicks and keyboard events. No direct Studio packets or engine mutations.");
        REPORT.put("captureMethod", "Original Minecraft framebuffer after three rendered frames. Same real test, not a separate visual demo.");
        var oldSnapshot = StudioNetwork.clientSnapshot;
        StudioNetwork.clientSnapshot = value -> { last = value; snapshots++; oldSnapshot.accept(value); };
        var oldAnnouncement = StudioNetwork.clientAnnouncement;
        StudioNetwork.clientAnnouncement = value -> { if (value.preview()) previews++; else announcements++; oldAnnouncement.accept(value); };
        add("connect real operator", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, () -> {
            mc().options.guiScale().set(2); mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
            mc().options.joinedFirstServer = true; mc().getTutorial().setStep(TutorialSteps.NONE); mc().resizeDisplay();
            ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                    new ServerData("Disposable native deferral limits", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
        });
        add("open native Studio", () -> connected() && settled(), () -> {
            require(mc().player.hasPermissions(4), "Fixture operator level four required for final native stop.");
            beforeSnapshots = snapshots; command("restartstudio");
        });
        add("enter native deferral rules", LimitClient::newSnapshot, () -> {
            require(!last.denied() && !last.error() && !last.config().enabled && last.config().revision == 0, "Not fresh/inactive.");
            plan = LimitSupport.plan(); signal("plan.json", plan); REPORT.put("plan", plan);
            click("Clock & rules"); type("Time zone", "UTC"); type("Warnings before a stop (seconds)", "");
            type("Maximum total deferral (minutes)", "3"); type("Maximum deferral actions", "2");
        });
        addSchedule(LimitSupport.BUDGET); addSchedule(LimitSupport.ACTIONS);
        add("approve native settings", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            click("Scheduler: INACTIVE"); beforeSnapshots = snapshots; click("Save & apply");
        });
        add("inspect approved native rules", LimitClient::newSnapshot, () -> {
            require(!last.error() && !last.denied() && last.status().startsWith("Active.") && last.config().enabled
                    && last.config().revision == 1 && last.config().zoneId.equals("UTC") && last.config().warningSeconds.isEmpty()
                    && last.config().maxDeferralMinutes == 3 && last.config().maxDeferrals == 2 && last.occurrences().size() == 2,
                    "Native approval differs from three minutes/two actions.");
            require(last.occurrences().stream().allMatch(p -> Instant.parse(p.due()).toEpochMilli() == plan.dueMillis()
                    && p.deferrals() == 0 && p.deferredMinutes() == 0), "Initial future occurrence differs.");
            signal("client-baseline.json", last); REPORT.put("baseline", last); click("Clock & rules");
            capture("00-approved-rules.png", "Native Save approved three total minutes and two actions per occurrence; warnings empty for this focused deferral test.");
        });
        add("open actual Next stops", () -> settled() && exists("server-baseline.json"), () -> click("Next stops"));
        for (var scenario : LimitSupport.CASES) addCase(scenario);
        add("complete native checks and stop", () -> settled() && exists("server-pass.json"), () -> {
            REPORT.put("finalSnapshot", last);
            signal("client-complete.json", Map.of("status", "PASS", "cases", LimitSupport.CASES.size(), "announcements", announcements,
                    "previews", previews, "utc", Instant.now().toString()));
            expectDisconnect = true; command("stop");
        });
        add("capture normal disconnect", () -> mc().screen instanceof DisconnectedScreen && settled(),
                () -> capture("07-normal-stop.png", "Actual disconnect after fixture operator /stop; lifecycle and process exit recorded separately."));
        add("finish actual client", LimitClient::settled, () -> {
            try { finished = true; write("PASS", "Native minute-budget rejection/recovery and independent action-cap rejection verified."); mc().stop(); }
            catch (Exception error) { throw new IllegalStateException(error); }
        });
        write("RUNNING", null);
    }
    private static void addSchedule(String name) {
        add("open native schedule form: " + name, () -> mc().screen instanceof StudioScreen && settled(), () -> {
            if (studio().currentTab() != StudioScreen.Tab.SCHEDULES) click("Schedules");
            click("Add schedule");
        });
        add("fill native one-off: " + name, () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            click("Type: DAILY"); click("Type: WEEKLY"); type("Schedule name", name);
            type("Local time (24-hour HH:mm)", plan.time()); type("One-off date (yyyy-MM-dd)", plan.date());
            type("Reason", "Disposable deferral limit check"); click("Keep in draft");
        });
    }
    private static void addCase(LimitSupport.Case scenario) {
        String key = LimitSupport.key(scenario);
        add("prepare native " + key, LimitClient::settled, () -> {
            require(studio().currentTab() == StudioScreen.Tab.PENDING && !studio().hasUnsavedChanges(), "Expected clean Next stops screen.");
            beforeRequest = last;
            type("Deferral minutes", Integer.toString(scenario.requestMinutes()));
            signal(key + "-intent.json", Map.of("target", scenario.target(), "minutes", scenario.requestMinutes(), "utc", Instant.now().toString()));
        });
        add("click native " + key, () -> settled() && exists(key + "-ready.json"), () -> {
            int index = last.occurrences().indexOf(occurrence(last, scenario.target()));
            require(index >= 0 && index < buttons("Defer this run").size(), "Target is not visible.");
            beforeSnapshots = snapshots; clickButton(buttons("Defer this run").get(index));
        });
        add("verify displayed " + key, LimitClient::newSnapshot, () -> {
            require(!last.denied() && last.error() != scenario.accepted() && last.status().startsWith("Active."), "Wrong authorization/error/health response.");
            String message = scenario.accepted() ? LimitSupport.ACCEPTED : LimitSupport.REJECTED;
            require(message.equals(last.message()) && message.equals(uiField("feedback"))
                    && Boolean.valueOf(!scenario.accepted()).equals(uiField("error")) && Boolean.FALSE.equals(uiField("waiting")),
                    "Visible footer or waiting/error state differs from actual server response.");
            JsonObject expected = LimitSupport.snapshotState(beforeRequest);
            var prior = occurrence(beforeRequest, scenario.target());
            JsonObject target = expected.getAsJsonObject("pending").getAsJsonObject(prior.occurrenceId());
            if (scenario.accepted()) {
                target.addProperty("due", Instant.parse(prior.due()).plusSeconds(scenario.requestMinutes() * 60L).toString());
                target.addProperty("deferrals", prior.deferrals() + 1);
                target.addProperty("deferredMinutes", prior.deferredMinutes() + scenario.requestMinutes());
            }
            require(expected.equals(LimitSupport.snapshotState(last)), "Native outcome changed another occurrence/config or failed its exact delta.");
            var actual = occurrence(last, scenario.target());
            require(actual.deferrals() == scenario.totalActions() && actual.deferredMinutes() == scenario.totalMinutes(), "Incorrect boundary result.");
            require(LimitSupport.snapshotState((StudioSnapshot)uiField("snapshot")).equals(LimitSupport.snapshotState(last)), "Displayed occurrence state differs from server reply.");
            require(!studio().hasUnsavedChanges(), "Deferral unexpectedly dirtied the configuration draft.");
            signal(key + "-result.json", last);
            check(scenario.name(), scenario.scope()); capture(key + ".png", scenario.scope());
        });
        add("await independent durable proof " + key, () -> settled() && exists(key + "-proof.json"), () -> {
            try { require(LimitSupport.read(key + "-proof.json", JsonObject.class).get("status").getAsString().equals("PASS"), "Server proof failed."); }
            catch (Exception error) { throw new IllegalStateException(error); }
        });
    }
    private static Object uiField(String name) {
        try { var field = StudioScreen.class.getDeclaredField(name); field.setAccessible(true); return field.get(studio()); }
        catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }
    private static StudioSnapshot.Occurrence occurrence(StudioSnapshot snapshot, String name) {
        return snapshot.occurrences().stream().filter(p -> p.scheduleName().equals(name)).findFirst().orElseThrow();
    }
    private static boolean newSnapshot() { return snapshots > beforeSnapshots && last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(); }
    private static void command(String value) {
        require(List.of("restartstudio", "stop").contains(value), "Unknown fixture command.");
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
    private static void add(String name, BooleanSupplier ready, Runnable action) { STEPS.add(new Step(name, ready, action)); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail)); }
    private static void capture(String name, String scope) { require(captureName == null, "Capture pending."); captureName = name; captureScope = scope; captureAfter = frames + 3; }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("announcements", announcements); REPORT.put("previews", previews);
        REPORT.put("updatedUtc", Instant.now().toString()); REPORT.put("currentStep", step < STEPS.size() ? STEPS.get(step).name() : "complete");
        LimitSupport.write(output().resolve("client.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failure.printStackTrace(); finished = true;
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
        mc().stop();
    }
}
