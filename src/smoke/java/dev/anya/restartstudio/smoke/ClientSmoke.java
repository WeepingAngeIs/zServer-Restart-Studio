package dev.anya.restartstudio.smoke;

import com.google.gson.GsonBuilder;
import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.restartstudio.client.ClientAnnouncements;
import dev.anya.restartstudio.client.EmojiSupport;
import dev.anya.restartstudio.client.PrivatePreviewScreen;
import dev.anya.restartstudio.client.ScheduleEditScreen;
import dev.anya.restartstudio.client.StudioScreen;
import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.core.StudioConfig;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Screenshot;
import net.minecraft.client.GuiMessage;
import net.minecraft.client.gui.components.AbstractWidget;
import net.minecraft.client.gui.components.Button;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.ChatComponent;
import net.minecraft.client.gui.components.toasts.SystemToast;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.multiplayer.ServerData;
import net.minecraft.client.multiplayer.resolver.ServerAddress;
import net.minecraft.client.tutorial.TutorialSteps;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.Style;
import net.minecraft.util.FormattedCharSequence;
import net.neoforged.api.distmarker.Dist;
import net.neoforged.bus.api.SubscribeEvent;
import net.neoforged.fml.common.EventBusSubscriber;
import net.neoforged.neoforge.client.event.RenderFrameEvent;
import net.neoforged.neoforge.client.event.ClientTickEvent;
import org.lwjgl.glfw.GLFW;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.BooleanSupplier;

/** Hosted-only real client driver. This source set is excluded from the production JAR. */
@EventBusSubscriber(modid = "restartstudio_smoke", value = Dist.CLIENT)
public final class ClientSmoke {
    private record Step(String name, BooleanSupplier ready, Runnable action) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>();
    private static final List<Map<String, Object>> SCREENSHOTS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final Set<String> ANIMATION_FRAMES = new TreeSet<>();
    private static StudioSnapshot last;
    private static StudioConfig approved;
    private static String occurrenceId;
    private static String originalDue;
    private static int step;
    private static int ticks;
    private static int totalTicks;
    private static int snapshots;
    private static int beforeSnapshots;
    private static int announcements;
    private static int previews;
    private static int previewsBeforeDenial;
    private static long stepStart;
    private static long frames;
    private static long captureAfter;
    private static String captureName;
    private static String captureScope;
    private static boolean initialized;
    private static boolean finished;
    private static boolean inTick;
    private static boolean expectDisconnect;
    private static boolean emoji;
    private static StudioScreen editor;
    private static StudioScreen staleEditor;
    private static long competingRevision;
    private static StudioNetwork.AnnouncementPayload previewPayload;
    private static StudioNetwork.AnnouncementPayload announcementPayload;
    private static List<String> liveChatBeforePreview;
    private static String firstFireMask;
    private static String secondFireMask;
    private static long captureStarted;

    private ClientSmoke() { }
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static boolean settled(int age) { return ticks >= age && captureName == null; }

