package dev.anya.restartstudio.warning;

import com.google.gson.JsonObject;
import dev.anya.restartstudio.core.PersistentState;
import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.net.StudioNetwork;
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

/** Read-only observer: no sink replacement, clock injection, request packet or state-file mutation. */
@Mod("restartstudio_warning")
public final class WarningObserver {
    private static final Map<String, Object> REPORT = new LinkedHashMap<>();
    private static final List<Map<String, Object>> COMMANDS = new ArrayList<>();
    private static final String BOOT = UUID.randomUUID().toString();
    private static final long PID = ProcessHandle.current().pid();
    private static MinecraftServer server;
    private static Path statePath;
    private static boolean initialized, failed, stopping, nativeStop, verified;
    private static long started, previousPollMillis, previousUnwarnedMillis, maxPollGapMillis, cancelledAtMillis, watchNanos, cancelledTick;
    private static String cancelledHash;
    private static WarningSupport.Plan plan;
    private static PersistentState approved, warned, cancelled;
    public WarningObserver() {
        require(Boolean.getBoolean("restartstudio.warning") && "true".equals(System.getenv("GITHUB_ACTIONS")), "Hosted fixture only.");
        NeoForge.EVENT_BUS.addListener(WarningObserver::tick);
        NeoForge.EVENT_BUS.addListener(WarningObserver::command);
        NeoForge.EVENT_BUS.addListener(WarningObserver::stopping);
        NeoForge.EVENT_BUS.addListener(WarningObserver::stopped);
    }
    private static void tick(ServerTickEvent.Post event) {
        if (failed || stopping || nativeStop) return;
        try {
            if (!initialized) initialize(event.getServer());
            long now = System.currentTimeMillis();
            require(now - started < 600_000, "Observer timeout.");
            PersistentState value = disk(); sameMemory(value);
            if (approved == null && exists("01-approved-result.json")) {
                plan = WarningSupport.read("plan.json", WarningSupport.Plan.class); assertConfig(value);
                require(value.pending.size() == 1 && value.pending.getFirst().warnedSeconds.isEmpty()
                        && value.history.isEmpty() && value.consumedThrough.isEmpty(), "One unwarned future occurrence required.");
                var pending = value.pending.getFirst();
                require(pending.originalDueMillis == plan.dueMillis() && pending.dueMillis == plan.dueMillis()
                        && pending.deferrals == 0 && pending.deferredMinutes == 0 && now < plan.warningMillis(), "Wrong setup or late approval.");
                assertReply(WarningSupport.read("01-approved-result.json", StudioSnapshot.class), value);
                approved = value.copy(); previousUnwarnedMillis = now;
                List<Map<String, Object>> recipients = new ArrayList<>();
                require(server.getPlayerList().getPlayers().size() == 2, "Exactly two intended recipients required.");
                for (var player : server.getPlayerList().getPlayers()) {
                    String role = player.getGameProfile().getName().equals("StudioOperator") ? "operator" : "witness";
                    require(StudioNetwork.companion(player), "Recipient lacks the exact candidate's announcement channel.");
                    require(StudioService.authorized(player) == role.equals("operator"), "Unexpected recipient permission.");
                    recipients.add(Map.of("role", role, "operator", StudioService.authorized(player), "companionChannel", true));
                }
                REPORT.put("intendedRecipients", recipients);
                signal("01-approved-proof.json", Map.of("status", "PASS", "scope", "Native setup; headless disk/live evidence, no screenshot.",
                        "approved", approved, "plan", plan, "utc", Instant.ofEpochMilli(now).toString(), "intendedRecipients", recipients));
                write("RUNNING", "Native normal-template one-off approved; observing the actual scheduler.");
            }
            if (approved == null) return;
            require(now < plan.abortBeforeMillis(), "Reserved safety window reached; runner must end this failed disposable fixture before the deadline.");
            long gap = previousPollMillis == 0 ? 0 : now - previousPollMillis;
            maxPollGapMillis = Math.max(maxPollGapMillis, gap); previousPollMillis = now;
            require(gap >= 0 && gap < 2_000, "Clock jump or stalled observation makes timing inconclusive.");
            assertConfig(value);
            if (warned == null) {
                require(value.pending.size() == 1, "Occurrence disappeared before its warning.");
                var pending = value.pending.getFirst();
                if (pending.warnedSeconds.isEmpty()) {
                    previousUnwarnedMillis = now;
                    require(now < plan.warningMillis() + 1_000, "Configured 60-second warning did not occur during its intended countdown second.");
                } else {
                    require(pending.warnedSeconds.equals(List.of(60)), "Wrong or duplicated warning ledger.");
                    long sent = value.highWaterMillis, delay = sent - plan.warningMillis();
                    require(delay >= 0 && delay < 1_000 && (pending.dueMillis - sent + 999) / 1000 == 60,
                            "Scheduled warning missed its exact 60-second countdown window.");
                    PersistentState expected = approved.copy(); expected.pending.getFirst().warnedSeconds.add(60);
                    require(projection(expected).equals(projection(value)), "Warning changed unrelated scheduler state.");
                    warned = value.copy();
                    Map<String, Object> proof = new LinkedHashMap<>();
                    proof.put("status", "PASS"); proof.put("scope", "Actual scheduler ledger, disk and live engine; headless timing evidence with no screenshot.");
                    proof.put("configuredSeconds", 60); proof.put("dueMillis", plan.dueMillis()); proof.put("thresholdMillis", plan.warningMillis());
                    proof.put("warningCommitMillis", sent); proof.put("warningCommitUtc", Instant.ofEpochMilli(sent).toString());
                    proof.put("thresholdDelayMillis", delay); proof.put("actualCountdownSeconds", 60);
                    proof.put("lastUnwarnedPollMillis", previousUnwarnedMillis); proof.put("firstWarnedPollMillis", now);
                    proof.put("maxPollGapMillis", maxPollGapMillis); proof.put("before", approved); proof.put("after", warned);
                    proof.put("stateFileSha256", WarningSupport.hash(statePath));
                    signal("02-warning-timing-proof.json", proof); REPORT.put("warningTiming", proof);
                    write("RUNNING", "Actual scheduled warning persisted at the configured countdown second.");
                }
            }
            if (warned != null && cancelled == null && exists("03-cancel-result.json")) {
                require(value.pending.isEmpty() && value.history.size() == 1 && value.consumedThrough.size() == 1, "Cancellation did not consume exactly one occurrence.");
                var original = warned.pending.getFirst(); var history = value.history.getFirst();
                require(history.status.equals("CANCELLED") && history.occurrenceId.equals(original.occurrenceId)
                        && history.originalDueMillis == original.originalDueMillis
                        && value.consumedThrough.getOrDefault(original.scheduleKey, -1L) == original.originalDueMillis,
                        "Wrong cancellation identity/history/cursor.");
                require(plan.dueMillis() - history.recordedAtMillis >= 30_000, "Cancellation has insufficient stop safety margin.");
                PersistentState expected = warned.copy(); expected.pending.clear(); expected.history.add(history.copy());
                expected.consumedThrough.put(original.scheduleKey, original.originalDueMillis);
                require(projection(expected).equals(projection(value)), "Cancellation changed unrelated settings.");
                assertReply(WarningSupport.read("03-cancel-result.json", StudioSnapshot.class), value);
                for (String role : List.of("operator", "witness")) {
                    var receipt = WarningSupport.read(role + "-warning-delivered.json", JsonObject.class);
                    require(receipt.get("text").getAsString().equals(WarningSupport.EXPECTED_TEXT)
                            && receipt.getAsJsonObject("rendered").get("matchingMessages").getAsInt() == 1
                            && receipt.get("receivedMillis").getAsLong() >= warned.highWaterMillis
                            && receipt.get("receivedMillis").getAsLong() < history.recordedAtMillis
                            && exists(role + "-warning-captured.json"), "Recipient lacks one real rendered warning before cancellation.");
                }
                cancelled = value.copy(); cancelledHash = WarningSupport.hash(statePath);
                cancelledAtMillis = now; cancelledTick = server.overworld().getGameTime(); watchNanos = System.nanoTime();
                Map<String, Object> proof = new LinkedHashMap<>();
                proof.put("status", "PASS"); proof.put("scope", "Native cancel after both real recipients rendered the warning; read-only disk proof, no screenshot.");
                proof.put("before", warned); proof.put("after", cancelled); proof.put("stateFileSha256", cancelledHash);
                proof.put("cancelledAtMillis", history.recordedAtMillis); proof.put("millisecondsBeforeStop", plan.dueMillis() - history.recordedAtMillis);
                signal("03-cancel-proof.json", proof); REPORT.put("cancellation", proof);
                write("RUNNING", "Cancellation persisted with both recipients' warning evidence; observing duplicate-free continuation.");
            }
            if (cancelled != null) {
                require(cancelledHash.equals(WarningSupport.hash(statePath)) && projection(cancelled).equals(projection(value))
                        && server.isRunning() && server.getPlayerList().getPlayers().size() == 2, "Cancelled state or connected fixture changed unexpectedly.");
                if (!verified && now - cancelledAtMillis >= 10_000 && exists("operator-final-count.json") && exists("witness-final-count.json")) {
                    for (String role : List.of("operator", "witness")) {
                        var counts = WarningSupport.read(role + "-final-count.json", JsonObject.class);
                        require(counts.get("announcements").getAsInt() == 1 && counts.get("previews").getAsInt() == 0
                                && counts.getAsJsonObject("chat").get("matchingMessages").getAsInt() == 1, "Duplicate/missing recipient message.");
                    }
                    Map<String, Object> proof = new LinkedHashMap<>();
                    proof.put("status", "PASS"); proof.put("scope", "One warning per intended recipient, native cancellation and ten seconds of same-boot continuation. No scheduled stop/restart or host claim.");
                    proof.put("pid", PID); proof.put("bootId", BOOT); proof.put("serverAlive", server.isRunning());
                    proof.put("watchSecondsAfterCancel", (System.nanoTime() - watchNanos) / 1_000_000_000.0);
                    proof.put("worldTicksAfterCancel", server.overworld().getGameTime() - cancelledTick);
                    proof.put("millisecondsBeforeFormerStop", plan.dueMillis() - now); proof.put("stateSha256Before", cancelledHash);
                    proof.put("stateSha256After", WarningSupport.hash(statePath)); proof.put("finalState", value);
                    signal("04-single-delivery-proof.json", proof); REPORT.put("postCancelObservation", proof);
                    verified = true; signal("server-pass.json", Map.of("status", "PASS", "serverAlive", true, "bootId", BOOT));
                    write("RUNNING", "Warning timing, both recipients and pre-stop cancellation verified.");
                }
            }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void initialize(MinecraftServer current) throws Exception {
        server = current; started = System.currentTimeMillis();
        statePath = server.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
        REPORT.put("pid", PID); REPORT.put("bootId", BOOT); REPORT.put("loadedArtifact", WarningSupport.artifact());
        REPORT.put("nativeCommands", COMMANDS); REPORT.put("screenshots", List.of());
        REPORT.put("scope", "Read-only authoritative scheduler, timing, disk and lifecycle observation. Headless logs/results; no screenshot.");
        PersistentState value = disk(); sameMemory(value);
        require(server.isDedicatedServer() && !value.config.enabled && value.config.revision == 0 && value.pending.isEmpty(), "Fresh inactive dedicated fixture required.");
        REPORT.put("freshState", value); initialized = true; write("RUNNING", "Read-only observer ready.");
        signal("server-ready.json", Map.of("ready", true, "pid", PID, "bootId", BOOT));
    }
    private static PersistentState disk() throws Exception {
        PersistentState value = WarningSupport.JSON.fromJson(Files.readString(statePath), PersistentState.class); value.validate(); return value;
    }
    private static JsonObject projection(PersistentState value) {
        JsonObject result = WarningSupport.JSON.toJsonTree(value).getAsJsonObject(); result.remove("highWaterMillis"); return result;
    }
    private static void assertConfig(PersistentState value) {
        var c = value.config;
        require(c.enabled && c.revision == 1 && c.zoneId.equals("UTC") && c.warningSeconds.equals(List.of(60)) && c.allowCancel
                && c.warningMessage.equals(WarningSupport.TEXT) && c.warningFallback.equals(WarningSupport.FALLBACK) && c.schedules.size() == 1,
                "Normal template, threshold or approved setting changed.");
        var schedule = c.schedules.getFirst();
        require(schedule.enabled && schedule.kind == ScheduleSpec.Kind.ONCE && schedule.name.equals(WarningSupport.NAME)
                && schedule.reason.equals(WarningSupport.REASON) && schedule.date.equals(plan.date()) && schedule.time.equals(plan.time()), "Wrong approved one-off.");
        require(value.pausedReason.isEmpty() && value.shutdownGuard.isEmpty(), "Unexpected inhibition or stop guard.");
        if (approved != null) require(WarningSupport.JSON.toJsonTree(c).equals(WarningSupport.JSON.toJsonTree(approved.config)), "Warning/cancel altered approved settings.");
    }
    private static void sameMemory(PersistentState value) {
        var live = StudioService.get(server).engine().status();
        require(WarningSupport.JSON.toJsonTree(live.config()).equals(WarningSupport.JSON.toJsonTree(value.config))
                && live.occurrences().size() == value.pending.size() && !live.clockPaused(), "Disk/live configuration or pending count differs.");
        if (value.config.enabled) require(live.health().startsWith("Active."), "Scheduler is not active.");
        for (var pending : value.pending) {
            var actual = live.occurrences().stream().filter(x -> x.occurrenceId().equals(pending.occurrenceId)).findFirst().orElseThrow();
            require(actual.due().toEpochMilli() == pending.dueMillis && actual.originalDue().toEpochMilli() == pending.originalDueMillis
                    && actual.warnedSeconds().equals(pending.warnedSeconds) && actual.deferrals() == 0 && actual.deferredMinutes() == 0, "Disk/live warning state differs.");
        }
    }
    private static void assertReply(StudioSnapshot reply, PersistentState value) {
        require(!reply.error() && !reply.denied() && reply.status().startsWith("Active.")
                && WarningSupport.JSON.toJsonTree(reply.config()).equals(WarningSupport.JSON.toJsonTree(value.config))
                && reply.occurrences().size() == value.pending.size(), "Native authoritative reply differs from disk.");
    }
    private static void command(CommandEvent event) {
        if (!initialized || failed) return;
        try {
            if (!(event.getParseResults().getContext().getSource().getEntity() instanceof ServerPlayer player)) return;
            String text = event.getParseResults().getReader().getString();
            require(player.getGameProfile().getName().equals("StudioOperator") && List.of("restartstudio", "stop").contains(text), "Unexpected command.");
            COMMANDS.add(Map.of("command", text, "utc", Instant.now().toString()));
            if (text.equals("stop")) { require(verified && exists("client-complete.json"), "Fixture stop occurred before completed warning proof."); nativeStop = true; }
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopping(ServerStoppingEvent event) {
        if (failed) return;
        try {
            require(nativeStop && verified && cancelledHash.equals(WarningSupport.hash(statePath)), "Unexpected scheduled stop or changed cancellation.");
            REPORT.put("finalState", disk()); REPORT.put("normalStopObserved", true); stopping = true;
            write("RUNNING", "Explicit fixture cleanup entered Minecraft's normal save/shutdown path.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static void stopped(ServerStoppedEvent event) {
        if (failed) return;
        try {
            require(stopping && cancelledHash.equals(WarningSupport.hash(statePath)), "Cancelled disk state changed during cleanup.");
            REPORT.put("diskReadbackVerified", true); write("PASS", "Exact beta.3 scheduled warning rendered once per recipient at 60 seconds, then cancelled before stop.");
        } catch (Throwable failure) { fail(failure); }
    }
    private static boolean exists(String name) { return Files.exists(WarningSupport.exchange().resolve(name)); }
    private static void signal(String name, Object value) throws Exception { WarningSupport.write(WarningSupport.exchange().resolve(name), value); }
    private static void require(boolean condition, String detail) { WarningSupport.require(condition, detail); }
    private static void write(String status, String detail) throws Exception {
        REPORT.put("status", status); REPORT.put("detail", detail); REPORT.put("updatedUtc", Instant.now().toString());
        WarningSupport.write(Path.of("evidence/server.json"), REPORT);
    }
    private static void fail(Throwable failure) {
        failed = true; failure.printStackTrace();
        try { write("FAIL", failure.toString()); } catch (Exception error) { error.printStackTrace(); }
    }
}
