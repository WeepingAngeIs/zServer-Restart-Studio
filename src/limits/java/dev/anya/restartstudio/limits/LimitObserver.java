package dev.anya.restartstudio.limits;

import com.google.gson.JsonObject;
import dev.anya.restartstudio.core.PersistentState;
import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.net.StudioSnapshot;
import dev.anya.restartstudio.server.StudioService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.common.Mod;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/** Read-only observer. Checkpoint files contain test evidence, never product settings. */
@Mod("restartstudio_limits")
public final class LimitObserver {
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), COMMANDS = new ArrayList<>();
    private static final String BOOT = UUID.randomUUID().toString();
    private static final long PID = ProcessHandle.current().pid();
    private static MinecraftServer server;
    private static Path statePath;
    private static boolean initialized, failed, stopping, nativeStop, baselineWritten;
    private static long started, lastPoll;
    private static int caseIndex;
    private static LimitSupport.Plan plan;
    private static PersistentState baseline, previous, before;
    private static JsonObject atStop;

    public LimitObserver() {
        LimitSupport.require(Boolean.getBoolean("restartstudio.limits") && "true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only.");
        NeoForge.EVENT_BUS.addListener(LimitObserver::tick);
        NeoForge.EVENT_BUS.addListener(LimitObserver::command);
        NeoForge.EVENT_BUS.addListener(LimitObserver::stopping);
        NeoForge.EVENT_BUS.addListener(LimitObserver::stopped);
    }
    private static void tick(ServerTickEvent.Post event) {
        if (failed || stopping) return;
        try {
            if (!initialized) initialize(event.getServer());
            long now = System.currentTimeMillis();
            if (now - lastPoll < 200) return;
            lastPoll = now;
            LimitSupport.require(now - started < 480_000, "Observer deadline exceeded.");
            PersistentState disk = disk(); sameMemory(disk);
            if (!baselineWritten && exists("client-baseline.json")) {
                plan = LimitSupport.read("plan.json", LimitSupport.Plan.class);
                assertConfig(disk);
                LimitSupport.require(disk.pending.stream().allMatch(p -> p.deferrals == 0 && p.deferredMinutes == 0
                        && p.originalDueMillis == plan.dueMillis() && p.dueMillis == plan.dueMillis()), "Initial pending state differs.");
                StudioSnapshot client = LimitSupport.read("client-baseline.json", StudioSnapshot.class);
                assertClient(client, disk);
                baseline = disk.copy(); previous = disk.copy(); baselineWritten = true;
                signal("server-baseline.json", Map.of("state", disk, "stateFileSha256", LimitSupport.hash(statePath), "status", "PASS"));
                check("approved-native-baseline", "Two native future one-offs, three minutes total and two actions per occurrence, persisted before any deferral.");
            }
            if (!baselineWritten) return;
            assertConfig(disk);
            LimitSupport.require(plan.dueMillis() - now > 60_000, "Fixture approached its original deadline; limit test is inconclusive.");
            if (caseIndex == LimitSupport.CASES.size()) {
                LimitSupport.require(projection(previous).equals(projection(disk)), "State changed after the final checkpoint.");
                return;
            }
            var scenario = LimitSupport.CASES.get(caseIndex);
            String key = LimitSupport.key(scenario);
            if (before == null && exists(key + "-intent.json")) {
                LimitSupport.require(projection(previous).equals(projection(disk)), "Unexpected change before native input.");
                var intent = LimitSupport.read(key + "-intent.json", JsonObject.class);
                LimitSupport.require(intent.get("target").getAsString().equals(scenario.target())
                        && intent.get("minutes").getAsInt() == scenario.requestMinutes(), "Native input intent differs.");
                before = disk.copy();
                signal(key + "-ready.json", Map.of("status", "READY", "state", before, "utc", Instant.now().toString()));
            }
            if (before != null && exists(key + "-result.json")) {
                StudioSnapshot client = LimitSupport.read(key + "-result.json", StudioSnapshot.class);
                LimitSupport.require(!client.denied() && client.error() != scenario.accepted()
                        && client.message().equals(scenario.accepted() ? LimitSupport.ACCEPTED : LimitSupport.REJECTED), "Wrong actual server response.");
                PersistentState expected = before.copy();
                var target = expected.pending.stream().filter(p -> p.scheduleName.equals(scenario.target())).findFirst().orElseThrow();
                if (scenario.accepted()) {
                    target.deferrals++; target.deferredMinutes += scenario.requestMinutes(); target.dueMillis += scenario.requestMinutes() * 60000L;
                }
                LimitSupport.require(target.deferrals == scenario.totalActions() && target.deferredMinutes == scenario.totalMinutes(), "Incorrect independent fixture plan.");
                LimitSupport.require(projection(expected).equals(projection(disk)), "Native outcome changed unapproved state or failed its exact delta.");
                assertClient(client, disk);
                signal(key + "-proof.json", Map.of("status", "PASS", "scenario", scenario, "before", before,
                        "after", disk, "serverReply", client, "stateFileSha256", LimitSupport.hash(statePath),
                        "scope", "Read-only durable-state and live-engine comparison; no screenshot."));
                check(scenario.name(), scenario.scope());
                previous = disk.copy(); before = null; caseIndex++;
                write("RUNNING", "Verified native request " + caseIndex + " of " + LimitSupport.CASES.size());
                if (caseIndex == LimitSupport.CASES.size()) {
                    signal("server-pass.json", Map.of("status", "PASS", "verifiedRequests", caseIndex,
                            "finalState", disk, "serverAlive", server.isRunning()));
                }
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize(MinecraftServer current) throws Exception {
        server = current; started = System.currentTimeMillis();
        statePath = server.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
        REPORT.put("pid", PID); REPORT.put("bootId", BOOT); REPORT.put("loadedArtifact", LimitSupport.artifact());
        REPORT.put("checks", CHECKS); REPORT.put("nativeCommands", COMMANDS); REPORT.put("screenshots", List.of());
        REPORT.put("scope", "Headless read-only state/lifecycle evidence: no screenshot. No restart, reload, clock manipulation or host fixture.");
        PersistentState disk = disk(); sameMemory(disk);
        LimitSupport.require(server.isDedicatedServer() && !disk.config.enabled && disk.config.revision == 0 && disk.pending.isEmpty(), "Dedicated fixture must be fresh and inactive.");
        initialized = true; write("RUNNING", "Read-only observer ready.");
        signal("server-ready.json", Map.of("ready", true, "pid", PID, "bootId", BOOT));
    }
    private static PersistentState disk() throws Exception {
        PersistentState value = LimitSupport.JSON.fromJson(Files.readString(statePath), PersistentState.class);
        value.validate(); return value;
    }
    private static JsonObject projection(PersistentState value) {
        JsonObject result = LimitSupport.JSON.toJsonTree(value).getAsJsonObject();
        result.remove("highWaterMillis"); // Ordinary time cursor may advance independently of a rejected request.
        return result;
    }
    private static void assertConfig(PersistentState value) {
        var config = value.config;
        LimitSupport.require(config.enabled && config.revision == 1 && config.zoneId.equals("UTC")
                && config.warningSeconds.isEmpty() && config.maxDeferralMinutes == 3 && config.maxDeferrals == 2
                && config.schedules.size() == 2 && value.pending.size() == 2, "Approved limit config/count differs.");
        for (var schedule : config.schedules) {
            LimitSupport.require(List.of(LimitSupport.BUDGET, LimitSupport.ACTIONS).contains(schedule.name) && schedule.enabled
                    && schedule.kind == ScheduleSpec.Kind.ONCE && schedule.date.equals(plan.date()) && schedule.time.equals(plan.time()), "Native schedule differs.");
        }
        LimitSupport.require(value.shutdownGuard.isEmpty() && value.pausedReason.isEmpty() && value.history.isEmpty()
                && value.consumedThrough.isEmpty() && value.pending.stream().allMatch(p -> p.warnedSeconds.isEmpty()), "Unexpected effect, warning, cancellation or inhibition.");
        if (baseline != null) LimitSupport.require(LimitSupport.JSON.toJsonTree(config).equals(LimitSupport.JSON.toJsonTree(baseline.config)), "Control changed approved settings or revision.");
    }
    private static void sameMemory(PersistentState disk) {
        var live = StudioService.get(server).engine().status();
        LimitSupport.require(LimitSupport.JSON.toJsonTree(live.config()).equals(LimitSupport.JSON.toJsonTree(disk.config))
                && live.occurrences().size() == disk.pending.size() && !live.clockPaused(), "Live/durable config, count or clock differs.");
        if (disk.config.enabled) LimitSupport.require(live.health().startsWith("Active.")
                && StudioService.get(server).snapshot("", false).status().startsWith("Active."), "Enabled scheduler is blocked or unhealthy.");
        for (var p : disk.pending) {
            var actual = live.occurrences().stream().filter(o -> o.occurrenceId().equals(p.occurrenceId)).findFirst().orElseThrow();
            LimitSupport.require(actual.scheduleId().equals(p.scheduleId) && actual.originalDue().toEpochMilli() == p.originalDueMillis
                    && actual.due().toEpochMilli() == p.dueMillis && actual.deferrals() == p.deferrals
                    && actual.deferredMinutes() == p.deferredMinutes && actual.warnedSeconds().equals(p.warnedSeconds), "Live/durable occurrence differs.");
        }
    }
    private static void assertClient(StudioSnapshot client, PersistentState disk) {
        LimitSupport.require(!client.denied() && client.status().startsWith("Active.")
                && LimitSupport.JSON.toJsonTree(client.config()).equals(LimitSupport.JSON.toJsonTree(disk.config))
                && client.occurrences().size() == disk.pending.size(), "Actual server reply differs from durable state.");
        for (var p : disk.pending) {
            var o = client.occurrences().stream().filter(v -> v.occurrenceId().equals(p.occurrenceId)).findFirst().orElseThrow();
            LimitSupport.require(o.scheduleId().equals(p.scheduleId) && Instant.parse(o.originalDue()).toEpochMilli() == p.originalDueMillis
                    && Instant.parse(o.due()).toEpochMilli() == p.dueMillis && o.deferrals() == p.deferrals
                    && o.deferredMinutes() == p.deferredMinutes, "Actual server reply has different occurrence values.");
        }
    }
    private static void command(CommandEvent event) {
        if (!initialized || failed) return;
        try {
            if (!(event.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer)) return;
            String text = event.getParseResults().getReader().getString();
            LimitSupport.require(List.of("restartstudio", "stop").contains(text), "Unexpected command; reload is outside this check.");
            COMMANDS.add(Map.of("command", text, "utc", Instant.now().toString()));
            if (text.equals("stop")) {
                LimitSupport.require(exists("client-complete.json") && caseIndex == LimitSupport.CASES.size(), "Stop before all native cases completed.");
                nativeStop = true;
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (failed) return;
        try {
            LimitSupport.require(nativeStop && caseIndex == LimitSupport.CASES.size(), "Unexpected automatic stop or incomplete check.");
            PersistentState value = disk(); sameMemory(value); assertConfig(value);
            LimitSupport.require(projection(previous).equals(projection(value)), "Final state differs.");
            atStop = projection(value); REPORT.put("finalState", value); REPORT.put("normalStopObserved", true);
            stopping = true; write("RUNNING", "Native stop entered normal shutdown.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            LimitSupport.require(stopping && atStop.equals(projection(disk())), "Final durable state changed during stop.");
            REPORT.put("diskReadbackVerified", true); REPORT.put("verifiedRequests", caseIndex);
            write("PASS", "Six native deferral outcomes verified independently in live and durable state.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static boolean exists(String name) { return Files.exists(LimitSupport.exchange().resolve(name)); }
    private static void signal(String name, Object value) throws Exception { LimitSupport.write(LimitSupport.exchange().resolve(name), value); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "detail", detail, "status", "PASS")); }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("updatedUtc", Instant.now().toString());
        LimitSupport.write(Path.of("evidence/server.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failed = true; failure.printStackTrace();
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
    }
}
