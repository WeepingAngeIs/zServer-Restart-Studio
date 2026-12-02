package dev.anya.restartstudio.behavior;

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

/** Read-only scheduler observer. All writes are evidence/coordination, never scheduler settings. */
@Mod("restartstudio_behavior")
public final class BehaviorObserver {
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), COMMANDS = new ArrayList<>();
    private static final String BOOT = UUID.randomUUID().toString();
    private static final long PID = ProcessHandle.current().pid();
    private static MinecraftServer server;
    private static Path statePath;
    private static boolean initialized, failed, stopping, nativeStop, deferReady, cancelReady, deadlinesPassed, verified;
    private static long started, lastPoll, cancelReadyMillis, cancelledTick, watchNanos, originalObservedMillis, maxWatchGapMillis;
    private static String cancelledHash;
    private static BehaviorSupport.Plan plan;
    private static PersistentState saved, deferred, cancelled;
    private static JsonObject atStop;

    public BehaviorObserver() {
        require(Boolean.getBoolean("restartstudio.behavior") && "true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only.");
        NeoForge.EVENT_BUS.addListener(BehaviorObserver::tick);
        NeoForge.EVENT_BUS.addListener(BehaviorObserver::command);
        NeoForge.EVENT_BUS.addListener(BehaviorObserver::stopping);
        NeoForge.EVENT_BUS.addListener(BehaviorObserver::stopped);
    }
    private static void tick(ServerTickEvent.Post event) {
        if (failed || stopping || nativeStop) return;
        try {
            if (!initialized) initialize(event.getServer());
            long now = System.currentTimeMillis(), gap = now - lastPoll;
            if (gap < 200) return;
            lastPoll = now;
            require(now - started < 600_000, "Observer deadline exceeded.");
            PersistentState disk = disk(); sameMemory(disk);
            if (saved == null && exists("01-save-result.json")) {
                plan = BehaviorSupport.read("plan.json", BehaviorSupport.Plan.class);
                assertConfig(disk); require(disk.pending.size() == 1, "Save did not create exactly one pending occurrence.");
                var p = disk.pending.getFirst();
                require(p.deferrals == 0 && p.deferredMinutes == 0 && p.originalDueMillis == plan.dueMillis()
                        && p.dueMillis == plan.dueMillis() && p.scheduleName.equals(BehaviorSupport.NAME)
                        && p.reason.equals(BehaviorSupport.REASON) && disk.history.isEmpty() && disk.consumedThrough.isEmpty(), "Initial saved pending state differs.");
                var client = BehaviorSupport.read("01-save-result.json", StudioSnapshot.class); assertClient(client, disk);
                require(client.message().equals(BehaviorSupport.SAVED), "Wrong approval reply.");
                saved = disk.copy();
                proof("01-save-proof.json", "One native active schedule save durably approved before deferral.", null, disk, client);
                check("native-save-durable", "State file, live engine and authoritative reply agree on enabled revision one and one future one-off.");
                write("RUNNING", "Native save persisted.");
            }
            if (saved == null) return;
            assertConfig(disk);
            if (!deferReady && exists("02-defer-intent.json")) {
                require(projection(saved).equals(projection(disk)), "Unexpected state change before deferral.");
                var intent = BehaviorSupport.read("02-defer-intent.json", JsonObject.class);
                require(intent.get("occurrenceId").getAsString().equals(saved.pending.getFirst().occurrenceId)
                        && intent.get("minutes").getAsInt() == 1, "Wrong native deferral intent.");
                deferReady = true; signal("02-defer-ready.json", Map.of("status", "READY", "state", disk));
            }
            if (deferReady && deferred == null && exists("02-defer-result.json")) {
                PersistentState expected = saved.copy();
                var p = expected.pending.getFirst(); p.deferrals = 1; p.deferredMinutes = 1; p.dueMillis += 60_000;
                require(projection(expected).equals(projection(disk)), "Deferral did not persist its exact delta or changed unrelated state.");
                var client = BehaviorSupport.read("02-defer-result.json", StudioSnapshot.class); assertClient(client, disk);
                require(client.message().equals(BehaviorSupport.DEFERRED), "Wrong native deferral reply.");
                deferred = disk.copy();
                proof("02-defer-proof.json", "Same occurrence deferred exactly 60000 ms; one minute/action, identical config and revision.", saved, disk, client);
                check("native-deferral-durable", "Exact one-minute deferral and both counters persisted, with stable occurrence identity and configuration.");
                write("RUNNING", "Native deferral persisted.");
            }
            if (deferred != null && !cancelReady && exists("03-cancel-intent.json")) {
                require(projection(deferred).equals(projection(disk)), "Unexpected state change before cancellation.");
                var intent = BehaviorSupport.read("03-cancel-intent.json", JsonObject.class);
                require(intent.get("occurrenceId").getAsString().equals(deferred.pending.getFirst().occurrenceId), "Wrong cancellation target.");
                cancelReady = true; cancelReadyMillis = now;
                signal("03-cancel-ready.json", Map.of("status", "READY", "state", disk, "utc", Instant.ofEpochMilli(now).toString()));
            }
            if (cancelReady && cancelled == null && exists("03-cancel-result.json")) {
                var original = deferred.pending.getFirst();
                require(now < plan.dueMillis() && disk.pending.isEmpty() && disk.history.size() == 1 && disk.consumedThrough.size() == 1,
                        "Cancellation did not remove only the selected pending run before its original deadline.");
                var completion = disk.history.getFirst();
                require(completion.occurrenceId.equals(original.occurrenceId) && completion.status.equals("CANCELLED")
                        && completion.originalDueMillis == original.originalDueMillis
                        && completion.recordedAtMillis >= cancelReadyMillis && completion.recordedAtMillis <= now
                        && disk.consumedThrough.getOrDefault(original.scheduleKey, -1L) == original.originalDueMillis, "Wrong cancellation history/cursor.");
                PersistentState expected = deferred.copy(); expected.pending.clear();
                expected.consumedThrough.put(original.scheduleKey, original.originalDueMillis); expected.history.add(completion.copy());
                require(projection(expected).equals(projection(disk)), "Cancellation changed unrelated state.");
                var client = BehaviorSupport.read("03-cancel-result.json", StudioSnapshot.class); assertClient(client, disk);
                require(client.message().equals(BehaviorSupport.CANCELLED), "Wrong native cancellation reply.");
                cancelled = disk.copy(); cancelledHash = BehaviorSupport.hash(statePath);
                cancelledTick = server.overworld().getGameTime(); watchNanos = System.nanoTime();
                proof("03-cancel-proof.json", "Explicit native cancellation persisted one CANCELLED history entry and consumed cursor, with unchanged enabled configuration.", deferred, disk, client);
                check("native-cancellation-durable", "Pending occurrence removed once; durable CANCELLED identity and cursor agree with the native response.");
                write("RUNNING", "Cancellation persisted; waiting for real deadlines.");
            }
            if (cancelled != null) {
                maxWatchGapMillis = Math.max(maxWatchGapMillis, gap);
                require(gap >= 0 && gap < 10_000, "Large observer/tick gap makes the real-time cancellation check inconclusive.");
                require(server.isRunning() && !nativeStop && projection(cancelled).equals(projection(disk))
                        && cancelledHash.equals(BehaviorSupport.hash(statePath)), "Cancelled state changed or an unexpected stop began.");
                if (originalObservedMillis == 0 && now >= plan.dueMillis()) originalObservedMillis = now;
                if (!deadlinesPassed && now >= plan.observeUntilMillis()) {
                    long ticks = server.overworld().getGameTime() - cancelledTick;
                    require(originalObservedMillis >= plan.dueMillis() && ticks >= 200 && now >= plan.deferredDueMillis() + 5_000,
                            "Insufficient observation of original and deferred deadlines.");
                    Map<String, Object> proof = new LinkedHashMap<>();
                    proof.put("status", "PASS"); proof.put("scope", "Real elapsed time in one dedicated boot. No clock injection, reload or restart; no screenshot for server assertions.");
                    proof.put("plan", plan); proof.put("originalDeadlineObservedUtc", Instant.ofEpochMilli(originalObservedMillis).toString());
                    proof.put("deferredDeadlineObservedUtc", Instant.ofEpochMilli(now).toString());
                    proof.put("monotonicWatchSeconds", (System.nanoTime() - watchNanos) / 1_000_000_000.0);
                    proof.put("worldTicksDuringWatch", ticks); proof.put("maxPollGapMillis", maxWatchGapMillis);
                    proof.put("serverAlive", true); proof.put("pid", PID); proof.put("bootId", BOOT);
                    proof.put("stateSha256Before", cancelledHash); proof.put("stateSha256After", BehaviorSupport.hash(statePath));
                    proof.put("finalState", disk); signal("04-deadlines-proof.json", proof); REPORT.put("deadlineProof", proof);
                    deadlinesPassed = true; check("cancelled-deadlines-no-stop", "Same live server passed original and deferred deadlines with no pending run, unchanged CANCELLED state and no shutdown guard.");
                    write("RUNNING", "Both cancelled deadlines passed; awaiting native Refresh.");
                }
                if (deadlinesPassed && !verified && exists("04-client-after-deadlines.json")) {
                    assertClient(BehaviorSupport.read("04-client-after-deadlines.json", StudioSnapshot.class), disk);
                    verified = true; signal("server-pass.json", Map.of("status", "PASS", "verifiedNativeMutations", 3, "serverAlive", true, "bootId", BOOT));
                    write("RUNNING", "Save, deferral, cancel and post-deadline native Refresh verified.");
                }
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize(MinecraftServer current) throws Exception {
        server = current; started = System.currentTimeMillis();
        statePath = server.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
        REPORT.put("pid", PID); REPORT.put("bootId", BOOT); REPORT.put("loadedArtifact", BehaviorSupport.artifact());
        REPORT.put("checks", CHECKS); REPORT.put("nativeCommands", COMMANDS); REPORT.put("screenshots", List.of());
        REPORT.put("scope", "Headless read-only disk/live-state/lifecycle evidence: no screenshot. No host fixture or product-state mutation by the observer.");
        PersistentState value = disk(); sameMemory(value);
        require(server.isDedicatedServer() && !value.config.enabled && value.config.revision == 0 && value.pending.isEmpty(), "Dedicated fixture must be fresh and inactive.");
        REPORT.put("freshState", value); initialized = true; write("RUNNING", "Read-only observer ready.");
        signal("server-ready.json", Map.of("ready", true, "pid", PID, "bootId", BOOT));
    }
    private static PersistentState disk() throws Exception {
        PersistentState value = BehaviorSupport.JSON.fromJson(Files.readString(statePath), PersistentState.class);
        value.validate(); return value;
    }
    private static JsonObject projection(PersistentState value) {
        JsonObject result = BehaviorSupport.JSON.toJsonTree(value).getAsJsonObject();
        result.remove("highWaterMillis"); // A normal clock cursor is not a mutation under test.
        return result;
    }
    private static void assertConfig(PersistentState value) {
        var config = value.config;
        require(config.enabled && config.revision == 1 && config.zoneId.equals("UTC") && config.warningSeconds.isEmpty()
                && config.maxDeferralMinutes == 1 && config.maxDeferrals == 1 && config.allowCancel && config.schedules.size() == 1,
                "Approved behavior configuration differs.");
        var schedule = config.schedules.getFirst();
        require(schedule.name.equals(BehaviorSupport.NAME) && schedule.reason.equals(BehaviorSupport.REASON) && schedule.enabled
                && schedule.kind == ScheduleSpec.Kind.ONCE && schedule.date.equals(plan.date()) && schedule.time.equals(plan.time()), "Native one-off differs.");
        require(value.shutdownGuard.isEmpty() && value.pausedReason.isEmpty() && value.pending.stream().allMatch(p -> p.warnedSeconds.isEmpty()), "Unexpected stop guard, inhibition or warning.");
        if (saved != null) require(BehaviorSupport.JSON.toJsonTree(config).equals(BehaviorSupport.JSON.toJsonTree(saved.config)), "Occurrence control changed the approved configuration.");
    }
    private static void sameMemory(PersistentState disk) {
        var live = StudioService.get(server).engine().status();
        require(BehaviorSupport.JSON.toJsonTree(live.config()).equals(BehaviorSupport.JSON.toJsonTree(disk.config))
                && live.occurrences().size() == disk.pending.size() && !live.clockPaused(), "Live/durable config, count or clock differs.");
        if (disk.config.enabled) require(live.health().startsWith("Active.") && StudioService.get(server).snapshot("", false).status().startsWith("Active."), "Enabled scheduler is inhibited or unhealthy.");
        for (var p : disk.pending) {
            var actual = live.occurrences().stream().filter(o -> o.occurrenceId().equals(p.occurrenceId)).findFirst().orElseThrow();
            require(actual.scheduleId().equals(p.scheduleId) && actual.originalDue().toEpochMilli() == p.originalDueMillis
                    && actual.due().toEpochMilli() == p.dueMillis && actual.deferrals() == p.deferrals
                    && actual.deferredMinutes() == p.deferredMinutes && actual.warnedSeconds().equals(p.warnedSeconds), "Live/durable occurrence differs.");
        }
    }
    private static void assertClient(StudioSnapshot client, PersistentState disk) {
        require(!client.denied() && !client.error() && client.status().startsWith("Active.")
                && BehaviorSupport.JSON.toJsonTree(client.config()).equals(BehaviorSupport.JSON.toJsonTree(disk.config))
                && client.occurrences().size() == disk.pending.size(), "Authoritative reply differs from durable state.");
        for (var p : disk.pending) {
            var o = client.occurrences().stream().filter(v -> v.occurrenceId().equals(p.occurrenceId)).findFirst().orElseThrow();
            require(o.scheduleId().equals(p.scheduleId) && Instant.parse(o.originalDue()).toEpochMilli() == p.originalDueMillis
                    && Instant.parse(o.due()).toEpochMilli() == p.dueMillis && o.deferrals() == p.deferrals && o.deferredMinutes() == p.deferredMinutes,
                    "Actual server reply has different occurrence values.");
        }
    }
    private static void proof(String name, String scope, PersistentState before, PersistentState after, StudioSnapshot client) throws Exception {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("status", "PASS"); result.put("scope", scope + " Read-only server proof; no screenshot.");
        result.put("before", before); result.put("after", after); result.put("serverReply", client);
        result.put("stateFileSha256", BehaviorSupport.hash(statePath)); result.put("utc", Instant.now().toString());
        signal(name, result);
    }
    private static void command(CommandEvent event) {
        if (!initialized || failed) return;
        try {
            if (!(event.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer)) return;
            String text = event.getParseResults().getReader().getString();
            require(List.of("restartstudio", "stop").contains(text), "Unexpected command; reload and clock changes are outside this check.");
            COMMANDS.add(Map.of("command", text, "utc", Instant.now().toString()));
            if (text.equals("stop")) { require(verified && exists("client-complete.json"), "Stop before native behavior verification."); nativeStop = true; }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (failed) return;
        try {
            require(nativeStop && verified, "Unexpected automatic stop or incomplete behavior check.");
            PersistentState value = disk(); sameMemory(value); assertConfig(value);
            require(cancelledHash.equals(BehaviorSupport.hash(statePath)), "Cancelled state changed before normal stop.");
            atStop = projection(value); REPORT.put("finalState", value); REPORT.put("normalStopObserved", true);
            stopping = true; write("RUNNING", "Native fixture stop entered normal shutdown.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            require(stopping && atStop.equals(projection(disk())) && cancelledHash.equals(BehaviorSupport.hash(statePath)), "Final durable state changed during normal stop.");
            REPORT.put("diskReadbackVerified", true); REPORT.put("verifiedNativeMutations", 3);
            write("PASS", "Exact beta.3 native save, deferral and cancel persisted; both real deadlines passed without stopping or recreating the occurrence.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static boolean exists(String name) { return Files.exists(BehaviorSupport.exchange().resolve(name)); }
    private static void signal(String name, Object value) throws Exception { BehaviorSupport.write(BehaviorSupport.exchange().resolve(name), value); }
    private static void require(boolean condition, String detail) { BehaviorSupport.require(condition, detail); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "detail", detail, "status", "PASS")); }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("updatedUtc", Instant.now().toString());
        BehaviorSupport.write(Path.of("evidence/server.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failed = true; failure.printStackTrace();
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
    }
}