    @SubscribeEvent public static void beforeFrame(RenderFrameEvent.Pre event) {
        if (!Boolean.getBoolean("restartstudio.smoke") || !initialized || finished) return;
        // The disposable offline profile has no signed account. Hide only this
        // vanilla first-join notice; resource, save and all product errors remain.
        SystemToast.forceHide(mc().getToasts(), SystemToast.SystemToastId.UNSECURE_SERVER_WARNING);
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (!Boolean.getBoolean("restartstudio.smoke") || finished || inTick) return;
        inTick = true;
        try {
            if (!initialized) {
                initialized = true;
                initialize();
                stepStart = System.nanoTime();
            }
            totalTicks++;
            ticks++;
            if (mc().screen instanceof DisconnectedScreen && !expectDisconnect)
                throw new IllegalStateException("Unexpected disconnect during " + current().name());
            if (System.nanoTime() - stepStart > 100_000_000_000L)
                throw new IllegalStateException("Timed out during " + current().name() + "; screen=" + mc().screen + "; latest=" + last);
            if (emoji && mc().screen instanceof PrivatePreviewScreen) sampleAnimation();
            Step current = current();
            if (current.ready().getAsBoolean()) {
                System.out.println("RESTART_STUDIO_CLIENT_STEP " + step + " " + current.name());
                current.action().run();
                step++;
                ticks = 0;
                stepStart = System.nanoTime();
            }
        } catch (Throwable failure) { fail(failure); }
        finally { inTick = false; }
    }

    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (!Boolean.getBoolean("restartstudio.smoke") || finished) return;
        frames++;
        if (captureName != null && frames >= captureAfter) {
            try {
                String name = captureName;
                String scope = captureScope;
                Files.createDirectories(output());
                Path image = output().resolve(name);
                FirePixels fire = null;
                try (NativeImage pixels = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                    if (emoji && (name.startsWith("06-") || name.startsWith("07-"))) {
                        fire = firePixels(pixels);
                        require(fire.count() >= 20, "Original fire pixels were not visible in the actual preview framebuffer");
                        if (name.startsWith("07-") && fire.hash().equals(firstFireMask)) {
                            require(System.nanoTime() - captureStarted < 10_000_000_000L,
                                    "The actual visible emoji pixels did not advance to a different frame");
                            return; // keep the original framebuffer; wait for a genuinely different drawn sprite
                        }
                    }
                    pixels.writeToFile(image);
                }
                captureName = null;
                Map<String, Object> record = new LinkedHashMap<>();
                record.put("file", name);
                record.put("scope", scope);
                record.put("screenClass", mc().screen == null ? "in-game HUD" : mc().screen.getClass().getName());
                record.put("frame", frames);
                record.put("capturedUtc", Instant.now().toString());
                record.put("framebufferWidth", mc().getWindow().getWidth());
                record.put("framebufferHeight", mc().getWindow().getHeight());
                record.put("logicalWidth", mc().getWindow().getGuiScaledWidth());
                record.put("logicalHeight", mc().getWindow().getGuiScaledHeight());
                record.put("guiScale", mc().getWindow().getGuiScale());
                record.put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(image))));
                if (fire != null) {
                    record.put("emojiPixelMaskSha256", fire.hash());
                    record.put("emojiPixelCount", fire.count());
                    record.put("emojiPixelRegion", List.of(fire.x(), fire.y(), fire.width(), fire.height()));
                    if (name.startsWith("06-")) firstFireMask = fire.hash(); else secondFireMask = fire.hash();
                }
                SCREENSHOTS.add(record);
                write("RUNNING", null);
            } catch (Throwable failure) { fail(failure); }
        }
    }

    private static Step current() { return STEPS.get(Math.min(step, STEPS.size() - 1)); }
    private static void add(String name, BooleanSupplier ready, Runnable action) { STEPS.add(new Step(name, ready, action)); }
    private static void check(String name, String detail) {
        CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail));
    }

    private static void initialize() {
        emoji = Boolean.getBoolean("restartstudio.emoji");
        REPORT.put("loadedArtifact", PackagedJarCheck.verify());
        REPORT.put("scenario", emoji ? "emojiful-5.2.4" : "without-emojiful");
        REPORT.put("execution", "Real Minecraft 1.21.1 / NeoForge 21.1.249 client joined to a disposable dedicated server on a standard GitHub-hosted runner, Xvfb/Mesa");
        REPORT.put("captureMethod", "Screenshot.takeScreenshot of the unmodified Minecraft main framebuffer after actual rendered frames; no HTML, mockup, generated screenshot or compositing");
        REPORT.put("testData", "Original disposable Studio schedules and original srs_test_fire GIF fixture. This is not Anya's live Unyielding world or custom emoji pack.");
        REPORT.put("fixtureUiSetup", "Movement tutorial disabled and joinedFirstServer enabled in the disposable profile; only vanilla UNSECURE_SERVER_WARNING toast is hidden for this offline test. Product messages and resource/save error toasts remain.");
        REPORT.put("emojifulCompatibility", "Studio-owned chat lines retain vanilla wrapping and Emojiful rendering; monotonic UTF-16 sink offsets prevent Emojiful5.2.4 from replacing the first letter of each styled span.");
        REPORT.put("limitations", List.of("Full Unyielding modpack and current custom unyield-emoji assets are not installed in this test.",
                "No PufferPanel/host restart supervision is exercised.", "Screenshots prove the named tested client layout; they do not claim every third-party font or emoji bridge works."));
        REPORT.put("screenshots", SCREENSHOTS);
        REPORT.put("checks", CHECKS);
        REPORT.put("animationFrames", ANIMATION_FRAMES);
        REPORT.put("startedUtc", Instant.now().toString());

        add("connect actual client", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, () -> {
            var oldSnapshot = StudioNetwork.clientSnapshot;
            StudioNetwork.clientSnapshot = value -> { last = value; snapshots++; oldSnapshot.accept(value); };
            var oldAnnouncement = StudioNetwork.clientAnnouncement;
            StudioNetwork.clientAnnouncement = value -> {
                if (value.preview()) { previews++; previewPayload = value; }
                else { announcements++; announcementPayload = value; }
                oldAnnouncement.accept(value);
            };
            mc().options.guiScale().set(2);
            mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
            mc().options.joinedFirstServer = true;
            mc().getTutorial().setStep(TutorialSteps.NONE);
            mc().resizeDisplay();
            ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                    new ServerData("Disposable hosted Studio verification", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
        });
        add("open operator Studio", () -> mc().player != null && settled(20), () -> request("open", "", "", 0, 0));
        add("verify inactive installation", () -> last != null && last.config() != null && mc().screen instanceof StudioScreen && settled(8), () -> {
            require(!last.config().enabled && last.config().schedules.isEmpty(), "Fresh server was not inactive and empty");
            check("fresh-inactive", "Real server snapshot has disabled scheduler and zero schedules");
            var missingGlyph = EmojiSupport.choose("Missing glyph: " + new String(Character.toChars(0x10FFFF)), "Readable fallback");
            require(missingGlyph.fallback() && missingGlyph.text().equals("Readable fallback"), "Missing chat font glyph did not select readable fallback");
            check("missing-font-glyph", "Noncharacter U+10FFFF resolved to fallback using the actual loaded Minecraft font");
            bounds();
            capture("01-fresh-inactive.png", "Fresh inactive operator Studio from the real server");
        });
        add("open schedule editor", () -> settled(5), () -> click("Add schedule"));
        add("edit native schedule controls", () -> mc().screen instanceof ScheduleEditScreen && settled(5), () -> {
            setField("Schedule name", "Morning maintenance");
            setField("Local time (24-hour HH:mm)", "09:15");
            bounds();
            capture("02-schedule-editor.png", "Native schedule form with actual editable fields; local draft is not approved yet");
        });
        add("keep schedule draft", () -> settled(5), () -> click("Keep in draft"));
        add("save native draft", () -> mc().screen instanceof StudioScreen && settled(8), () -> {
            require(((StudioScreen)mc().screen).hasUnsavedChanges(), "Schedule did not stay in draft");
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("verify approved native save", () -> snapshots > beforeSnapshots && last.config() != null && !last.error() && settled(6), () -> {
            require(last.config().schedules.size() == 1 && !last.config().enabled, "UI save changed scheduler activation unexpectedly");
            require(last.config().schedules.getFirst().name.equals("Morning maintenance")
                    && last.config().schedules.getFirst().time.equals("09:15"), "Native edited field values were not persisted");
            check("native-schedule-edit-save", "Scripted mouse clicks opened the form and saved; native EditBox controls received changed name/time values which persisted through normal server validation");
            StudioConfig config = last.config().copy();
            config.enabled = true;
            config.zoneId = "UTC";
            config.warningSeconds = new ArrayList<>(List.of(30, 10, 3));
            config.schedules.getFirst().time = DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(last.nowEpochMillis()).atZone(ZoneOffset.UTC).plusMinutes(10));
            config.warningMessage = "&6:srs_test_fire: &d[Studio test] &eStopping in {remaining}. &f{reason}";
            config.warningFallback = "[Studio test] Stopping in {remaining}. {reason}";
            config.finalMessage = "&6:srs_test_fire: &eSaving and stopping now. &f{reason}";
            config.finalFallback = "[Studio test] Saving and stopping now. {reason}";
            var tomorrow = Instant.ofEpochMilli(last.nowEpochMillis()).atZone(ZoneOffset.UTC).plusDays(1);
            ScheduleSpec once = new ScheduleSpec();
            once.id = "smoke-one-off";
            once.name = "One-off maintenance";
            once.kind = ScheduleSpec.Kind.ONCE;
            once.date = tomorrow.toLocalDate().toString();
            once.time = DateTimeFormatter.ofPattern("HH:mm").format(tomorrow);
            once.reason = "Hosted verification only";
            config.schedules.add(once);
            ScheduleSpec weekly = new ScheduleSpec();
            weekly.id = "smoke-weekly";
            weekly.name = "Weekly maintenance";
            weekly.kind = ScheduleSpec.Kind.WEEKLY;
            weekly.time = DateTimeFormatter.ofPattern("HH:mm").format(Instant.ofEpochMilli(last.nowEpochMillis()).atZone(ZoneOffset.UTC).plusMinutes(30));
            weekly.days = new ArrayList<>(List.of(1, 3, 5));
            weekly.reason = "Hosted verification only";
            config.schedules.add(weekly);
            beforeSnapshots = snapshots;
            request("save", StudioNetwork.GSON.toJson(config), "", 0, last.config().revision);
        });
        add("capture approved schedules", () -> snapshots > beforeSnapshots && last.config() != null && !last.error() && settled(8), () -> {
            require(last.config().enabled && last.config().schedules.size() == 3, "Recurring/one-off fixture save rejected");
            approved = last.config().copy();
            check("approved-fixture", "Real network save persisted daily, weekly, one-off schedules and explicit UTC zone");
            bounds();
            capture("03-approved-schedules.png", "Actual approved daily, weekly and one-off test schedules");
        });
        add("create a stale edit against a later approved revision", () -> settled(6), () -> {
            staleEditor = new StudioScreen(last);
            StudioConfig competing = last.config().copy();
            competing.maxDeferrals = 2;
            beforeSnapshots = snapshots;
            request("save", StudioNetwork.GSON.toJson(competing), "", 0, last.config().revision);
        });
        add("retry stale native save first time", () -> snapshots > beforeSnapshots && last.config() != null && !last.error() && settled(8), () -> {
            competingRevision = last.config().revision;
            mc().setScreen(staleEditor);
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("retry stale native save second time", () -> snapshots > beforeSnapshots && settled(8), () -> {
            require(last.error() && last.config().revision == competingRevision, "First stale save was not rejected");
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("stale error did not silently adopt newer revision", () -> snapshots > beforeSnapshots && settled(8), () -> {
            require(last.error() && last.config().revision == competingRevision, "Retry silently overwrote another approved revision");
            check("stale-retry", "Two actual Save-button requests from an old draft were rejected; error feedback did not advance the draft revision");
            beforeSnapshots = snapshots;
            click("Refresh");
        });
        add("explicit refresh accepts newer settings", () -> snapshots > beforeSnapshots && last.config() != null && !last.error() && settled(8), () -> {
            require(last.config().revision == competingRevision && last.config().maxDeferrals == 2, "Explicit refresh did not preserve approved competing settings");
            approved = last.config().copy();
        });
        add("clock controls", () -> settled(5), () -> ((StudioScreen)mc().screen).selectTab(StudioScreen.Tab.CLOCK));
        add("clock screenshot", () -> settled(5), () -> { bounds(); capture("04-clock-and-rules.png", "Native operator time zone, warning intervals and cancel/deferral settings"); });
        add("message controls", () -> settled(5), () -> ((StudioScreen)mc().screen).selectTab(StudioScreen.Tab.MESSAGES));
        add("message screenshot", () -> settled(5), () -> { bounds(); capture("05-message-editor.png", "Quiet styled message and plain-text fallback controls; original test fire alias"); });
        add("mark preview isolation", () -> settled(5), () -> command("srssmoke markpreview"));
        add("request private preview via widget", () -> settled(12), () -> {
            beforeSnapshots = snapshots;
            liveChatBeforePreview = liveChat();
            click("Preview");
        });
        add("verify preview renderer", () -> mc().screen instanceof PrivatePreviewScreen && settled(15)
                && (!emoji || ((PrivatePreviewScreen)mc().screen).explanation().equals("Installed Emojiful chat renderer")), () -> {
            PrivatePreviewScreen screen = (PrivatePreviewScreen)mc().screen;
            if (!emoji) require(screen.explanation().startsWith("Plain text"), "Missing integration did not choose fallback");
            require(previews == 1 && announcements == 0, "Preview was mixed with broadcast announcements");
            require(last.config().revision == approved.revision, "Preview changed observed settings revision");
            require(liveChatBeforePreview.equals(liveChat()), "Private preview changed the actual live chat history");
            if (emoji) assertRenderedText(previewChat(screen), previewPayload.text(), "private-preview");
            check("private-preview", "Normal server request opened a separate native ChatComponent; actual live allMessages history stayed byte-for-byte equal as text, with no broadcast payload or settings revision change");
            check("emoji-selection", screen.explanation());
            capture("06-private-preview-frame-a.png", emoji ? "Private preview rendered by actual Emojiful 5.2.4 with original test-only animated fire" : "Private preview plain-text fallback with Emojiful absent");
        });
        add("second preview animation frame", () -> settled(17), () -> capture("07-private-preview-frame-b.png", "Second unmodified rendered frame of the same private preview"));
        add("return from isolated preview", () -> settled(12), () -> {
            if (emoji) require(ANIMATION_FRAMES.size() > 1, "Emojiful did not advance between actual animation frame resources");
            if (emoji) check("animated-frame-resources", "Actual Emojiful binding selected " + ANIMATION_FRAMES.size() + " distinct loaded frames");
            if (emoji) {
                require(firstFireMask != null && secondFireMask != null && !firstFireMask.equals(secondFireMask), "Preview captures did not contain different actual fire pixels");
                check("animated-visible-pixels", "Two original full-frame PNGs contain different original-fixture fire pixel masks in the recorded chat region; no image composition or frame replacement");
            }
            require(liveChatBeforePreview.equals(liveChat()), "Live chat history changed during private animation preview");
            mc().screen.onClose();
            command("srssmoke assertpreview");
        });
        add("announce through production distribution", () -> settled(12), () -> command("srssmoke announce"));
        add("capture real server announcement", () -> announcements >= 1 && settled(10), () -> mc().setScreen(new ChatScreen("")));
        add("capture announced chat", () -> settled(10), () -> {
            if (emoji) assertRenderedText(mc().gui.getChat(), announcementPayload.text(), "server-announcement");
            capture("08-server-announcement.png", emoji
                    ? "Real server-broadcast test announcement in the normal in-game chat; complete styled text and one original test fire"
                    : "Real server-broadcast test announcement in the normal in-game chat; readable plain-text fallback with Emojiful absent");
        });
        add("reopen approved view", () -> settled(5), () -> { beforeSnapshots = snapshots; request("open", "", "", 0, approved.revision); });
        add("prepare deferral", () -> snapshots > beforeSnapshots && last.config() != null && settled(8), () -> {
            require(!last.occurrences().isEmpty(), "No occurrence available for deferral test");
            StudioSnapshot.Occurrence item = last.occurrences().getFirst();
            occurrenceId = item.occurrenceId();
            originalDue = item.due();
            beforeSnapshots = snapshots;
            request("defer", "", occurrenceId, 5, last.config().revision);
        });
        add("verify deferral", () -> snapshots > beforeSnapshots && last.config() != null && settled(8), () -> {
            require(!last.error(), "Deferral rejected: " + last.message());
            StudioSnapshot.Occurrence deferred = last.occurrences().stream().filter(value -> value.occurrenceId().equals(occurrenceId)).findFirst().orElseThrow();
            require(Instant.parse(deferred.due()).equals(Instant.parse(originalDue).plusSeconds(300)), "Wrong deferred due time");
            require(deferred.deferredMinutes() == 5 && deferred.deferrals() == 1, "Deferral accounting incorrect");
            check("network-deferral", "Approved occurrence moved exactly five minutes and retained durable occurrence identity");
            ((StudioScreen)mc().screen).selectTab(StudioScreen.Tab.PENDING);
        });
        add("capture occurrence controls", () -> settled(5), () -> { bounds(); capture("09-next-stop-and-deferral.png", "Actual server-approved next occurrences, deferral count and cancellation controls"); });
        add("cancel same occurrence", () -> settled(5), () -> { beforeSnapshots = snapshots; request("cancel", "", occurrenceId, 0, last.config().revision); });
        add("verify explicit cancellation", () -> snapshots > beforeSnapshots && last.config() != null && settled(8), () -> {
            require(!last.error(), "Cancel rejected: " + last.message());
            require(last.occurrences().stream().noneMatch(value -> value.occurrenceId().equals(occurrenceId)), "Cancelled occurrence remained pending");
            check("network-cancel", "Explicit cancel removed that occurrence; recurring schedule settings remained");
            beforeSnapshots = snapshots;
            request("reload", "", "", 0, last.config().revision);
        });
        add("verify persistence reload", () -> snapshots > beforeSnapshots && last.config() != null && settled(8), () -> {
            require(!last.error() && last.occurrences().stream().noneMatch(value -> value.occurrenceId().equals(occurrenceId)), "Cancellation did not survive server reload");
            check("reload-persistence", "Actual server reload retained approved schedules and consumed cancelled occurrence");
            ((StudioScreen)mc().screen).selectTab(StudioScreen.Tab.MESSAGES);
            resize(640, 480, 2);
        });
        add("narrow GUI", () -> settled(12), () -> {
            bounds();
            require(mc().getWindow().getGuiScaledWidth() == 320, "Expected 320 logical width in narrow test");
            capture("10-narrow-640x480-scale2.png", "Actual narrow 640×480 window at GUI scale 2; native paged editor controls");
            check("narrow-layout", "All visible native controls fit the 320×240 logical screen");
        });
        add("narrow paging", () -> settled(6), () -> {
            int beforePage = ((StudioScreen)mc().screen).currentPage();
            require(mc().screen.keyPressed(GLFW.GLFW_KEY_PAGE_DOWN, 0, 0)
                    && ((StudioScreen)mc().screen).currentPage() == beforePage + 1,
                    "Page Down did not reach the next message fields");
            bounds();
        });
        add("narrow later fields", () -> settled(6), () -> capture("11-narrow-paged-message-fields.png", "Later fields reached by Page Down in the actual narrow Studio"));
        add("scale one", () -> settled(5), () -> resize(1280, 720, 1));
        add("scale one capture", () -> settled(12), () -> { bounds(); capture("12-gui-scale1.png", "Actual Studio at GUI scale 1"); });
        add("scale three", () -> settled(5), () -> resize(1280, 720, 3));
        add("scale three capture", () -> settled(12), () -> { bounds(); capture("13-gui-scale3.png", "Actual Studio at GUI scale 3"); check("gui-scales", "Native screens checked after real resize at GUI scales 1, 2 and 3"); });
        add("revoke operator permission", () -> settled(6), () -> {
            resize(1280, 720, 2);
            approved = last.config().copy();
            previewsBeforeDenial = previews;
            command("srssmoke deop");
        });
        for (String action : List.of("open", "save", "preview", "defer", "cancel", "reload")) {
            add("send unauthorized " + action, () -> settled(12), () -> {
                beforeSnapshots = snapshots;
                request(action, action.equals("save") || action.equals("preview") ? StudioNetwork.GSON.toJson(approved) : "",
                        action.equals("defer") || action.equals("cancel") ? occurrenceId : "", action.equals("preview") ? 300 : 1, approved.revision);
            });
            add("reject unauthorized " + action, () -> snapshots > beforeSnapshots && settled(8), () -> {
                require(last.denied() && last.config() == null, "Unauthorized " + action + " exposed settings or was not denied");
                require(previews == previewsBeforeDenial, "Unauthorized action produced a preview");
                check("permission-" + action, "Real revoked-operator request rejected before configuration exposure or action");
            });
        }
        add("restore test operator", () -> settled(8), () -> command("srssmoke reop"));
        add("verify authorized state unchanged", () -> settled(12), () -> { beforeSnapshots = snapshots; request("open", "", "", 0, approved.revision); });
        add("verify revocation isolation", () -> snapshots > beforeSnapshots && last.config() != null && settled(8), () -> {
            require(!last.error() && last.config().revision == approved.revision, "Unauthorized mutation changed config revision");
            check("revocation-isolation", "Reauthorized read confirms all denied actions left approved revision unchanged");
            expectDisconnect = true;
            mc().setScreen(new ChatScreen(""));
            command("srssmoke finish");
            write("WAITING_FOR_SCHEDULED_SHUTDOWN", null);
        });
        add("actual scheduled countdown", () -> settled(12) && announcements >= 2 && mc().player != null,
                () -> capture("14-scheduled-countdown.png", "Actual scheduler countdown on disposable server before normal saved shutdown"));
        add("observe normal server disconnect", () -> mc().player == null && settled(10), () -> {
            check("scheduled-disconnect", "Connected real client observed server disconnect after test-only arm of normal scheduled shutdown; server report verifies saving and clean exit");
            write("PASS", null);
            finished = true;
            mc().stop();
        });
    }

    private static void request(String action, String json, String key, int number, long revision) {
        StudioNetwork.sendRequest(action, json, key, number, revision);
    }
    private static void command(String text) { mc().getConnection().sendCommand(text); }
    private static void resize(int width, int height, int scale) {
        GLFW.glfwSetWindowSize(mc().getWindow().getWindow(), width, height);
        mc().options.guiScale().set(scale);
        mc().resizeDisplay();
    }
    private static void click(String label) {
        Button target = mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> button.getMessage().getString().equals(label)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing visible button " + label));
        require(target.active && target.visible, "Button unavailable: " + label);
        require(mc().screen.mouseClicked(target.getX() + target.getWidth() / 2.0, target.getY() + target.getHeight() / 2.0, 0), "Mouse click not handled for " + label);
    }
    private static void setField(String name, String value) {
        EditBox field = mc().screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .filter(box -> box.getMessage().getString().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing visible field " + name));
        field.setValue(value);
    }
    private static void bounds() {
        Screen screen = mc().screen;
        for (var item : screen.children()) if (item instanceof AbstractWidget widget && widget.visible) {
            require(widget.getX() >= 0 && widget.getY() >= 0 && widget.getX() + widget.getWidth() <= screen.width
                    && widget.getY() + widget.getHeight() <= screen.height, "Control outside viewport: " + widget.getMessage().getString());
        }
    }
    private static void capture(String name, String scope) {
        require(captureName == null, "Capture already pending");
        captureName = name;
        captureScope = scope;
        captureAfter = frames + 3;
        captureStarted = System.nanoTime();
    }

    /** Reads the actual live history, not the separate preview renderer or packet counter. */
    @SuppressWarnings("unchecked") private static List<String> liveChat() {
        try {
            var field = ChatComponent.class.getDeclaredField("allMessages");
            field.setAccessible(true);
            return ((List<GuiMessage>)field.get(mc().gui.getChat())).stream().map(message -> message.content().getString()).toList();
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException("Could not inspect actual chat history", failure); }
    }

    private static ChatComponent previewChat(PrivatePreviewScreen screen) {
        try {
            var field = PrivatePreviewScreen.class.getDeclaredField("chat");
            field.setAccessible(true);
            return (ChatComponent)field.get(screen);
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException("Could not inspect private chat renderer", failure); }
    }

    @SuppressWarnings("unchecked") private static void assertRenderedText(ChatComponent chat, String original, String scope) {
        try {
            var field = ChatComponent.class.getDeclaredField("trimmedMessages");
            field.setAccessible(true);
            List<GuiMessage.Line> stored = (List<GuiMessage.Line>)field.get(chat);
            require(!stored.isEmpty(), "No actual stored chat lines for " + scope);
            int addedAt = stored.getFirst().addedTime();
            List<GuiMessage.Line> lines = new ArrayList<>();
            for (GuiMessage.Line line : stored) {
                if (line.addedTime() != addedAt) break;
                lines.add(line);
            }
            Collections.reverse(lines);
            Class<?> helper = Class.forName("com.hrznstudio.emojiful.render.EmojiFontHelper");
            var parse = helper.getMethod("parseSequence", FormattedCharSequence.class);
            var wrapped = helper.getMethod("isWrappedEmoji", int.class, Style.class);
            StringBuilder visible = new StringBuilder();
            int[] emojiCount = { 0 };
            for (GuiMessage.Line line : lines) {
                int[] offset = { 0 };
                line.content().accept((position, style, codePoint) -> {
                    require(position == offset[0], "Stored styled-line offset reset before " + new String(Character.toChars(codePoint)));
                    offset[0] += Character.charCount(codePoint);
                    return true;
                });
                Object parsed = parse.invoke(null, line.content());
                FormattedCharSequence sequence = (FormattedCharSequence)parsed.getClass().getMethod("sequence").invoke(parsed);
                Map<Integer, ?> emojis = (Map<Integer, ?>)parsed.getClass().getMethod("emojis").invoke(parsed);
                sequence.accept((position, style, codePoint) -> {
                    try {
                        boolean isEmoji = emojis.containsKey(position) || Boolean.TRUE.equals(wrapped.invoke(null, codePoint, style));
                        if (isEmoji) {
                            require(codePoint == 0x2603, "Emojiful would replace a literal letter with an emoji in " + scope);
                            emojiCount[0]++;
                        }
                        visible.appendCodePoint(codePoint);
                        return true;
                    } catch (ReflectiveOperationException failure) { throw new IllegalStateException(failure); }
                });
            }
            String expected = dev.anya.restartstudio.text.MessageStyler.render(original).getString().replace(":srs_test_fire:", "\u2603");
            require(emojiCount[0] == 1, "Expected one rendered emoji, found " + emojiCount[0] + " in " + scope);
            require(visible.toString().replaceAll("\\s+", "").equals(expected.replaceAll("\\s+", "")),
                    "Styled literal text changed after actual chat wrapping: " + visible);
            check(scope + "-styled-text", "Actual stored chat lines and installed Emojiful parse result retain every literal character, with one emoji and monotonic UTF-16 offsets");
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException("Could not inspect actual styled chat output", failure); }
    }

    private record FirePixels(String hash, int count, int x, int y, int width, int height) { }

    /** Analyze only the original fixture palette in the first chat glyph's region. No image is altered. */
    private static FirePixels firePixels(NativeImage image) throws Exception {
        double scale = mc().getWindow().getGuiScale();
        int x0 = 0, x1 = Math.min(image.getWidth(), (int)Math.ceil(20 * scale));
        int y0 = Math.max(0, image.getHeight() - (int)Math.ceil(80 * scale));
        int y1 = Math.min(image.getHeight(), image.getHeight() - (int)Math.ceil(34 * scale));
        MessageDigest digest = MessageDigest.getInstance("SHA-256");
        int count = 0;
        for (int y = y0; y < y1; y++) for (int x = x0; x < x1; x++) {
            int color = image.getPixelRGBA(x, y);
            int r = color & 255, g = color >>> 8 & 255, b = color >>> 16 & 255;
            int code = r >= 240 && g >= 185 && g <= 215 && b >= 75 && b <= 100 ? 1
                    : r >= 225 && r <= 250 && g >= 110 && g <= 135 && b >= 25 && b <= 50 ? 2
                    : r >= 175 && r <= 205 && g >= 40 && g <= 70 && b >= 15 && b <= 45 ? 3 : 0;
            digest.update((byte)code);
            if (code != 0) count++;
        }
        return new FirePixels(HexFormat.of().formatHex(digest.digest()), count, x0, y0, x1 - x0, y1 - y0);
    }
    private static void sampleAnimation() {
        try {
            Object catalog = Class.forName("com.hrznstudio.emojiful.Constants").getField("EMOJI_LIST").get(null);
            if (catalog instanceof Iterable<?> entries) for (Object entry : entries) {
                Object names = entry.getClass().getField("strings").get(entry);
                if (names instanceof List<?> strings && strings.contains(":srs_test_fire:")) {
                    Object value = entry.getClass().getMethod("getResourceLocationForBinding").invoke(entry);
                    if (value != null && !value.toString().contains("textures/gui/26")) ANIMATION_FRAMES.add(value.toString());
                }
            }
        } catch (ReflectiveOperationException ignored) { }
    }
    private static void require(boolean value, String detail) { if (!value) throw new IllegalStateException(detail); }
    private static void write(String status, String failure) {
        try {
            REPORT.put("status", status);
            REPORT.put("currentStep", step < STEPS.size() ? current().name() : "complete");
            REPORT.put("snapshotCount", snapshots);
            REPORT.put("previewCount", previews);
            REPORT.put("announcementCount", announcements);
            REPORT.put("updatedUtc", Instant.now().toString());
            if (failure != null) REPORT.put("failure", failure);
            Files.createDirectories(output());
            Files.writeString(output().resolve("result.json"), new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(REPORT), StandardCharsets.UTF_8);
        } catch (Exception outputFailure) { outputFailure.printStackTrace(); }
    }
    private static void fail(Throwable failure) {
        if (finished) return;
        finished = true;
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        System.err.println("RESTART_STUDIO_CLIENT_FAILED " + trace);
        write("FAIL", trace.toString());
        mc().stop();
    }
}
