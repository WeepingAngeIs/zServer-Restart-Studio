package dev.anya.restartstudio.edges;

import com.google.gson.JsonObject;
import dev.anya.restartstudio.core.PersistentState;
import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.server.StudioService;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.ZoneId;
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

/** Read-only observation: no clock, engine mutation, state-file write or stop call. */
@Mod("restartstudio_edges")
public final class EdgeObserver {
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>(), COMMANDS = new ArrayList<>();
    private static final String BOOT = UUID.randomUUID().toString();
    private static final long PID = ProcessHandle.current().pid();
    private static MinecraftServer server;
    private static Path statePath;
    private static String phase;
    private static boolean initialized, failed, baselineWritten, stopping, nativeStop, reloadVerified;
    private static long bootMillis, reloadMillis, priorHighWater, lastPoll;
    private static EdgeSupport.Plan plan;
    private static PersistentState initial;
    private static JsonObject baseline, beforeReload, atStop;

    public EdgeObserver() {
        EdgeSupport.require(Boolean.getBoolean("restartstudio.edges") && "true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only.");
        NeoForge.EVENT_BUS.addListener(EdgeObserver::tick);
        NeoForge.EVENT_BUS.addListener(EdgeObserver::command);
        NeoForge.EVENT_BUS.addListener(EdgeObserver::stopping);
        NeoForge.EVENT_BUS.addListener(EdgeObserver::stopped);
    }
    private static void tick(ServerTickEvent.Post event) {
        if (failed || stopping) return;
        try {
            if (!initialized) initialize(event.getServer());
            long now = System.currentTimeMillis();
            if (now - lastPoll < 250) return;
            lastPoll = now;
            EdgeSupport.require(now - bootMillis < 600_000, "Observer deadline exceeded.");
            PersistentState disk = disk();
            sameMemory(disk);
            if (phase.equals("initial")) {
                if (!baselineWritten && exists("initial-client-ready.json")) {
                    plan = EdgeSupport.read("plan.json", EdgeSupport.Plan.class);
                    assertInitial(disk);
                    baseline = projection(disk); initial = disk.copy(); baselineWritten = true;
                    EdgeSupport.write(EdgeSupport.exchange().resolve("initial-server.json"), Map.of(
                            "pid", PID, "bootId", BOOT, "jvmZone", ZoneId.systemDefault().getId(), "state", disk,
                            "observedUtc", Instant.now().toString(), "stateFileSha256", EdgeSupport.hash(statePath)));
                    check("native-baseline", "Four real schedules in Asia/Kathmandu and one ten-minute native deferral were persisted with exact planned instants.");
                    write("RUNNING", "Approved baseline ready for normal stop before the real deadline.");
                }
                if (baselineWritten) {
                    EdgeSupport.require(now < plan.dueMillis(), "Initial process ran across the deadline; offline case is inconclusive.");
                    EdgeSupport.require(baseline.equals(projection(disk)), "Baseline changed before native stop.");
                }
            } else {
                assertResume(disk);
                EdgeSupport.require(baseline.equals(projection(disk)), "Resume semantic state changed unexpectedly.");
                if (reloadMillis > 0 && !reloadVerified) {
                    EdgeSupport.require(beforeReload.equals(projection(disk)) && disk.highWaterMillis >= reloadMillis
                            && disk.highWaterMillis >= priorHighWater, "Native reload did not retain the reconciled state.");
                    reloadVerified = true;
                    EdgeSupport.write(EdgeSupport.exchange().resolve("resume-reload-proof.json"), Map.of(
                            "status", "PASS", "historyCount", disk.history.size(), "pendingCount", disk.pending.size(),
                            "highWaterBefore", priorHighWater, "highWaterAfter", disk.highWaterMillis,
                            "scope", "Actual native reload after offline startup; no repeated completion or revived expired identity."));
                    check("reload-idempotence", "Native reload retained exactly three MISSED_OFFLINE records, the deferred identity and the next daily/weekly dates.");
                }
                if (reloadVerified && exists("resume-client-ready.json") && now - bootMillis >= 10_000) {
                    EdgeSupport.write(EdgeSupport.exchange().resolve("resume-server-pass.json"), Map.of(
                            "status", "PASS", "observedMillis", now - bootMillis, "serverAlive", server.isRunning(),
                            "historyCount", disk.history.size(), "pendingCount", disk.pending.size(),
                            "jvmZone", ZoneId.systemDefault().getId(), "scheduleZone", disk.config.zoneId));
                }
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize(MinecraftServer current) throws Exception {
        server = current; phase = EdgeSupport.phase(); bootMillis = System.currentTimeMillis();
        statePath = server.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
        REPORT.put("phase", phase); REPORT.put("pid", PID); REPORT.put("bootId", BOOT);
        REPORT.put("loadedArtifact", EdgeSupport.artifact()); REPORT.put("checks", CHECKS); REPORT.put("nativeCommands", COMMANDS);
        REPORT.put("screenshots", List.of()); REPORT.put("scope", "Headless read-only state/lifecycle evidence: no screenshot. Explicit test JVM launch, not a host supervisor.");
        REPORT.put("jvmZone", ZoneId.systemDefault().getId()); REPORT.put("javaRuntime", System.getProperty("java.runtime.version"));
        String expectedZone = phase.equals("initial") ? "Pacific/Honolulu" : "Pacific/Auckland";
        EdgeSupport.require(server.isDedicatedServer() && ZoneId.systemDefault().getId().equals(expectedZone), "Dedicated fixture timezone differs.");
        PersistentState disk = disk(); sameMemory(disk);
        if (phase.equals("initial")) {
            EdgeSupport.require(!disk.config.enabled && disk.config.revision == 0 && disk.pending.isEmpty(), "Fixture must be fresh and inactive.");
        } else {
            JsonObject previous = EdgeSupport.read("initial-server.json", JsonObject.class);
            EdgeSupport.require(previous.get("pid").getAsLong() != PID && !previous.get("bootId").getAsString().equals(BOOT), "Expected distinct game JVM/boot.");
            initial = EdgeSupport.JSON.fromJson(previous.get("state"), PersistentState.class);
            plan = EdgeSupport.read("plan.json", EdgeSupport.Plan.class);
            EdgeSupport.require(bootMillis >= plan.dueMillis() + 35_000 && bootMillis < plan.deferredMillis(), "Real restart is outside the required missed/original and future/deferred interval.");
            assertResume(disk); baseline = projection(disk);
            REPORT.put("startupState", disk); REPORT.put("priorPid", previous.get("pid").getAsLong());
            REPORT.put("elapsedPastOriginalDueMillis", bootMillis - plan.dueMillis());
            check("offline-real-process", "Distinct JVM started after the real original deadline plus 35 seconds, with no injected clock or persisted-state edits.");
            check("configured-zone-independent", "Asia/Kathmandu schedule instants survived Pacific/Honolulu to Pacific/Auckland JVM-zone change.");
            check("missed-oneoff-daily-weekly", "Exactly three expired identities became MISSED_OFFLINE; one-off disappeared, daily moved one local day and weekly moved one local week.");
            check("deferred-original-deadline", "The ten-minute deferred occurrence kept its identity, original/effective instants and counters although its original time passed offline.");
        }
        initialized = true;
        write("RUNNING", "Read-only observer ready.");
        EdgeSupport.write(EdgeSupport.exchange().resolve(phase + "-server-ready.json"), Map.of("ready", true, "pid", PID, "bootId", BOOT));
    }
    private static PersistentState disk() throws Exception {
        PersistentState value = EdgeSupport.JSON.fromJson(Files.readString(statePath), PersistentState.class);
        value.validate(); return value;
    }
    private static JsonObject projection(PersistentState value) {
        JsonObject result = EdgeSupport.JSON.toJsonTree(value).getAsJsonObject(); result.remove("highWaterMillis"); return result;
    }
    private static void sameMemory(PersistentState disk) {
        var live = StudioService.get(server).engine().status();
        EdgeSupport.require(EdgeSupport.JSON.toJsonTree(live.config()).equals(EdgeSupport.JSON.toJsonTree(disk.config))
                && live.occurrences().size() == disk.pending.size() && !live.clockPaused(), "Memory and disk config/count/clock differ.");
        if (disk.config.enabled) EdgeSupport.require(live.health().startsWith("Active.")
                && StudioService.get(server).snapshot("", false).status().startsWith("Active."), "Enabled scheduler is unexpectedly blocked or unhealthy.");
        for (var pending : disk.pending) {
            var actual = live.occurrences().stream().filter(p -> p.occurrenceId().equals(pending.occurrenceId)).findFirst().orElseThrow();
            EdgeSupport.require(actual.scheduleId().equals(pending.scheduleId) && actual.scheduleName().equals(pending.scheduleName)
                    && actual.originalDue().toEpochMilli() == pending.originalDueMillis && actual.due().toEpochMilli() == pending.dueMillis
                    && actual.deferrals() == pending.deferrals && actual.deferredMinutes() == pending.deferredMinutes
                    && actual.warnedSeconds().equals(pending.warnedSeconds), "Memory/disk occurrence differs.");
        }
    }
    private static void assertConfig(PersistentState value) {
        var config = value.config;
        EdgeSupport.require(config.enabled && config.revision == 1 && config.zoneId.equals(plan.zone())
                && config.warningSeconds.isEmpty() && config.schedules.size() == 4, "Approved fixture config differs.");
        for (var schedule : config.schedules) {
            EdgeSupport.require(schedule.enabled && schedule.time.equals(plan.time()), "Local schedule time/enabled differs.");
            if (schedule.name.equals(EdgeSupport.DAILY)) EdgeSupport.require(schedule.kind == ScheduleSpec.Kind.DAILY, "Daily kind differs.");
            else if (schedule.name.equals(EdgeSupport.WEEKLY)) EdgeSupport.require(schedule.kind == ScheduleSpec.Kind.WEEKLY && schedule.days.equals(List.of(plan.weekday())), "Weekly day/kind differs.");
            else EdgeSupport.require(List.of(EdgeSupport.ONCE, EdgeSupport.SURVIVOR).contains(schedule.name)
                    && schedule.kind == ScheduleSpec.Kind.ONCE && schedule.date.equals(plan.date()), "One-off date/kind differs.");
        }
        EdgeSupport.require(value.shutdownGuard.isEmpty() && value.pausedReason.isEmpty(), "Unexpected stop attempt or inhibition.");
        EdgeSupport.require(value.pending.stream().allMatch(p -> p.warnedSeconds.isEmpty()), "Unexpected warning ledger.");
    }
    private static void assertInitial(PersistentState value) {
        assertConfig(value);
        EdgeSupport.require(value.pending.size() == 4 && value.history.isEmpty() && value.consumedThrough.isEmpty(), "Initial occurrence set differs.");
        for (var pending : value.pending) {
            boolean survivor = pending.scheduleName.equals(EdgeSupport.SURVIVOR);
            EdgeSupport.require(pending.originalDueMillis == plan.dueMillis() && pending.dueMillis == (survivor ? plan.deferredMillis() : plan.dueMillis())
                    && pending.deferrals == (survivor ? 1 : 0) && pending.deferredMinutes == (survivor ? 10 : 0), "Initial UTC conversion or deferral differs.");
        }
    }
    private static void assertResume(PersistentState value) {
        assertConfig(value);
        EdgeSupport.require(EdgeSupport.JSON.toJsonTree(value.config).equals(EdgeSupport.JSON.toJsonTree(initial.config)), "Approved settings changed on restart.");
        EdgeSupport.require(value.pending.size() == 3 && value.history.size() == 3 && value.consumedThrough.size() == 3, "Offline reconciliation count differs.");
        for (var prior : initial.pending) {
            if (prior.scheduleName.equals(EdgeSupport.SURVIVOR)) {
                var current = value.pending.stream().filter(p -> p.occurrenceId.equals(prior.occurrenceId)).findFirst().orElseThrow();
                EdgeSupport.require(EdgeSupport.JSON.toJsonTree(current).equals(EdgeSupport.JSON.toJsonTree(prior)) && current.dueMillis > System.currentTimeMillis(), "Deferred future identity was changed or consumed.");
                EdgeSupport.require(!value.consumedThrough.containsKey(prior.scheduleKey), "Deferred survivor was marked consumed.");
                continue;
            }
            var history = value.history.stream().filter(h -> h.occurrenceId.equals(prior.occurrenceId)).toList();
            EdgeSupport.require(history.size() == 1 && history.getFirst().status.equals("MISSED_OFFLINE")
                    && history.getFirst().originalDueMillis == plan.dueMillis() && history.getFirst().recordedAtMillis >= plan.dueMillis() + 35_000,
                    "Missing, repeated or wrong offline completion.");
            EdgeSupport.require(value.consumedThrough.getOrDefault(prior.scheduleKey, -1L) == plan.dueMillis(), "Expired identity cursor differs.");
            var next = value.pending.stream().filter(p -> p.scheduleId.equals(prior.scheduleId)).toList();
            if (prior.scheduleName.equals(EdgeSupport.ONCE)) EdgeSupport.require(next.isEmpty(), "Expired one-off revived.");
            else {
                long due = prior.scheduleName.equals(EdgeSupport.DAILY) ? plan.nextDailyMillis() : plan.nextWeeklyMillis();
                EdgeSupport.require(next.size() == 1 && next.getFirst().originalDueMillis == due && next.getFirst().dueMillis == due
                        && !next.getFirst().occurrenceId.equals(prior.occurrenceId) && next.getFirst().deferrals == 0,
                        "Recurring next local date/identity differs.");
            }
        }
    }
    private static void command(CommandEvent event) {
        if (!initialized || failed) return;
        try {
            var source = event.getParseResults().getContext().getSource();
            if (!(source.getEntity() instanceof ServerPlayer)) return;
            String text = event.getParseResults().getReader().getString();
            COMMANDS.add(Map.of("command", text, "utc", Instant.now().toString()));
            if (text.equals("restartstudio reload")) {
                EdgeSupport.require(phase.equals("resume") && reloadMillis == 0, "Unexpected/repeated reload.");
                PersistentState value = disk(); beforeReload = projection(value); priorHighWater = value.highWaterMillis; reloadMillis = System.currentTimeMillis();
            }
            if (text.equals("stop")) {
                EdgeSupport.require(exists(phase + "-client-complete.json"), "Stop before native client completion.");
                nativeStop = true;
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (failed) return;
        try {
            EdgeSupport.require(nativeStop && (phase.equals("initial") ? baselineWritten : reloadVerified), "Unexpected automatic stop or incomplete phase.");
            PersistentState value = disk(); sameMemory(value);
            if (phase.equals("initial")) assertInitial(value); else assertResume(value);
            atStop = projection(value); REPORT.put("finalState", value); REPORT.put("normalStopObserved", true);
            stopping = true; write("RUNNING", "Native stop entered normal world-save/shutdown.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            EdgeSupport.require(stopping && atStop.equals(projection(disk())), "Final durable state changed during stop.");
            REPORT.put("diskReadbackVerified", true); write("PASS", "Offline/timezone edge phase completed through native stop.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static boolean exists(String name) { return Files.exists(EdgeSupport.exchange().resolve(name)); }
    private static void check(String name, String detail) { CHECKS.add(Map.of("name", name, "detail", detail, "status", "PASS")); }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("updatedUtc", Instant.now().toString());
        EdgeSupport.write(Path.of("evidence/server.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failed = true; failure.printStackTrace();
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
    }
}
