package dev.anya.restartstudio.compat;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.mojang.blaze3d.platform.NativeImage;
import dev.anya.restartstudio.client.ScheduleEditScreen;
import dev.anya.restartstudio.client.StudioScreen;
import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.core.StudioConfig;
import dev.anya.restartstudio.net.StudioNetwork;
import dev.anya.restartstudio.net.StudioSnapshot;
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

import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardCopyOption;
import java.security.MessageDigest;
import java.time.Instant;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BooleanSupplier;

/**
 * Hosted-only driver for the remaining command/UI/persistence and coexistence gates.
 * It uses the frozen production JAR. Commands go through ChatScreen and Enter;
 * settings and deferral actions go through native widgets, never sendRequest.
 */
@EventBusSubscriber(modid = "restartstudio_compat", value = Dist.CLIENT)
public final class CompatClient {
    private static final Gson GSON = new GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create();
    private static final String INITIAL_NAME = "Hosted persisted deferral";
    private static final String INITIAL_REASON = "Command and native Studio persistence gate";
    private static final String COEXISTENCE_NAME = "Hosted coexistence gate";
    private static final String COEXISTENCE_REASON = "Disposable coexistence guard verification";
    private static final String RELOAD_ACK = "Studio reloaded; expired occurrences will not run.";

    private record Step(String name, BooleanSupplier ready, Runnable action, long timeoutMillis) { }
    private record SavedState(StudioConfig config, StudioSnapshot.Occurrence occurrence,
                              int warningAnnouncements, String recordedUtc) { }
    private static final List<Step> STEPS = new ArrayList<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>();
    private static final List<Map<String, Object>> SCREENSHOTS = new ArrayList<>();
    private static final List<Map<String, Object>> COMMANDS = new ArrayList<>();
    private static final List<Map<String, Object>> INPUTS = new ArrayList<>();
    private static final List<Map<String, Object>> SNAPSHOTS = new ArrayList<>();
    private static final List<Map<String, Object>> ANNOUNCEMENTS = new ArrayList<>();
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static String phase;
    private static int step;
    private static int ticks;
    private static int snapshots;
    private static int beforeSnapshots;
    private static int announcements;
    private static int previews;
    private static int reloadAcksBefore;
    private static long stepStarted;
    private static long observeStarted;
    private static long frames;
    private static long captureAfter;
    private static String captureName;
    private static String captureScope;
    private static boolean initialized;
    private static boolean finished;
    private static boolean inTick;
    private static boolean expectDisconnect;
    private static StudioSnapshot last;
    private static SavedState baseline;
    private static SavedState seed;
    private static StudioSnapshot.Occurrence originalOccurrence;
    private static Instant enteredDue;
    private static StudioConfig disabledConfig;

    private CompatClient() { }
    private static Minecraft mc() { return Minecraft.getInstance(); }
    private static Path output() { return mc().gameDirectory.toPath().resolve("evidence"); }
    private static Path exchange() {
        String value = System.getProperty("restartstudio.compatExchange");
        require(value != null && !value.isBlank(), "Missing hosted compatibility exchange path");
        Path path = Path.of(value);
        require(path.isAbsolute(), "Compatibility exchange path must be absolute");
        return path;
    }
    private static boolean connected() { return mc().player != null && mc().getConnection() != null; }
    private static boolean settled(int minimumTicks) { return ticks >= minimumTicks && captureName == null; }
    private static boolean observedForSeconds(long seconds) {
        return System.nanoTime() - observeStarted >= seconds * 1_000_000_000L;
    }
    private static boolean newStudioSnapshot() {
        return snapshots > beforeSnapshots && last != null && last.config() != null
                && mc().screen instanceof StudioScreen && settled(5);
    }

    @SubscribeEvent public static void beforeFrame(RenderFrameEvent.Pre event) {
        if (!initialized || finished) return;
        // Only disposable-profile onboarding is suppressed, not product/resource errors.
        SystemToast.forceHide(mc().getToasts(), SystemToast.SystemToastId.UNSECURE_SERVER_WARNING);
    }

    @SubscribeEvent public static void tick(ClientTickEvent.Post event) {
        if (finished || inTick) return;
        inTick = true;
        try {
            if (!initialized) {
                initialized = true;
                initialize();
                stepStarted = System.nanoTime();
            }
            ticks++;
            require(previews == 0, "The focused compatibility workflow unexpectedly received a preview");
            if (mc().screen instanceof DisconnectedScreen && !expectDisconnect)
                throw new IllegalStateException("Unexpected disconnect during " + current().name());
            Step next = current();
            require(System.nanoTime() - stepStarted < next.timeoutMillis() * 1_000_000L,
                    "Timed out during " + next.name() + "; screen=" + mc().screen + "; latest=" + last);
            if (next.ready().getAsBoolean()) {
                System.out.println("RESTART_STUDIO_COMPAT_CLIENT_STEP " + phase + " " + step + " " + next.name());
                next.action().run();
                step++;
                ticks = 0;
                stepStarted = System.nanoTime();
            }
        } catch (Throwable failure) { fail(failure); }
        finally { inTick = false; }
    }

