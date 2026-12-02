package dev.anya.restartstudio.panel;

import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.restartstudio.client.PrivatePreviewScreen;
import dev.anya.restartstudio.client.ScheduleEditScreen;
import dev.anya.restartstudio.client.StudioScreen;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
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
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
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

/** Connected operator, original framebuffers, native fields/clicks/wheel input only. */
@EventBusSubscriber(modid = "restartstudio_panel", value = Dist.CLIENT)
public final class PanelClient {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), SHOTS = new ArrayList<>(), INPUTS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String captureName, captureScope, baselineName, approved, draftBefore, size = "normal";
    private static boolean captureBaseline, captureBody, initialized, finished, inTick, expectDisconnect;
    private static final boolean REVIEW = Boolean.getBoolean("restartstudio.panelReview");
    private static boolean captureHover;
    private static int step, ticks, snapshots, beforeSnapshots, previews, beforePreviews, announcements;
    private static long stepStart, frames, captureAfter, startedWorldTick;
    private static StudioSnapshot last;
    private static List<String> chatBefore;
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean exists(String name) { return Files.exists(PanelSupport.exchange().resolve(name)); }
    private static boolean settled() { return ticks >= 10 && captureName == null; }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static StudioScreen studio() { return (StudioScreen)mc().screen; }
    private static void require(boolean value, String detail) { PanelSupport.require(value, detail); }
    private static void signal(String name, Object value) {
        try { PanelSupport.write(PanelSupport.exchange().resolve(name), value); }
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
            require(announcements == 0, "Visual-only draft caused a scheduled announcement.");
            Step current = STEPS.get(step);
            require(System.nanoTime() - stepStart < 150_000_000_000L, "Timed out at " + current.name());
            if (current.ready().getAsBoolean()) {
                System.out.println("PANEL_STEP " + step + " " + current.name());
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
            Files.createDirectories(output()); Path path = output().resolve(captureName);
            Map<String, Object> shot = new LinkedHashMap<>();
            shot.put("file", captureName); shot.put("scope", captureScope); shot.put("size", size);
            shot.put("capturedUtc", Instant.now().toString()); shot.put("guiScale", mc().getWindow().getGuiScale());
            shot.put("logicalWidth", mc().getWindow().getGuiScaledWidth()); shot.put("logicalHeight", mc().getWindow().getGuiScaledHeight());
            shot.put("frame", frames); shot.put("worldGameTime", mc().level == null ? -1L : mc().level.getGameTime());
            try (NativeImage pixels = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                pixels.writeToFile(path); // The unmodified original is saved before read-only analysis.
                shot.put("sha256", PanelSupport.hash(path));
                SHOTS.add(shot); // Preserve provenance even when a read-only assertion fails.
                if (captureBaseline) {
                    baselineName = captureName; shot.put("worldBaseline", true);
                } else if (productScreen()) {
                    var layout = PanelVisual.inspect(mc().screen); shot.put("layout", layout);
                    shot.put("outsideWorld", PanelVisual.outsideWorld(pixels, output().resolve(baselineName), layout));
                    if (captureBody) shot.put("behindPanel", PanelVisual.behindPanel(pixels, output().resolve(baselineName), layout));
                    if (REVIEW) {
                        double x = mc().mouseHandler.xpos() * mc().screen.width / mc().getWindow().getScreenWidth();
                        double y = mc().mouseHandler.ypos() * mc().screen.height / mc().getWindow().getScreenHeight();
                        shot.put("nativePointer", Map.of("logicalX", x, "logicalY", y, "intentionalTooltip", captureHover));
                        if (!captureHover) {
                            require(x < layout.panel().x() && y < layout.panel().y(), "Pointer did not leave the panel.");
                            for (var child : mc().screen.children()) require(!child.isMouseOver(x, y), "Native pointer still hovers a control.");
                        }
                    }
                }
            }
            captureName = null; captureHover = false; write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }
    private static boolean productScreen() {
        return mc().screen instanceof StudioScreen || mc().screen instanceof ScheduleEditScreen
                || mc().screen instanceof PrivatePreviewScreen || (mc().screen != null && mc().screen.getClass().getSimpleName().equals("DiscardDraftScreen"));
    }
    private static void initialize() throws Exception {
        REPORT.put("loadedArtifact", PanelSupport.artifact()); REPORT.put("pid", ProcessHandle.current().pid());
        REPORT.put("checks", CHECKS); REPORT.put("screenshots", SHOTS); REPORT.put("nativeInputs", INPUTS);
        REPORT.put("inputMethod", "Actual connected operator; native ChatScreen+Enter, screen mouse clicks, field keyboard events and wheel scrolling. No direct Studio requests or engine mutations.");
        REPORT.put("captureMethod", "Original Minecraft framebuffer after five rendered frames. No image edits, overlays or separate visual demo.");
        REPORT.put("scope", "New beta.3 local translucent panels at 1280x720 GUI scales 2 and 3; world flank/body comparison, native navigation and preview/draft preservation.");
        var oldSnapshot = StudioNetwork.clientSnapshot;
        StudioNetwork.clientSnapshot = value -> { last = value; snapshots++; oldSnapshot.accept(value); };
        var oldAnnouncement = StudioNetwork.clientAnnouncement;
        StudioNetwork.clientAnnouncement = value -> { if (value.preview()) previews++; else announcements++; oldAnnouncement.accept(value); };
        add("connect actual operator", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, () -> {
            mc().options.guiScale().set(REVIEW ? 3 : 2); mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
            mc().options.joinedFirstServer = true; mc().getTutorial().setStep(TutorialSteps.NONE); mc().resizeDisplay();
            ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                    new ServerData("Disposable translucent Studio", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
        });
        for (String command : List.of("tp @s 0.5 -60 -12.5 0 -5", "gamerule doDaylightCycle false", "time set noon", "weather clear")) {
            add("native scene setup: " + command, () -> connected() && mc().screen == null && settled(), () -> command(command));
        }
        if (REVIEW) {
            REPORT.put("scope", "Focused follow-up only: compact native pointer tooltip dismissal and clear schedule/rules/message captures. Prior passing full normal/compact run is reused unchanged.");
            reviewSteps(); write("RUNNING", null); return;
        }
        // Vanilla world brightness/vignette adaptation continues after the scene
        // is loaded. Let it converge before comparing menu pixels; do not disable
        // any menu blur or dim setting to make the product check pass.
        add("normal original world baseline", () -> connected() && mc().screen == null && ticks >= 600 && captureName == null, () -> {
            require(mc().player.hasPermissions(4), "Fixture operator required for native stop.");
            startedWorldTick = mc().level.getGameTime(); capture("normal-00-world.png", "Original connected vanilla scene with Studio closed, before normal-size comparisons.", true, false);
        });
        add("normal native entry point", PanelClient::settled, () -> { beforeSnapshots = snapshots; command("restartstudio"); });
        add("fresh compact local panel", PanelClient::newSnapshot, () -> {
            require(!last.error() && !last.denied() && !last.config().enabled && last.config().revision == 0, "Expected inactive fresh fixture.");
            capture("normal-01-fresh.png", "Fresh inactive Studio in a centered translucent panel; world outside remains unmodified.");
        });
        for (int i = 1; i <= 5; i++) addSchedule(i);
        add("save native inactive schedules", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            click("Clock & rules"); typePaged("Time zone", "UTC"); typePaged("Warnings before a stop (seconds)", "");
            beforeSnapshots = snapshots; click("Save & apply");
        });
        add("confirm approved baseline", PanelClient::newSnapshot, () -> {
            require(!last.error() && !last.config().enabled && last.config().revision == 1 && last.config().schedules.size() == 5
                    && last.message().equals("Saved. Scheduler is inactive."), "Native inactive save changed behavior.");
            approved = PanelSupport.JSON.toJson(last.config()); signal("visual-begin.json", Map.of("startedUtc", Instant.now().toString()));
        });
        add("start read-only visual interval", () -> settled() && exists("visual-server-ready.json"), () -> click("Schedules"));
        sizeSteps("normal", 65, "1m 5s");
        add("switch to compact GUI", () -> mc().screen == null && settled(), () -> {
            size = "compact"; mc().options.guiScale().set(3); mc().resizeDisplay();
            require(mc().getWindow().getGuiScale() == 3 && mc().getWindow().getGuiScaledHeight() == 240, "Expected compact logical height 240.");
        });
        add("compact original world baseline", () -> mc().screen == null && ticks >= 30 && captureName == null,
                () -> capture("compact-00-world.png", "Original same connected scene at GUI scale three with Studio closed.", true, false));
        add("compact native entry point", PanelClient::settled, () -> { beforeSnapshots = snapshots; command("restartstudio"); });
        add("compact approved state", PanelClient::newSnapshot, () -> {
            require(!last.error() && approved.equals(PanelSupport.JSON.toJson(last.config())), "Native reopen lost approved state.");
        });
        sizeSteps("compact", 30, "30s");
        add("finish visual interval", () -> mc().screen == null && settled(), () -> {
            require(previews == 2 && announcements == 0 && mc().level.getGameTime() - startedWorldTick >= 100, "Unexpected effects or stopped world ticks.");
            signal("visual-end.json", Map.of("status", "PASS", "privatePreviews", previews, "announcements", announcements));
        });
        add("normal fixture stop", () -> settled() && exists("visual-server-pass.json"), () -> {
            signal("client-complete.json", Map.of("status", "PASS", "capturedScreens", SHOTS.size())); expectDisconnect = true; command("stop");
        });
        add("original disconnect", () -> mc().screen instanceof DisconnectedScreen && settled(), () -> capture("normal-stop.png", "Normal disconnect after native fixture /stop; lifecycle and exit proved separately."));
        add("finish actual client", PanelClient::settled, () -> {
            try { finished = true; write("PASS", "Both native GUI sizes retain the live world, local readable controls, scrolling and private draft behavior."); mc().stop(); }
            catch (Exception error) { throw new IllegalStateException(error); }
        });
        write("RUNNING", null);
    }
    private static void reviewSteps() {
        size = "compact";
        add("settled compact original world", () -> connected() && mc().screen == null && ticks >= 600 && captureName == null, () -> {
            require(mc().getWindow().getGuiScale() == 3 && mc().getWindow().getGuiScaledHeight() == 240, "Expected compact GUI.");
            capture("compact-review-00-world.png", "Original world baseline for the separate compact pointer follow-up run.", true, false);
        });
        add("native review entry", PanelClient::settled, () -> { beforeSnapshots = snapshots; command("restartstudio"); });
        add("fresh review fixture", PanelClient::newSnapshot, () -> require(!last.config().enabled && last.config().revision == 0, "Fresh inactive fixture required."));
        for (int i = 1; i <= 5; i++) addSchedule(i);
        add("prepare inactive review settings", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            click("Clock & rules"); typePaged("Time zone", "UTC"); typePaged("Warnings before a stop (seconds)", "");
            beforeSnapshots = snapshots; click("Save & apply");
        });
        add("observe review baseline", PanelClient::newSnapshot, () -> {
            require(!last.error() && !last.config().enabled && last.config().revision == 1 && last.config().schedules.size() == 5, "Native fixture preparation failed.");
            signal("visual-begin.json", Map.of("scope", "Compact native pointer follow-up only"));
        });
        add("clear compact schedule view", () -> settled() && exists("visual-server-ready.json"), () -> {
            click("Schedules"); capture("compact-review-01-schedules-clear.png", "Native pointer moved outside the panel; compact schedule controls are unobstructed. This run only supplements the prior green navigation proof.");
        });
        add("clear compact rules view", PanelClient::settled, () -> {
            click("Clock & rules"); reveal("Maximum deferral actions");
            capture("compact-review-02-rules-clear.png", "Native pointer outside all controls: readable compact deferral rules, cancellation control, pagination and footer.");
        });
        add("intentional native message tooltip", PanelClient::settled, () -> {
            click("Messages"); typePaged("Warning message (styled / installed emoji)", "&6Quiet stop in &e{remaining}&6. &7{schedule}");
            type("Example seconds", "30");
            capture("compact-review-03-messages-hover.png", "Intentional native hover over preview schedule: ordinary Minecraft tooltip overlay before pointer dismissal.");
            captureHover = true;
            var selector = mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                    .filter(b -> b.getMessage().getString().startsWith("Preview schedule")).findFirst().orElseThrow();
            movePointer(selector.getX() + selector.getWidth() / 2.0, selector.getY() + 10);
        });
        add("dismiss tooltip with native pointer", PanelClient::settled, () -> {
            require(optionalField("Example seconds").getValue().equals("30"), "Tooltip interaction changed input.");
            capture("compact-review-04-messages-clear.png", "Same message view after real MouseHandler movement outside the panel: tooltip dismissed, countdown field and feedback fully visible; no screenshot edits.");
            check("native-tooltip-dismissal", "Actual MouseHandler.onMove callback moves the pointer outside all controls; next original framebuffer shows the unchanged field and unoverlapped rows.");
        });
        add("discard review-only draft", PanelClient::settled, () -> { click("Close"); click("Discard draft"); });
        add("finish pointer review", () -> mc().screen == null && ticks >= 60 && captureName == null, () -> {
            require(previews == 0 && announcements == 0, "Focused review unexpectedly emitted a preview or announcement.");
            signal("visual-end.json", Map.of("status", "PASS", "scope", "Compact pointer dismissal only"));
        });
        add("normal review fixture stop", () -> settled() && exists("visual-server-pass.json"), () -> {
            signal("client-complete.json", Map.of("status", "PASS", "capturedScreens", SHOTS.size())); expectDisconnect = true; command("stop");
        });
        add("original review disconnect", () -> mc().screen instanceof DisconnectedScreen && settled(), () -> capture("compact-review-05-stop.png", "Normal disposable follow-up disconnect; no scheduled shutdown or host relaunch claim."));
        add("finish review client", PanelClient::settled, () -> {
            try { finished = true; write("PASS", "Compact pointer dismissal and unobstructed controls captured. Prior full normal/compact evidence reused, not rerun."); mc().stop(); }
            catch (Exception error) { throw new IllegalStateException(error); }
        });
    }
    private static void movePointer(double logicalX, double logicalY) {
        double x = logicalX * mc().getWindow().getScreenWidth() / mc().screen.width;
        double y = logicalY * mc().getWindow().getScreenHeight() / mc().screen.height;
        try {
            // Invoke the actual native cursor callback, not fields or product code.
            // A GLFW warp alone did not deliver motion in the earlier Xvfb run.
            var callback = mc().mouseHandler.getClass().getDeclaredMethod("onMove", long.class, double.class, double.class);
            callback.setAccessible(true); callback.invoke(mc().mouseHandler, mc().getWindow().getWindow(), x, y);
            require(Math.abs(mc().mouseHandler.xpos() - x) < .01 && Math.abs(mc().mouseHandler.ypos() - y) < .01,
                    "Native cursor callback did not update the observed pointer.");
            INPUTS.add(Map.of("pointerCallback", "MouseHandler.onMove", "logicalX", logicalX, "logicalY", logicalY));
        } catch (ReflectiveOperationException error) { throw new IllegalStateException(error); }
    }
    private static void addSchedule(int number) {
        add("add schedule " + number, () -> mc().screen instanceof StudioScreen && settled(), () -> {
            if (studio().currentTab() != StudioScreen.Tab.SCHEDULES) click("Schedules"); click("Add schedule");
        });
        add("fill native schedule " + number, () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            click("Type: DAILY"); click("Type: WEEKLY"); typePaged("Schedule name", "Window " + number);
            typePaged("Local time (24-hour HH:mm)", "09:00"); typePaged("One-off date (yyyy-MM-dd)", LocalDate.now(ZoneOffset.UTC).plusDays(1).toString());
            typePaged("Reason", "Hosted visibility check"); PanelVisual.inspect(mc().screen); click("Keep in draft");
        });
    }
    private static void sizeSteps(String prefix, int seconds, String remaining) {
        add(prefix + " schedule list", PanelClient::settled, () -> {
            capture(prefix + "-02-schedules.png", prefix + " GUI: compact native schedule list with readable backing and recognizable world.");
        });
        add(prefix + " native list wheel", PanelClient::settled, () -> {
            int before = studio().currentPage(); scroll(-1); require(studio().currentPage() == before + 1, "List wheel did not reach next page.");
            int after = studio().currentPage(); mc().screen.mouseScrolled(1, 1, 0, -1);
            require(studio().currentPage() == after, "Scrolling outside panel changed its page.");
            capture(prefix + "-03-list-scrolled.png", prefix + " GUI: actual wheel advanced the schedule list; outside-panel scrolling left it unchanged.");
        });
        add(prefix + " clock rules", PanelClient::settled, () -> {
            click("<"); require(studio().currentPage() == 0, "Native previous-page click failed.");
            click("Clock & rules"); PanelVisual.inspect(mc().screen); reveal("Maximum deferral actions");
            capture(prefix + "-04-rules.png", prefix + " GUI: native wheel reaches deferral rules; labels, cancellation control and footer do not overlap.");
        });
        add(prefix + " translucent empty next stops", PanelClient::settled, () -> {
            click("Next stops"); capture(prefix + "-05-world-through-panel.png", prefix + " GUI: live world visible through the lightly tinted panel body, with local text/control backing.", false, true);
        });
        add(prefix + " actual edit entry", PanelClient::settled, () -> { click("Schedules"); clickPrefix("Window 1 ·"); });
        add(prefix + " schedule editor", () -> mc().screen instanceof ScheduleEditScreen && settled(), () -> {
            capture(prefix + "-06-editor.png", prefix + " GUI: actual schedule editor uses the same compact translucent panel.");
        });
        add(prefix + " native paged editor", PanelClient::settled, () -> {
            reveal("One-off date (yyyy-MM-dd)"); PanelVisual.inspect(mc().screen);
            typePaged("Reason", "Private layout draft");
            capture(prefix + "-07-editor-scrolled.png", prefix + " GUI: native wheel reaches later fields and real keyboard input edits only the local draft.");
        });
        add(prefix + " keep edited draft", PanelClient::settled, () -> click("Keep in draft"));
        add(prefix + " native message panel", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            require(studio().hasUnsavedChanges(), "Native Keep in draft lost the draft."); click("Messages");
            typePaged("Warning message (styled / installed emoji)", "&6Quiet stop in &e{remaining}&6. &7{schedule}");
            type("Example seconds", Integer.toString(seconds));
            capture(prefix + "-08-messages.png", prefix + " GUI: message fields, preview selector, example countdown and pagination have separate readable rows.");
        });
        add(prefix + " actual private preview", PanelClient::settled, () -> {
            draftBefore = PanelSupport.JSON.toJson(studio().draftForReview()); chatBefore = liveChat(); beforePreviews = previews; click("Preview");
        });
        add(prefix + " original preview", () -> mc().screen instanceof PrivatePreviewScreen && previews > beforePreviews && settled(), () -> {
            var preview = (PrivatePreviewScreen)mc().screen;
            require(previews == beforePreviews + 1 && preview.resolvedText().contains(remaining) && preview.resolvedText().contains("Window 1"), "Private preview content differs.");
            require(chatBefore.equals(liveChat()), "Private preview wrote to live chat.");
            capture(prefix + "-09-private-preview.png", prefix + " GUI: existing vanilla chat preview over the live world with only a small local header.");
        });
        add(prefix + " native preview return", PanelClient::settled, () -> click("Return to Studio"));
        add(prefix + " local discard dialog", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            require(draftBefore.equals(PanelSupport.JSON.toJson(studio().draftForReview())), "Native preview return lost draft state.");
            click("Close"); capture(prefix + "-10-discard.png", prefix + " GUI: compact discard card leaves the live world visible and preserves approved settings.");
        });
        add(prefix + " keep editing native hit", PanelClient::settled, () -> click("Keep editing"));
        add(prefix + " discard native draft", () -> mc().screen instanceof StudioScreen && settled(), () -> {
            require(studio().hasUnsavedChanges(), "Keep editing lost the draft."); click("Close");
        });
        add(prefix + " confirm discard", PanelClient::settled, () -> {
            click("Discard draft"); require(mc().screen == null, "Native discard did not return to world.");
            check(prefix + "-native-panels", "Native tab, wheel, page button, field edit, private preview and discard controls passed; original framebuffers and geometry checks recorded.");
        });
    }
    private static boolean newSnapshot() { return snapshots > beforeSnapshots && last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(); }
    private static void command(String value) {
        require(List.of("restartstudio", "stop", "tp @s 0.5 -60 -12.5 0 -5", "gamerule doDaylightCycle false", "time set noon", "weather clear").contains(value), "Unknown fixture command.");
        mc().setScreen(new ChatScreen("/" + value)); require(mc().screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0), "Chat did not handle Enter.");
        INPUTS.add(Map.of("command", value, "utc", Instant.now().toString()));
    }
    private static List<Button> buttons(String label) { return mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).filter(b -> b.getMessage().getString().equals(label)).toList(); }
    private static void click(String label) { require(buttons(label).size() == 1, "Ambiguous/missing button: " + label); clickButton(buttons(label).getFirst()); }
    private static void clickPrefix(String prefix) {
        var matches = mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast).filter(b -> b.getMessage().getString().startsWith(prefix)).toList();
        require(matches.size() == 1, "Ambiguous/missing prefix: " + prefix); clickButton(matches.getFirst());
    }
    private static void clickButton(Button button) {
        require(button.active && button.visible, "Unavailable button: " + button.getMessage().getString());
        String label = button.getMessage().getString();
        require(mc().screen.mouseClicked(button.getX() + button.getWidth() / 2.0, button.getY() + button.getHeight() / 2.0, 0), "Native click failed.");
        INPUTS.add(Map.of("button", label, "utc", Instant.now().toString()));
    }
    private static EditBox optionalField(String name) { return mc().screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast).filter(f -> f.getMessage().getString().equals(name)).findFirst().orElse(null); }
    private static void reveal(String name) {
        for (int i = 0; i < 16 && optionalField(name) == null; i++) scroll(-1);
        require(optionalField(name) != null, "Native paging did not reach " + name);
    }
    private static void typePaged(String name, String value) { reveal(name); type(name, value); }
    private static void type(String name, String value) {
        EditBox box = optionalField(name); require(box != null, "Missing field: " + name);
        require(mc().screen.mouseClicked(box.getX() + 3, box.getY() + 8, 0), "Field focus failed.");
        require(mc().screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "Field End failed.");
        for (int i = box.getValue().length(); i > 0; i--) require(mc().screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0), "Field Backspace failed.");
        for (char c : value.toCharArray()) require(mc().screen.charTyped(c, 0), "Field input failed.");
        require(box.getValue().equals(value), "Native field differs."); INPUTS.add(Map.of("field", name, "value", value));
    }
    private static void scroll(int direction) {
        var p = PanelVisual.panel(mc().screen);
        require(mc().screen.mouseScrolled(p.x() + p.width() - 5, p.y() + 70, 0, direction), "Native wheel was not handled.");
        INPUTS.add(Map.of("wheel", direction, "screen", mc().screen.getClass().getSimpleName(), "utc", Instant.now().toString()));
    }
    @SuppressWarnings("unchecked") private static List<String> liveChat() {
        return ((List<GuiMessage>)PanelVisual.field(mc().gui.getChat(), "allMessages")).stream().map(m -> m.content().getString()).toList();
    }
    private static void add(String name, BooleanSupplier ready, Runnable action) { STEPS.add(new Step(name, ready, action)); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail)); }
    private static void capture(String name, String scope) { capture(name, scope, false, false); }
    private static void capture(String name, String scope, boolean baseline, boolean body) {
        require(captureName == null, "Capture pending."); captureName = name; captureScope = scope; captureBaseline = baseline; captureBody = body;
        if (mc().screen != null) {
            if (REVIEW) movePointer(2, 2);
            else GLFW.glfwSetCursorPos(mc().getWindow().getWindow(), 3, 3);
        }
        captureAfter = frames + 5;
    }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("previews", previews); REPORT.put("announcements", announcements);
        REPORT.put("updatedUtc", Instant.now().toString()); REPORT.put("currentStep", step < STEPS.size() ? STEPS.get(step).name() : "complete");
        PanelSupport.write(output().resolve("client.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failure.printStackTrace(); finished = true;
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
        mc().stop();
    }
}
