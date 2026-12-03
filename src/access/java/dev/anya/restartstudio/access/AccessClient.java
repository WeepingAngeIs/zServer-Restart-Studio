package dev.anya.restartstudio.access;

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
import net.minecraft.client.GuiMessage;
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

/** Ordinary ChatScreen Enter and native widgets only. No fabricated packets or handler requests. */
@EventBusSubscriber(modid = "restartstudio_access", value = Dist.CLIENT)
public final class AccessClient {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> SHOTS = new ArrayList<>(), INPUTS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String role, captureName, captureScope;
    private static int step, ticks, snapshots, beforeSnapshots, announcements, previews;
    private static long stepStart, frames, captureAfter, attemptMillis;
    private static boolean initialized, finished, inTick, expectDisconnect, witnessReady, attempted, denied, witnessComplete, studioEverOpened;
    private static StudioSnapshot last, saved;
    private static AccessSupport.Plan plan;
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean settled() { return ticks >= 8 && captureName == null; }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static boolean exists(String name) { return Files.exists(AccessSupport.exchange().resolve(name)); }
    private static StudioScreen studio() { return (StudioScreen)mc().screen; }
    private static void require(boolean value, String detail) { AccessSupport.require(value, detail); }
    private static void signal(String name, Object value) {
        try { AccessSupport.write(AccessSupport.exchange().resolve(name), value); }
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
            require(announcements == 0 && previews == 0, "No warning/preview belongs in this access-only check.");
            if (mc().screen instanceof StudioScreen) studioEverOpened = true;
            if (role.equals("witness")) { witness(); return; }
            if (mc().screen instanceof DisconnectedScreen && !expectDisconnect) throw new IllegalStateException("Unexpected operator disconnect.");
            Step current = STEPS.get(step);
            require(System.nanoTime() - stepStart < 120_000_000_000L, "Timed out at " + current.name());
            if (current.ready().getAsBoolean()) {
                System.out.println("ACCESS_STEP " + step + " " + current.name());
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
            SHOTS.add(Map.of("file", captureName, "scope", captureScope, "role", role, "sha256", AccessSupport.hash(path),
                    "capturedUtc", Instant.now().toString(), "frame", frames, "guiScale", mc().getWindow().getGuiScale(),
                    "logicalWidth", mc().getWindow().getGuiScaledWidth(), "logicalHeight", mc().getWindow().getGuiScaledHeight()));
            if (captureName.equals("00-regular-entry-denied.png")) signal("witness-denial-captured.json", denial());
            if (captureName.equals("01-operator-entry-allowed.png")) signal("operator-entry-captured.json", Map.of("status", "PASS", "capture", SHOTS.getLast()));
            captureName = null; write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize() throws Exception {
        role = System.getProperty("restartstudio.accessRole");
        require(List.of("operator", "witness").contains(role), "Unknown client role.");
        REPORT.put("loadedArtifact", AccessSupport.artifact()); REPORT.put("pid", ProcessHandle.current().pid());
        REPORT.put("bootId", UUID.randomUUID().toString()); REPORT.put("role", role); REPORT.put("screenshots", SHOTS);
        REPORT.put("nativeInputs", INPUTS);
        REPORT.put("inputMethod", "Actual ChatScreen Enter, native mouse clicks and keyboard fields. No forged payload, direct network request or handler call.");
        REPORT.put("captureMethod", "Unmodified Minecraft framebuffer after five rendered frames in this same connected access test. No separate demo.");
        REPORT.put("scope", "Ordinary regular-player /restartstudio denied, then operator opens it on the same server; existing future schedule stays unchanged.");
        var oldSnapshot = StudioNetwork.clientSnapshot;
        StudioNetwork.clientSnapshot = value -> {
            oldSnapshot.accept(value); last = value; snapshots++;
            if (role.equals("witness")) fail(new IllegalStateException("Regular player received an unauthorized Studio snapshot."));
        };
        var oldAnnouncement = StudioNetwork.clientAnnouncement;
        StudioNetwork.clientAnnouncement = value -> { oldAnnouncement.accept(value); if (value.preview()) previews++; else announcements++; };
        add("connect operator", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, AccessClient::connect);
        add("open native Studio for baseline setup", () -> connected() && ticks >= 100 && exists("witness-ready.json"), () -> {
            require(mc().player.hasPermissions(4), "Fixture operator required."); beforeSnapshots = snapshots; command("restartstudio");
        });
        add("prepare one distant future baseline", AccessClient::newSnapshot, () -> {
            require(!last.denied() && !last.error() && !last.config().enabled && last.config().revision == 0, "Not fresh/inactive.");
            require(last.config().zoneId.equals("UTC"), "Approved fixture default zone differs.");
            plan = AccessSupport.plan(); REPORT.put("plan", plan); signal("plan.json", plan);
            click("Add schedule");
        });
        add("approve native baseline only", () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            click("Type: DAILY"); click("Type: WEEKLY"); typePaged("Schedule name", AccessSupport.NAME);
            typePaged("Local time (24-hour HH:mm)", plan.time()); typePaged("One-off date (yyyy-MM-dd)", plan.date());
            typePaged("Reason", AccessSupport.REASON); click("Keep in draft"); click("Scheduler: INACTIVE");
            beforeSnapshots = snapshots; click("Save & apply");
        });
        add("record approved baseline", AccessClient::newSnapshot, () -> {
            require(!last.error() && !last.denied() && last.message().equals(AccessSupport.SAVED) && last.config().enabled
                    && last.config().revision == 1 && last.config().schedules.size() == 1 && last.occurrences().size() == 1,
                    "Wrong approved baseline.");
            require(Instant.parse(last.occurrences().getFirst().due()).toEpochMilli() == plan.dueMillis()
                    && plan.dueMillis() - System.currentTimeMillis() > 82_000_000, "Baseline is not safely distant.");
            saved = last; REPORT.put("savedSnapshot", saved); signal("01-baseline-result.json", saved);
            click("Next stops"); capture("00-approved-baseline.png", "Native operator setup establishes one approved distant future occurrence before the permission attempt; baseline only.");
        });
        add("close baseline and permit regular entry attempt", () -> settled() && exists("01-baseline-proof.json"), () -> {
            click("Close"); signal("start-access.json", Map.of("status", "READY", "utc", Instant.now().toString()));
        });
        add("operator opens same entry after regular denial", () -> settled() && exists("02-denied-proof.json"), () -> {
            require(mc().screen == null, "Operator should be in the live world."); beforeSnapshots = snapshots; command("restartstudio");
        });
        add("record operator positive control", AccessClient::newSnapshot, () -> {
            require(!last.error() && !last.denied() && AccessSupport.snapshotState(last).equals(AccessSupport.snapshotState(saved))
                    && !studio().hasUnsavedChanges(), "Native operator reopening changed state or failed authorization.");
            REPORT.put("reopenedSnapshot", last); signal("03-operator-result.json", last);
            click("Next stops"); capture("01-operator-entry-allowed.png", "Operator reopens /restartstudio on the same connected server after regular-player denial; the same approved entry and pending stop remain readable.");
        });
        add("finish only after paired access proofs", () -> settled() && exists("server-pass.json") && exists("witness-final.json"), () -> {
            signal("client-complete.json", Map.of("status", "PASS", "utc", Instant.now().toString()));
            expectDisconnect = true; command("stop");
        });
        add("finish operator", () -> mc().screen instanceof DisconnectedScreen && settled(), () -> finish("Native operator positive control passed on the same disposable server with unchanged schedule state."));
        write("RUNNING", null);
    }
    private static void connect() {
        mc().options.guiScale().set(2); mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
        mc().options.joinedFirstServer = true; mc().getTutorial().setStep(TutorialSteps.NONE); mc().resizeDisplay();
        ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                new ServerData("Disposable beta.3 access", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
    }
    private static void witness() throws Exception {
        require(snapshots == 0 && !studioEverOpened, "Regular player opened or received Studio state.");
        if (mc().screen instanceof DisconnectedScreen) {
            require(exists("client-complete.json") && witnessComplete, "Unexpected regular-player disconnect.");
            finish("Ordinary /restartstudio denied through native chat; no Studio or snapshot, including after operator reopening."); return;
        }
        if (mc().screen instanceof TitleScreen && mc().getOverlay() == null) { connect(); ticks = 0; return; }
        require(System.nanoTime() - stepStart < 300_000_000_000L, "Regular-player timeout.");
        if (!connected() || ticks < 100 && !witnessReady) return;
        require(!mc().player.hasPermissions(2), "Regular player unexpectedly has operator permission.");
        if (!witnessReady) {
            witnessReady = true; signal("witness-ready.json", Map.of("status", "READY", "operator", false));
        }
        if (!attempted && exists("start-access.json") && settled()) {
            require(errors().isEmpty(), "Unexpected preexisting command error.");
            attemptMillis = System.currentTimeMillis(); attempted = true; command("restartstudio"); ticks = 0; return;
        }
        if (attempted && !denied && ticks >= 20 && !errors().isEmpty() && settled()) {
            require(mc().screen == null && errors().size() == 1, "Ordinary denial must return once to the world without Studio.");
            denied = true; REPORT.put("nativeDenial", denial());
            capture("00-regular-entry-denied.png", "Regular player submits the same /restartstudio through native chat; vanilla unknown/incomplete-command denial is visible over the world, with no Studio opened.");
        }
        if (denied && !witnessComplete && settled() && exists("03-operator-proof.json") && exists("operator-entry-captured.json")) {
            witnessComplete = true; signal("witness-final.json", denial());
        }
    }
    @SuppressWarnings("unchecked") private static List<String> errors() {
        var all = (List<GuiMessage>)readField(mc().gui.getChat(), "allMessages");
        return all.stream().map(x -> x.content().getString()).filter(x -> x.contains("Unknown or incomplete command")).toList();
    }
    private static Map<String, Object> denial() {
        require(snapshots == 0 && !studioEverOpened && errors().size() == 1, "Missing actual native denial.");
        return Map.of("status", "PASS", "command", "restartstudio", "attemptMillis", attemptMillis, "observedUtc", Instant.now().toString(),
                "chatErrors", errors(), "snapshots", snapshots, "studioEverOpened", studioEverOpened,
                "announcements", announcements, "previews", previews);
    }
    private static Object readField(Object object, String name) {
        try { var f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object); }
        catch (ReflectiveOperationException error) { throw new IllegalStateException("Cannot observe " + name, error); }
    }
    private static boolean newSnapshot() { return snapshots > beforeSnapshots && last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(); }
    private static void command(String value) {
        require(List.of("restartstudio", "stop").contains(value) && (!role.equals("witness") || value.equals("restartstudio")), "Unknown fixture command.");
        mc().setScreen(new ChatScreen("/" + value)); require(mc().screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Chat did not accept Enter.");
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
    private static void add(String name, BooleanSupplier ready, Runnable action) { STEPS.add(new Step(name, ready, action)); }
    private static void capture(String name, String scope) {
        require(captureName == null, "Capture pending.");
        if (mc().screen != null) {
            try {
                var method = mc().mouseHandler.getClass().getDeclaredMethod("onMove", long.class, double.class, double.class);
                method.setAccessible(true); method.invoke(mc().mouseHandler, mc().getWindow().getWindow(),
                        2.0 * mc().getWindow().getScreenWidth() / mc().screen.width, 2.0 * mc().getWindow().getScreenHeight() / mc().screen.height);
            } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
        }
        captureName = name; captureScope = scope; captureAfter = frames + 5;
    }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("announcements", announcements); REPORT.put("previews", previews);
        REPORT.put("snapshots", snapshots); REPORT.put("studioEverOpened", studioEverOpened);
        REPORT.put("updatedUtc", Instant.now().toString()); REPORT.put("currentStep", role.equals("witness") ? "ordinary denied entry" : step < STEPS.size() ? STEPS.get(step).name() : "complete");
        AccessSupport.write(output().resolve(role + ".json"), REPORT);
    }
    private static void finish(String detail) { try { finished = true; write("PASS", detail); mc().stop(); } catch (Exception failure) { fail(failure); } }
    private static void fail(Throwable failure) {
        failure.printStackTrace(); finished = true;
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
        mc().stop();
    }
}