    @SubscribeEvent public static void frame(RenderFrameEvent.Post event) {
        if (!initialized || finished) return;
        frames++;
        if (captureName == null || frames < captureAfter) return;
        try {
            Files.createDirectories(output());
            Path path = output().resolve(captureName);
            try (NativeImage original = Screenshot.takeScreenshot(mc().getMainRenderTarget())) {
                original.writeToFile(path);
            }
            Map<String, Object> record = new LinkedHashMap<>();
            record.put("file", captureName);
            record.put("scope", captureScope);
            record.put("phase", phase);
            record.put("screenClass", mc().screen == null ? "in-game HUD" : mc().screen.getClass().getName());
            record.put("capturedUtc", Instant.now().toString());
            record.put("frame", frames);
            record.put("framebufferWidth", mc().getWindow().getWidth());
            record.put("framebufferHeight", mc().getWindow().getHeight());
            record.put("logicalWidth", mc().getWindow().getGuiScaledWidth());
            record.put("logicalHeight", mc().getWindow().getGuiScaledHeight());
            record.put("guiScale", mc().getWindow().getGuiScale());
            record.put("sha256", HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(Files.readAllBytes(path))));
            record.put("testedProduction", CompatSupport.production());
            SCREENSHOTS.add(record);
            captureName = null;
            write("RUNNING", null);
        } catch (Throwable failure) { fail(failure); }
    }

    private static void initialize() {
        require("true".equals(System.getenv("GITHUB_ACTIONS")), "Compatibility driver is restricted to the disposable hosted workflow");
        phase = System.getProperty("restartstudio.compatPhase", "");
        require(List.of("initial", "rejoin", "coexistence").contains(phase), "Unknown compatibility phase: " + phase);
        exchange();
        REPORT.put("phase", phase);
        REPORT.put("loadedArtifact", CompatSupport.verifyArtifact());
        REPORT.put("production", CompatSupport.production());
        REPORT.put("harnessCommit", String.valueOf(System.getenv("GITHUB_SHA")));
        REPORT.put("startedUtc", Instant.now().toString());
        REPORT.put("execution", "Actual Minecraft 1.21.1 / NeoForge 21.1.249 client and disposable dedicated server on a standard GitHub-hosted runner; Xvfb/Mesa");
        REPORT.put("scope", "Only the remaining operator command/native UI, retained future deferral, real process restart and exact ServerStopper coexistence gates. Prior green suites and emoji rendering are not rerun.");
        REPORT.put("inputMethod", "Commands submitted through native ChatScreen and Enter. Buttons use screen.mouseClicked; EditBox changes use click focus, End, Backspace and charTyped. No direct Studio request packets or engine mutations.");
        REPORT.put("captureMethod", "Unmodified main framebuffer captured by Screenshot.takeScreenshot after at least three actual rendered frames; no mockup, compositing, annotation or generated image");
        REPORT.put("fixtureUiSetup", "Movement tutorial disabled and joinedFirstServer enabled in the disposable offline profile; only vanilla UNSECURE_SERVER_WARNING toast hidden. Product/resource errors remain visible.");
        REPORT.put("warningLedgerScope", "Client observes delivered announcement payloads. Exact persisted warnedSeconds is independently checked in the server observer because the production StudioSnapshot does not expose it.");
        REPORT.put("limitations", List.of("This is a disposable fixture, not the live Unyielding world or full modpack.",
                "A second process is launched by the hosted harness; this does not prove panel/host supervision or promise automatic relaunch.",
                "No emoji rendering, broad layout sweep, non-operator suite or previous clean-shutdown suite is rerun."));
        REPORT.put("checks", CHECKS);
        REPORT.put("screenshots", SCREENSHOTS);
        REPORT.put("commands", COMMANDS);
        REPORT.put("nativeInputs", INPUTS);
        REPORT.put("snapshots", SNAPSHOTS);
        REPORT.put("announcements", ANNOUNCEMENTS);

        if (phase.equals("rejoin")) baseline = readState("client-baseline.json");
        if (phase.equals("coexistence")) seed = readState("coexistence-client-seed.json");
        add("connect actual operator client", () -> mc().screen instanceof TitleScreen && mc().getOverlay() == null, () -> {
            var oldSnapshot = StudioNetwork.clientSnapshot;
            StudioNetwork.clientSnapshot = value -> {
                last = value;
                snapshots++;
                SNAPSHOTS.add(Map.of("receivedUtc", Instant.now().toString(), "snapshot", value));
                oldSnapshot.accept(value);
            };
            var oldAnnouncement = StudioNetwork.clientAnnouncement;
            StudioNetwork.clientAnnouncement = value -> {
                if (value.preview()) previews++; else announcements++;
                ANNOUNCEMENTS.add(Map.of("receivedUtc", Instant.now().toString(), "payload", value));
                oldAnnouncement.accept(value);
            };
            mc().options.guiScale().set(2);
            mc().options.narrator().set(net.minecraft.client.NarratorStatus.OFF);
            mc().options.joinedFirstServer = true;
            mc().getTutorial().setStep(TutorialSteps.NONE);
            mc().resizeDisplay();
            ConnectScreen.startConnecting(new TitleScreen(), mc(), ServerAddress.parseString("127.0.0.1:25565"),
                    new ServerData("Disposable compatibility verification", "127.0.0.1:25565", ServerData.Type.OTHER), false, null);
        });
        add("submit actual restartstudio command", () -> connected() && settled(20), () -> {
            int observedPermission = 0;
            for (int level = 0; level <= 4; level++) if (mc().player.hasPermissions(level)) observedPermission = level;
            REPORT.put("operatorName", mc().player.getGameProfile().getName());
            REPORT.put("observedClientPermissionLevel", observedPermission);
            require(mc().player.getGameProfile().getName().equals("StudioOperator"), "Unexpected disposable operator profile");
            require(observedPermission >= 4, "Disposable operator lacks vanilla /stop permission level 4");
            beforeSnapshots = snapshots;
            command("restartstudio");
        });
        if (phase.equals("initial")) initialSteps();
        else if (phase.equals("rejoin")) rejoinSteps();
        else coexistenceSteps();
        stopSteps();
        write("RUNNING", null);
    }

    private static void initialSteps() {
        add("observe Studio opened by actual command", CompatClient::newStudioSnapshot, () -> {
            goodSnapshot();
            require(!last.config().enabled && last.config().schedules.isEmpty(), "Fixture is not empty and inactive before native creation");
            check("operator-command-open", "Native /restartstudio submission returned the authorized snapshot and opened the production Studio screen");
            capture("01-command-open.png", "Actual /restartstudio command opened the shipped operator Studio in the empty disposable fixture");
        });
        add("open native schedule form", () -> settled(5), () -> click("Add schedule"));
        add("enter native one-off schedule", () -> mc().screen instanceof ScheduleEditScreen && settled(5), () -> {
            click("Type: DAILY");
            click("Type: WEEKLY");
            enteredDue = Instant.now().plus(30, ChronoUnit.MINUTES).truncatedTo(ChronoUnit.MINUTES);
            enterSchedule(INITIAL_NAME, INITIAL_REASON, enteredDue);
            capture("02-native-schedule-draft.png", "One-off schedule values entered by native keyboard events; still an unapproved local draft");
        });
        add("keep native schedule draft", () -> settled(5), () -> click("Keep in draft"));
        add("enable draft and open native clock rules", () -> mc().screen instanceof StudioScreen && settled(5), () -> {
            click("Scheduler: INACTIVE");
            click("Clock & rules");
        });
        add("enter native clock and deferral rules", () -> settled(5), () -> {
            typeField("Time zone", "UTC");
            typeField("Warnings before a stop (seconds)", "3600,60");
            typeField("Maximum total deferral (minutes)", "15");
            typeField("Maximum deferral actions", "2");
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("verify native settings approval", CompatClient::newStudioSnapshot, () -> {
            goodSnapshot();
            StudioConfig config = last.config();
            require(config.enabled && config.zoneId.equals("UTC"), "Native scheduler activation or UTC was not approved");
            require(config.warningSeconds.equals(List.of(3600, 60)) && config.maxDeferralMinutes == 15 && config.maxDeferrals == 2,
                    "Native warning or deferral limits were not approved");
            require(config.schedules.size() == 1, "Expected one native schedule");
            ScheduleSpec schedule = config.schedules.getFirst();
            require(schedule.name.equals(INITIAL_NAME) && schedule.reason.equals(INITIAL_REASON)
                            && schedule.kind == ScheduleSpec.Kind.ONCE && schedule.enabled,
                    "Native one-off schedule fields were not approved");
            originalOccurrence = occurrence();
            require(Instant.parse(originalOccurrence.originalDue()).equals(enteredDue)
                            && originalOccurrence.due().equals(originalOccurrence.originalDue()),
                    "Approved native date/time did not produce the expected occurrence");
            require(originalOccurrence.deferrals() == 0 && originalOccurrence.deferredMinutes() == 0, "New occurrence is already deferred");
            baseline = savedState();
            check("native-edit-save", "Native one-off form, UTC/warning/deferral inputs and Save & apply produced the exact approved server settings");
            capture("03-approved-native-settings.png", "Approved enabled UTC settings and native warning/deferral fields after real Save & apply");
        });
        add("observe first real persisted warning", () -> announcements >= 1 && settled(6), () -> {
            require(announcements == 1, "Expected exactly one initial warning before deferral");
            check("warning-before-deferral", "One normal production warning arrived after native approval; the server observer verifies consumed threshold 3600");
            click("Next stops");
        });
        add("defer through native controls", () -> settled(5), () -> {
            typeField("Deferral minutes", "7");
            beforeSnapshots = snapshots;
            click("Defer this run");
        });
        add("verify native deferral", CompatClient::newStudioSnapshot, () -> {
            goodSnapshot();
            require(sameJson(last.config(), baseline.config()), "Native deferral changed the approved config or revision");
            StudioSnapshot.Occurrence value = occurrence();
            require(value.occurrenceId().equals(originalOccurrence.occurrenceId())
                            && value.originalDue().equals(originalOccurrence.originalDue()), "Deferral changed occurrence identity");
            require(Instant.parse(value.due()).equals(Instant.parse(value.originalDue()).plusSeconds(420))
                            && value.deferrals() == 1 && value.deferredMinutes() == 7, "Native deferral value/count was not applied exactly");
            baseline = savedState();
            check("native-deferral", "The native Deferral minutes=7 field and Defer this run button retained the occurrence ID and added exactly seven minutes in one action");
            capture("04-native-deferred-occurrence.png", "Actual approved Next stops view after a seven-minute native deferral");
        });
        add("submit actual reload command", () -> settled(5), () -> {
            reloadAcksBefore = chatCount(RELOAD_ACK);
            command("restartstudio reload");
        });
        add("observe reload command acknowledgement", () -> chatCount(RELOAD_ACK) > reloadAcksBefore && settled(5), () -> {
            check("operator-command-reload-ack", "The actual /restartstudio reload command returned its vanilla chat success acknowledgement");
            mc().setScreen(new ChatScreen(""));
            capture("05-reload-command-ack.png", "Actual chat acknowledgement from /restartstudio reload in the disposable server");
        });
        add("reopen after command reload", () -> settled(5), () -> {
            beforeSnapshots = snapshots;
            command("restartstudio");
        });
        add("verify retained snapshot after reload", CompatClient::newStudioSnapshot, () -> {
            assertState(baseline, "command reload");
            click("Next stops");
            observeStarted = System.nanoTime();
        });
        add("observe no repeated warning after reload", () -> observedForSeconds(5) && settled(5), () -> {
            require(announcements == 1, "A consumed warning repeated after deferral or actual command reload");
            assertState(baseline, "command reload observation");
            baseline = savedState();
            saveState("client-baseline.json", baseline);
            REPORT.put("retainedBaseline", baseline);
            check("command-reload-retains-deferral", "Full approved config, occurrence ID, original/due times, count and seven-minute deferral survived the real reload command; no repeated warning during at least five seconds");
            capture("06-reload-retained-occurrence.png", "Reopened authoritative Next stops view retains the deferred occurrence after actual reload");
        });
    }

    private static void rejoinSteps() {
        add("verify operator rejoin retained settings", CompatClient::newStudioSnapshot, () -> {
            assertState(baseline, "new server process and real client rejoin");
            require(Instant.parse(occurrence().due()).isAfter(Instant.now()), "Retained deferred occurrence is not in the future");
            require(announcements == 0, "A consumed warning replayed when this real client rejoined");
            REPORT.put("expectedInitialWarningCount", baseline.warningAnnouncements());
            REPORT.put("retainedBaseline", baseline);
            check("operator-command-after-process-restart", "Actual /restartstudio after reconnect returned the identical approved config and deferred occurrence from the previous server process");
            capture("01-rejoin-command-open.png", "Actual /restartstudio after real client rejoin to the newly launched server process");
        });
        add("show retained deferred occurrence after rejoin", () -> settled(5), () -> {
            click("Next stops");
            observeStarted = System.nanoTime();
        });
        add("observe no warning replay after process restart", () -> observedForSeconds(5) && settled(5), () -> {
            require(announcements == 0, "A consumed warning replayed after the real server process restart");
            assertState(baseline, "post-rejoin observation");
            check("future-deferral-survives-process-restart", "Original occurrence ID/due, deferred due, one action, seven minutes and all approved config survived a new server process; no warning replay during at least five seconds");
            capture("02-rejoin-retained-occurrence.png", "Next stops retains the exact future deferred occurrence after actual process restart and client rejoin");
        });
        add("show retained rules after rejoin", () -> settled(5), () -> click("Clock & rules"));
        add("capture retained approved rules", () -> settled(5), () -> {
            capture("03-rejoin-approved-rules.png", "Same approved UTC, warnings and deferral limits after the actual new server process");
        });
        if (Boolean.getBoolean("restartstudio.compatPrepareCoexistence")) seedSteps();
    }

    private static void seedSteps() {
        add("open existing schedule for disposable coexistence seed", () -> settled(5), () -> {
            click("Schedules");
            clickPrefix(INITIAL_NAME + " · ");
        });
        add("natively edit near-future coexistence schedule", () -> mc().screen instanceof ScheduleEditScreen && settled(5), () -> {
            // Ceiling to the next minute at/after +3m leaves >120s at approval.
            enteredDue = Instant.now().plusSeconds(180).truncatedTo(ChronoUnit.MINUTES).plusSeconds(60);
            enterSchedule(COEXISTENCE_NAME, COEXISTENCE_REASON, enteredDue);
            click("Keep in draft");
        });
        add("natively set coexistence warning thresholds", () -> mc().screen instanceof StudioScreen && settled(5), () -> {
            click("Clock & rules");
            typeField("Warnings before a stop (seconds)", "30,10");
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("verify native coexistence seed approval", CompatClient::newStudioSnapshot, () -> {
            goodSnapshot();
            require(last.config().enabled && last.config().schedules.size() == 1
                            && last.config().schedules.getFirst().name.equals(COEXISTENCE_NAME)
                            && last.config().warningSeconds.equals(List.of(30, 10)), "Native coexistence seed was not approved");
            StudioSnapshot.Occurrence value = occurrence();
            require(Instant.parse(value.due()).equals(enteredDue) && value.deferrals() == 0 && value.deferredMinutes() == 0,
                    "Edited date/time did not create the intended new coexistence occurrence");
            require(value.remainingSeconds() > 120, "Coexistence seed no longer leaves more than 120 seconds at Save acknowledgement");
            seed = savedState();
            saveState("coexistence-client-seed.json", seed);
            REPORT.put("coexistenceSeed", seed);
            check("native-coexistence-seed", "After the persisted-state proof, native editing approved a separate near-future ONCE occurrence with warnings 30/10 and more than 120 seconds remaining");
            click("Next stops");
            capture("04-coexistence-seed.png", "Disposable near-future coexistence occurrence approved through native controls before loading exact ServerStopper");
        });
    }

    private static void coexistenceSteps() {
        add("observe exact coexistence blocked Studio", CompatClient::newStudioSnapshot, () -> {
            assertState(seed, "coexistence startup");
            require(blocked(), "Studio did not report ServerStopper coexistence blocking");
            require(last.config().enabled && occurrence().remainingSeconds() > 30,
                    "Coexistence startup was not observed before the earliest 30-second warning threshold");
            require(announcements == 0, "Studio announced despite ServerStopper being installed");
            REPORT.put("coexistenceSeed", seed);
            REPORT.put("observedCoexistenceStartupRemainingSeconds", occurrence().remainingSeconds());
            check("blocked-status-with-serverstopper", "Actual /restartstudio reported Blocked with the approved enabled config and future pending occurrence before the earliest warning threshold");
            capture("01-command-blocked.png", "Production Studio status is blocked while the exact ServerStopper server mod is installed");
        });
        add("submit actual blocked status command", () -> settled(5), () -> command("restartstudio status"));
        add("observe command status blocking", () -> chatContains("Blocked: ServerStopper is installed.") && settled(5), () -> {
            check("operator-status-command-blocked", "Actual /restartstudio status returned the ServerStopper blocked message in chat");
            beforeSnapshots = snapshots;
            command("restartstudio");
        });
        add("open existing coexistence schedule natively", CompatClient::newStudioSnapshot, () -> {
            assertState(seed, "coexistence command reopen");
            clickPrefix(COEXISTENCE_NAME + " · ");
        });
        add("edit enabled coexistence draft natively", () -> mc().screen instanceof ScheduleEditScreen && settled(5), () -> {
            typeField("Schedule name", "Rejected enabled coexistence edit");
            click("Keep in draft");
        });
        add("attempt enabled native Save with ServerStopper", () -> mc().screen instanceof StudioScreen && settled(5), () -> {
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("verify enabled native Save rejection", CompatClient::newStudioSnapshot, () -> {
            require(last.error() && last.message().contains("ServerStopper"), "Enabled native Save was not rejected by coexistence guard");
            require(sameJson(last.config(), seed.config()), "Rejected enabled Save changed approved config or revision");
            assertOccurrence(seed.occurrence(), occurrence(), "rejected enabled coexistence Save");
            require(blocked() && announcements == 0, "Coexistence guard stopped blocking or announced during rejected edit");
            check("enabled-native-save-rejected", "Editing a native schedule name and pressing Save with enabled=true was rejected; approved config and revision remained identical");
            capture("02-enabled-save-rejected.png", "Native enabled Save displays the real ServerStopper rejection while the approved revision is unchanged");
        });
        add("discard rejected local draft by command reopen", () -> settled(5), () -> {
            beforeSnapshots = snapshots;
            command("restartstudio");
        });
        add("observe authoritative blocked occurrence before deadline", CompatClient::newStudioSnapshot, () -> {
            assertState(seed, "blocked waiting state");
            click("Next stops");
            REPORT.put("blockedObservationStartedUtc", Instant.now().toString());
        });
        add("wait through blocked deadline and server checkpoint", () -> settled(5)
                        && Instant.now().isAfter(Instant.parse(seed.occurrence().due()).plusSeconds(8))
                        && Files.isRegularFile(exchange().resolve("coexistence-deadline.json")), () -> {
            require(connected() && announcements == 0, "Studio warned or disconnected the operator during blocked deadlines");
            REPORT.put("blockedObservationCompletedUtc", Instant.now().toString());
            beforeSnapshots = snapshots;
            command("restartstudio");
        }, 330_000);
        add("verify overdue pending occurrence remains blocked", CompatClient::newStudioSnapshot, () -> {
            assertState(seed, "past blocked deadline");
            require(blocked() && !Instant.parse(occurrence().due()).plusSeconds(8).isAfter(Instant.now()), "Blocked deadline observation is premature");
            require(connected() && announcements == 0, "Studio had an effect while blocked");
            check("blocked-through-warning-and-stop-deadlines", "The same enabled occurrence remains pending after its deadline plus eight seconds; real client stayed connected with zero Studio announcements. Independent server checkpoint completed before any disabling mutation.");
            click("Next stops");
            capture("03-past-deadline-still-blocked.png", "Authoritative overdue occurrence remains present and blocked after the deadline with the real client still connected");
        });
        add("natively disable disposable Studio after blocked checkpoint", () -> settled(5), () -> {
            click("Schedules");
            click("Scheduler: ENABLED");
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("verify native disable is accepted", CompatClient::newStudioSnapshot, () -> {
            goodSnapshot();
            require(!last.config().enabled && last.config().revision == seed.config().revision + 1,
                    "Native disabled Save did not approve exactly one new inactive revision");
            require(equalExceptActivationAndRevision(last.config(), seed.config()), "Native disabled Save changed unrelated approved settings");
            require(blocked() && announcements == 0, "Blocking/effect state changed unexpectedly after native disable");
            disabledConfig = last.config().copy();
            check("disabled-native-save-accepted", "After independent blocked-deadline observation, native disable and Save succeeded in the disposable fixture; only activation/revision changed");
            capture("04-disabled-approved.png", "Native disabled Save is approved in the disposable coexistence fixture");
        });
        add("attempt native re-enable with ServerStopper", () -> settled(5), () -> {
            click("Scheduler: INACTIVE");
            beforeSnapshots = snapshots;
            click("Save & apply");
        });
        add("verify inactive approval survives rejected re-enable", CompatClient::newStudioSnapshot, () -> {
            require(last.error() && last.message().contains("ServerStopper"), "Native re-enable was not rejected");
            require(sameJson(last.config(), disabledConfig) && !last.config().enabled,
                    "Rejected native re-enable changed the inactive approved config or revision");
            require(announcements == 0, "Studio announced during coexistence activation checks");
            check("native-reenable-rejected", "Pressing native enable and Save was rejected while the server retained the inactive approved config and exact revision");
            capture("05-reenable-rejected.png", "Real native re-enable rejection while authoritative settings remain inactive");
        });
        add("reopen final inactive server approval", () -> settled(5), () -> {
            beforeSnapshots = snapshots;
            command("restartstudio");
        });
        add("capture final inactive approval", CompatClient::newStudioSnapshot, () -> {
            goodSnapshot();
            require(sameJson(last.config(), disabledConfig) && blocked(), "Final inactive approved view changed");
            capture("06-inactive-after-rejected-enable.png", "Fresh authoritative Studio view confirms inactive approval after rejected native enable");
        });
    }

    private static void stopSteps() {
        add("submit normal vanilla stop command", () -> connected() && settled(5), () -> {
            require(phase.equals("initial") ? announcements == 1 : announcements == 0,
                    "Unexpected warning count before controlled process stop");
            expectDisconnect = true;
            REPORT.put("normalStopSubmitted", true);
            command("stop");
            write("RUNNING", null);
        });
        add("observe actual normal stop disconnect", () -> mc().screen instanceof DisconnectedScreen && settled(5), () -> {
            REPORT.put("disconnectObserved", true);
            REPORT.put("disconnectObservedUtc", Instant.now().toString());
            check("normal-command-stop-disconnect", "Native chat /stop submission was followed by a real disconnected screen; hosted orchestration separately verifies server exit and process identity");
            capture("99-normal-stop-disconnect.png", "Actual client disconnect after the operator submitted vanilla /stop; server exit is separately recorded");
        });
        add("finish focused compatibility phase", () -> settled(5), () -> {
            require(captureName == null, "Final original capture did not finish");
            finished = true;
            write("PASS", null);
            mc().stop();
        });
    }

    private static void enterSchedule(String name, String reason, Instant due) {
        typeField("Schedule name", name);
        typeField("Local time (24-hour HH:mm)", DateTimeFormatter.ofPattern("HH:mm").withZone(ZoneOffset.UTC).format(due));
        typeField("One-off date (yyyy-MM-dd)", DateTimeFormatter.ISO_LOCAL_DATE.withZone(ZoneOffset.UTC).format(due));
        typeField("Reason", reason);
    }

    /** Native submission exercises the same chat command path as an operator pressing Enter. */
    private static void command(String text) {
        require(connected(), "Cannot submit native command without the real connection");
        require(List.of("restartstudio", "restartstudio reload", "restartstudio status", "stop").contains(text), "Unapproved harness command");
        mc().setScreen(new ChatScreen("/" + text));
        require(mc().screen instanceof ChatScreen && mc().screen.keyPressed(GLFW.GLFW_KEY_ENTER, 0, 0),
                "Native chat did not handle Enter for /" + text);
        COMMANDS.add(Map.of("command", "/" + text, "submittedUtc", Instant.now().toString(),
                "input", "Native ChatScreen prefilled command and keyPressed(Enter)"));
    }

    private static void click(String label) { clickMatching(label, false); }
    private static void clickPrefix(String prefix) { clickMatching(prefix, true); }
    private static void clickMatching(String text, boolean prefix) {
        require(mc().screen != null, "No native screen for button " + text);
        List<Button> matches = mc().screen.children().stream().filter(Button.class::isInstance).map(Button.class::cast)
                .filter(button -> prefix ? button.getMessage().getString().startsWith(text) : button.getMessage().getString().equals(text)).toList();
        require(matches.size() == 1, "Expected exactly one visible native button " + text + ", found " + matches.size());
        Button target = matches.getFirst();
        require(target.active && target.visible, "Native button is unavailable: " + text);
        String label = target.getMessage().getString();
        require(mc().screen.mouseClicked(target.getX() + target.getWidth() / 2.0, target.getY() + target.getHeight() / 2.0, 0),
                "Native screen did not handle button click " + text);
        INPUTS.add(Map.of("type", "button", "label", label, "utc", Instant.now().toString()));
    }

    /** Use actual native keyboard handling; never set an EditBox or draft value directly. */
    private static void typeField(String name, String value) {
        require(mc().screen != null, "No native screen for field " + name);
        EditBox field = mc().screen.children().stream().filter(EditBox.class::isInstance).map(EditBox.class::cast)
                .filter(candidate -> candidate.getMessage().getString().equals(name)).findFirst()
                .orElseThrow(() -> new IllegalStateException("Missing visible native field " + name));
        require(field.active && field.visible, "Native field unavailable: " + name);
        require(mc().screen.mouseClicked(field.getX() + field.getWidth() / 2.0, field.getY() + field.getHeight() / 2.0, 0),
                "Native field did not accept focus click: " + name);
        require(mc().screen.keyPressed(GLFW.GLFW_KEY_END, 0, 0), "Native field did not accept End: " + name);
        int existing = field.getValue().length();
        for (int i = 0; i < existing; i++)
            require(mc().screen.keyPressed(GLFW.GLFW_KEY_BACKSPACE, 0, 0), "Native field did not accept Backspace: " + name);
        require(field.getValue().isEmpty(), "Native Backspace did not clear field " + name);
        for (char character : value.toCharArray())
            require(mc().screen.charTyped(character, 0), "Native field rejected typed character in " + name);
        require(field.getValue().equals(value), "Native field content differs after keyboard input: " + name);
        INPUTS.add(Map.of("type", "field", "label", name, "value", value, "input", "Mouse focus, End, Backspace, charTyped", "utc", Instant.now().toString()));
    }

    private static boolean blocked() { return last.status() != null && last.status().startsWith("Blocked: ServerStopper is installed."); }
    private static void goodSnapshot() {
        require(last != null && last.config() != null && !last.denied() && !last.error(), "Expected an authorized successful server snapshot: " + last);
    }
    private static StudioSnapshot.Occurrence occurrence() {
        require(last != null && last.occurrences() != null && last.occurrences().size() == 1, "Expected exactly one authoritative occurrence: " + last);
        return last.occurrences().getFirst();
    }
    private static SavedState savedState() {
        return new SavedState(last.config().copy(), occurrence(), announcements, Instant.now().toString());
    }
    private static void assertState(SavedState expected, String scope) {
        goodSnapshot();
        require(sameJson(last.config(), expected.config()), "Approved config/revision changed across " + scope);
        assertOccurrence(expected.occurrence(), occurrence(), scope);
    }
    private static void assertOccurrence(StudioSnapshot.Occurrence expected, StudioSnapshot.Occurrence actual, String scope) {
        require(expected.occurrenceId().equals(actual.occurrenceId()) && expected.scheduleId().equals(actual.scheduleId())
                        && expected.scheduleName().equals(actual.scheduleName()) && expected.reason().equals(actual.reason())
                        && expected.originalDue().equals(actual.originalDue()) && expected.due().equals(actual.due())
                        && expected.deferrals() == actual.deferrals() && expected.deferredMinutes() == actual.deferredMinutes(),
                "Authoritative pending occurrence changed across " + scope + "; expected=" + expected + "; actual=" + actual);
    }
    private static boolean sameJson(Object left, Object right) { return GSON.toJsonTree(left).equals(GSON.toJsonTree(right)); }
    private static boolean equalExceptActivationAndRevision(StudioConfig left, StudioConfig right) {
        JsonObject a = GSON.toJsonTree(left).getAsJsonObject(), b = GSON.toJsonTree(right).getAsJsonObject();
        a.remove("enabled"); a.remove("revision"); b.remove("enabled"); b.remove("revision");
        return a.equals(b);
    }
    @SuppressWarnings("unchecked") private static List<String> chatMessages() {
        try {
            var field = ChatComponent.class.getDeclaredField("allMessages");
            field.setAccessible(true);
            return ((List<GuiMessage>)field.get(mc().gui.getChat())).stream().map(message -> message.content().getString()).toList();
        } catch (ReflectiveOperationException failure) { throw new IllegalStateException("Could not observe actual chat acknowledgement", failure); }
    }
    private static int chatCount(String exact) { return (int)chatMessages().stream().filter(exact::equals).count(); }
    private static boolean chatContains(String text) { return chatMessages().stream().anyMatch(message -> message.contains(text)); }
    private static SavedState readState(String filename) {
        try {
            SavedState value = GSON.fromJson(Files.readString(exchange().resolve(filename), StandardCharsets.UTF_8), SavedState.class);
            require(value != null && value.config() != null && value.occurrence() != null, "Invalid shared client baseline " + filename);
            return value;
        } catch (Exception failure) { throw new IllegalStateException("Could not read shared client baseline " + filename, failure); }
    }
    private static void saveState(String filename, SavedState value) {
        try {
            writeJson(exchange().resolve(filename), value);
            writeJson(output().resolve(filename), value);
        } catch (Exception failure) { throw new IllegalStateException("Could not preserve shared client baseline " + filename, failure); }
    }
    private static void writeJson(Path path, Object value) throws Exception {
        Files.createDirectories(path.getParent());
        Path temporary = path.resolveSibling(path.getFileName().toString() + ".tmp");
        Files.writeString(temporary, GSON.toJson(value), StandardCharsets.UTF_8);
        Files.move(temporary, path, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING);
    }
    private static void capture(String name, String scope) {
        require(captureName == null, "An original capture is already pending");
        captureName = phase + "-" + name;
        captureScope = scope;
        captureAfter = frames + 3;
    }
    private static Step current() { return STEPS.get(Math.min(step, STEPS.size() - 1)); }
    private static void add(String name, BooleanSupplier ready, Runnable action) { add(name, ready, action, 120_000); }
    private static void add(String name, BooleanSupplier ready, Runnable action, long timeoutMillis) {
        STEPS.add(new Step(name, ready, action, timeoutMillis));
    }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail)); }
    private static void require(boolean value, String detail) { if (!value) throw new IllegalStateException(detail); }
    private static void write(String status, String failure) {
        try {
            REPORT.put("status", status);
            REPORT.put("currentStep", STEPS.isEmpty() ? "initializing" : step < STEPS.size() ? current().name() : "complete");
            REPORT.put("snapshotCount", snapshots);
            REPORT.put("announcementCount", announcements);
            REPORT.put("previewCount", previews);
            REPORT.put("updatedUtc", Instant.now().toString());
            if (failure != null) REPORT.put("failure", failure);
            writeJson(output().resolve("client-" + (phase == null ? "initializing" : phase) + ".json"), REPORT);
        } catch (Exception outputFailure) { outputFailure.printStackTrace(); }
    }
    private static void fail(Throwable failure) {
        if (finished) return;
        finished = true;
        StringWriter trace = new StringWriter();
        failure.printStackTrace(new PrintWriter(trace));
        System.err.println("RESTART_STUDIO_COMPAT_CLIENT_FAILED " + trace);
        write("FAIL", trace.toString());
        mc().stop();
    }
}
