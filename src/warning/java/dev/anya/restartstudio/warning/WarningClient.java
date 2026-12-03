package dev.anya.restartstudio.warning;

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
import java.util.Optional;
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
import net.minecraft.network.chat.Style;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import org.lwjgl.glfw.GLFW;

/** Native UI inputs only; observe the original announcement handler and actual vanilla chat. */
@EventBusSubscriber(modid = "restartstudio_warning", value = Dist.CLIENT)
public final class WarningClient {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> SHOTS = new ArrayList<>(), INPUTS = new ArrayList<>(), DELIVERIES = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String role, captureName, captureScope;
    private static int step, ticks, snapshots, beforeSnapshots, announcements, previews;
    private static long stepStart, frames, captureAfter, receivedMillis, cancelledMillis;
    private static boolean initialized, finished, inTick, expectDisconnect, witnessReady, witnessCaptured, witnessComplete;
    private static StudioSnapshot last, saved;
    private static WarningSupport.Plan plan;
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean settled() { return ticks >= 8 && captureName == null; }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static boolean exists(String name) { return Files.exists(WarningSupport.exchange().resolve(name)); }
    private static StudioScreen studio() { return (StudioScreen)mc().screen; }
    private static void require(boolean value, String detail) { WarningSupport.require(value, detail); }
    private static void signal(String name, Object value) {
        try { WarningSupport.write(WarningSupport.exchange().resolve(name), value); }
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
            require(announcements <= 1 && previews == 0, "Duplicate warning or unexpected private preview.");
            if (announcements == 1 && connected()) assertChat();
            if (role.equals("witness")) { witness(); return; }
            if (mc().screen instanceof DisconnectedScreen && !expectDisconnect) throw new IllegalStateException("Unexpected operator disconnect.");
            Step current = STEPS.get(step);
            require(System.nanoTime() - stepStart < 180_000_000_000L, "Timed out at " + current.name());
            if (current.ready().getAsBoolean()) {
                System.out.println("WARNING_STEP " + step + " " + current.name());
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
            SHOTS.add(Map.of("file", captureName, "scope", captureScope, "role", role, "sha256", WarningSupport.hash(path),
                    "capturedUtc", Instant.now().toString(), "frame", frames, "guiScale", mc().getWindow().getGuiScale(),
                    "logicalWidth", mc().getWindow().getGuiScaledWidth(), "logicalHeight", mc().getWindow().getGuiScaledHeight()));
            if (captureName.contains("rendered-warning")) signal(role + "-warning-captured.json", Map.of("status", "PASS", "capture", SHOTS.getLast()));
            captureName = null; write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize() throws Exception {
        role = System.getProperty("restartstudio.warningRole");
        require(List.of("operator", "witness").contains(role), "Unknown client role.");
        REPORT.put("loadedArtifact", WarningSupport.artifact()); REPORT.put("pid", ProcessHandle.current().pid());
        REPORT.put("bootId", UUID.randomUUID().toString()); REPORT.put("role", role); REPORT.put("screenshots", SHOTS);
        REPORT.put("nativeInputs", INPUTS); REPORT.put("deliveries", DELIVERIES);
        REPORT.put("inputMethod", "Connected operator: actual ChatScreen Enter, native mouse clicks, keyboard fields and page controls. Witness receives the ordinary broadcast.");
        REPORT.put("captureMethod", "Unmodified Minecraft framebuffer after five rendered frames in this same connected warning test. No separate demo.");
        REPORT.put("scope", "One normal-template scheduled warning to each of two intended recipients, then native cancel before any stop. No prior matrix rerun.");
        var oldSnapshot = StudioNetwork.clientSnapshot;
        StudioNetwork.clientSnapshot = value -> { oldSnapshot.accept(value); last = value; snapshots++; };
        var oldAnnouncement = StudioNetwork.clientAnnouncement;
        StudioNetwork.clientAnnouncement = value -> {
            try {
                long received = System.currentTimeMillis();
                String screenBefore = mc().screen == null ? "world" : mc().screen.getClass().getSimpleName();
                oldAnnouncement.accept(value); // The exact packaged production handler supplies the real chat message.
                if (value.preview()) previews++; else announcements++;
                require(!value.preview() && announcements == 1, "Expected exactly one ordinary announcement.");
                if (plan == null) plan = WarningSupport.read("plan.json", WarningSupport.Plan.class);
                require(value.text().equals(WarningSupport.EXPECTED_TEXT) && value.fallback().equals(WarningSupport.EXPECTED_PLAIN), "Normal template/countdown differs.");
                require(received >= plan.warningMillis() && received - plan.warningMillis() < 2_000, "Warning delivered outside the configured threshold's bounded transport window.");
                require(screenBefore.equals("world") && mc().screen == null, "Warning must render in ordinary world chat without opening a screen.");
                receivedMillis = received;
                Map<String, Object> delivery = new LinkedHashMap<>();
                delivery.put("receivedUtc", Instant.ofEpochMilli(received).toString()); delivery.put("receivedMillis", received);
                delivery.put("thresholdMillis", plan.warningMillis()); delivery.put("receiptDelayMillis", received - plan.warningMillis());
                delivery.put("text", value.text()); delivery.put("fallback", value.fallback()); delivery.put("preview", value.preview());
                delivery.put("rendered", assertChat()); delivery.put("role", role); delivery.put("screenBefore", screenBefore);
                DELIVERIES.add(delivery); signal(role + "-warning-delivered.json", delivery); write("RUNNING", "One scheduled warning rendered by the original handler.");
            } catch (Throwable failure) { fail(failure); }
        };
        add("connect operator", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, WarningClient::connect);
        add("open native Studio", () -> connected() && ticks >= 100 && exists("witness-ready.json"), () -> {
            require(mc().player.hasPermissions(4), "Fixture operator required."); beforeSnapshots = snapshots; command("restartstudio");
        });
        add("enter one warning threshold", WarningClient::newSnapshot, () -> {
            require(!last.denied() && !last.error() && !last.config().enabled && last.config().revision == 0, "Not fresh/inactive.");
            require(last.config().warningMessage.equals(WarningSupport.TEXT) && last.config().warningFallback.equals(WarningSupport.FALLBACK), "Default template changed.");
            plan = WarningSupport.plan(); REPORT.put("plan", plan); signal("plan.json", plan);
            click("Clock & rules"); typePaged("Time zone", "UTC"); typePaged("Warnings before a stop (seconds)", "60");
            click("Schedules"); click("Add schedule");
        });
        add("create native one-off", () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            click("Type: DAILY"); click("Type: WEEKLY"); typePaged("Schedule name", WarningSupport.NAME);
            typePaged("Local time (24-hour HH:mm)", plan.time()); typePaged("One-off date (yyyy-MM-dd)", plan.date());
            typePaged("Reason", WarningSupport.REASON); click("Keep in draft"); click("Scheduler: INACTIVE");
            beforeSnapshots = snapshots; click("Save & apply");
        });
        add("confirm warning setup", WarningClient::newSnapshot, () -> {
            require(!last.error() && !last.denied() && last.message().equals(WarningSupport.SAVED) && last.config().enabled
                    && last.config().revision == 1 && last.config().warningSeconds.equals(List.of(60)) && last.occurrences().size() == 1
                    && last.config().warningMessage.equals(WarningSupport.TEXT) && last.config().warningFallback.equals(WarningSupport.FALLBACK), "Wrong approved warning setup.");
            require(Instant.parse(last.occurrences().getFirst().due()).toEpochMilli() == plan.dueMillis()
                    && plan.warningMillis() - System.currentTimeMillis() > 15_000, "Insufficient lead time before the warning.");
            saved = last; REPORT.put("savedSnapshot", saved); signal("01-approved-result.json", saved);
            click("Clock & rules"); capture("00-native-warning-config.png", "Approved one-off uses the unmodified normal template and one 60-second warning; native rules screen.");
        });
        add("return to live world", WarningClient::settled, () -> click("Close"));
        add("capture operator scheduled warning", () -> connected() && mc().screen == null && announcements == 1 && settled(), () -> {
            assertChat(); capture("01-rendered-warning.png", "Operator receives the actual scheduled 60-second warning once in normal styled chat over the connected world.");
        });
        add("open Studio to cancel", () -> settled() && exists("witness-warning-captured.json") && exists("02-warning-timing-proof.json")
                && System.currentTimeMillis() >= receivedMillis + 3_000, () -> {
            require(plan.dueMillis() - System.currentTimeMillis() > 35_000, "Cancellation safety margin exhausted.");
            beforeSnapshots = snapshots; command("restartstudio");
        });
        add("cancel natively before stop", WarningClient::newSnapshot, () -> {
            require(last.occurrences().size() == 1 && last.occurrences().getFirst().occurrenceId().equals(saved.occurrences().getFirst().occurrenceId()), "Wrong pending cancellation target.");
            click("Next stops"); beforeSnapshots = snapshots; click("Cancel this run");
        });
        add("confirm native cancellation", WarningClient::newSnapshot, () -> {
            require(!last.error() && !last.denied() && last.message().equals(WarningSupport.CANCELLED) && last.occurrences().isEmpty()
                    && WarningSupport.JSON.toJsonTree(last.config()).equals(WarningSupport.JSON.toJsonTree(saved.config())), "Native cancellation failed or changed config.");
            require(WarningSupport.CANCELLED.equals(readField(studio(), "feedback")), "Cancellation footer differs.");
            cancelledMillis = System.currentTimeMillis(); REPORT.put("cancelledSnapshot", last); signal("03-cancel-result.json", last);
        });
        add("capture cancelled occurrence", () -> settled() && exists("03-cancel-proof.json"), () -> {
            capture("02-native-warning-cancelled.png", "Native cancellation after both rendered warnings, with no pending stop and more than 30 seconds remaining before its former deadline.");
        });
        add("observe one message after cancel", () -> settled() && System.currentTimeMillis() >= cancelledMillis + 3_000, () -> {
            signal("operator-final-count.json", Map.of("status", "PASS", "announcements", announcements, "previews", previews,
                    "chat", assertChat(), "utc", Instant.now().toString()));
        });
        add("complete disposable fixture", () -> settled() && exists("server-pass.json") && exists("witness-final-count.json"), () -> {
            require(System.currentTimeMillis() < plan.abortBeforeMillis(), "Verification reached the reserved stop safety window.");
            signal("client-complete.json", Map.of("status", "PASS", "utc", Instant.now().toString()));
            expectDisconnect = true; command("stop");
        });
        add("finish operator", () -> mc().screen instanceof DisconnectedScreen && settled(), () -> finish("One actual scheduled warning rendered, then native cancellation before the stop."));
        write("RUNNING", null);
    }
    private static void connect() {
        mc().options.guiScale().set(2); mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
        mc().options.joinedFirstServer = true; mc().getTutorial().setStep(TutorialSteps.NONE); mc().resizeDisplay();
        ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                new ServerData("Disposable beta.3 warning", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
    }
    private static void witness() throws Exception {
        if (mc().screen instanceof DisconnectedScreen) {
            require(exists("client-complete.json") && witnessComplete, "Unexpected witness disconnect.");
            finish("Regular connected recipient received the normal scheduled warning exactly once."); return;
        }
        if (mc().screen instanceof TitleScreen && mc().getOverlay() == null) { connect(); ticks = 0; return; }
        require(System.nanoTime() - stepStart < 360_000_000_000L, "Witness timeout.");
        if (!connected() || ticks < 100) return;
        if (!witnessReady) {
            require(!mc().player.hasPermissions(2), "Witness must be a regular player."); witnessReady = true;
            signal("witness-ready.json", Map.of("status", "READY", "operator", false));
        }
        if (announcements == 1 && !witnessCaptured && settled()) {
            witnessCaptured = true; assertChat();
            capture("00-rendered-warning.png", "Regular non-operator recipient receives the same scheduled 60-second styled warning once in ordinary world chat.");
        }
        if (witnessCaptured && !witnessComplete && settled() && exists("03-cancel-proof.json") && System.currentTimeMillis() >= receivedMillis + 8_000) {
            witnessComplete = true; capture("01-warning-once-after-cancel.png", "Original chat remains at one warning after native cancellation; same connected regular recipient.");
        }
        if (witnessComplete && captureName == null && !exists("witness-final-count.json")) {
            signal("witness-final-count.json", Map.of("status", "PASS", "announcements", announcements, "previews", previews,
                    "chat", assertChat(), "utc", Instant.now().toString()));
        }
    }
    @SuppressWarnings("unchecked") private static Map<String, Object> assertChat() {
        var all = (List<GuiMessage>)readField(mc().gui.getChat(), "allMessages");
        var messages = all.stream().filter(x -> x.content().getString().startsWith("[Server] Stopping in ")).toList();
        require(messages.size() == 1 && messages.getFirst().content().getString().equals(WarningSupport.EXPECTED_PLAIN), "Actual vanilla chat has missing/duplicate/wrong warning.");
        List<Map<String, Object>> styles = new ArrayList<>();
        messages.getFirst().content().visit((style, text) -> {
            if (!text.isEmpty()) {
                require(style.getClickEvent() == null && style.getHoverEvent() == null && !style.isObfuscated(), "Unsafe chat style.");
                styles.add(Map.of("text", text, "rgb", style.getColor() == null ? -1 : style.getColor().getValue()));
            }
            return Optional.<Void>empty();
        }, Style.EMPTY);
        require(styles.equals(List.of(Map.of("text", "[Server] ", "rgb", 0xffaa00),
                Map.of("text", "Stopping in 1m 0s. ", "rgb", 0xffff55), Map.of("text", WarningSupport.REASON, "rgb", 0xffffff))), "Normal gold/yellow/white styled runs differ.");
        return Map.of("matchingMessages", messages.size(), "plain", messages.getFirst().content().getString(), "styleRuns", styles);
    }
    private static Object readField(Object object, String name) {
        try { var f = object.getClass().getDeclaredField(name); f.setAccessible(true); return f.get(object); }
        catch (ReflectiveOperationException error) { throw new IllegalStateException("Cannot observe " + name, error); }
    }
    private static boolean newSnapshot() { return snapshots > beforeSnapshots && last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(); }
    private static void command(String value) {
        require(List.of("restartstudio", "stop").contains(value), "Unknown fixture command.");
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
        REPORT.put("updatedUtc", Instant.now().toString()); REPORT.put("currentStep", role.equals("witness") ? "observe actual recipient" : step < STEPS.size() ? STEPS.get(step).name() : "complete");
        WarningSupport.write(output().resolve(role + ".json"), REPORT);
    }
    private static void finish(String detail) { try { finished = true; write("PASS", detail); mc().stop(); } catch (Exception failure) { fail(failure); } }
    private static void fail(Throwable failure) {
        failure.printStackTrace(); finished = true;
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
        mc().stop();
    }
}
