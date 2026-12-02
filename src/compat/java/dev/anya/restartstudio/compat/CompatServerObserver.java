package dev.anya.restartstudio.compat;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import dev.anya.restartstudio.core.FileStateStore;
import dev.anya.restartstudio.core.PersistentState;
import dev.anya.restartstudio.core.ScheduleSpec;
import dev.anya.restartstudio.core.SchedulerEngine;
import dev.anya.restartstudio.server.StudioService;
import java.io.IOException;
import java.io.PrintWriter;
import java.io.StringWriter;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import net.minecraft.server.MinecraftServer;
import net.minecraft.server.level.ServerPlayer;
import net.minecraft.world.level.storage.LevelResource;
import net.neoforged.fml.ModList;
import net.neoforged.neoforge.common.ModConfigSpec;
import net.neoforged.neoforge.common.NeoForge;
import net.neoforged.neoforge.event.CommandEvent;
import net.neoforged.neoforge.event.server.ServerStoppedEvent;
import net.neoforged.neoforge.event.server.ServerStoppingEvent;
import net.neoforged.neoforge.event.tick.ServerTickEvent;

/**
 * Read-only observer of the native operator workflow on a disposable dedicated server.
 * No command registration, scheduler mutation, artificial clock, save call or shutdown call.
 */
public final class CompatServerObserver {
    private static final String BOOT_ID = UUID.randomUUID().toString();
    private static final long PID = ProcessHandle.current().pid();
    private static final List<Map<String, Object>> CHECKS = new ArrayList<>();
    private static final List<Map<String, Object>> COMMANDS = new ArrayList<>();
    private static MinecraftServer server;
    private static Path evidence;
    private static Path exchange;
    private static Path stateFile;
    private static String phase = "uninitialized";
    private static String startedUtc;
    private static long startNanos;
    private static long lastPollNanos;
    private static boolean initialized;
    private static boolean failed;
    private static boolean stoppingObserved;
    private static boolean nativeStopReceived;
    private static boolean approvedObserved;
    private static boolean deferredObserved;
    private static boolean baselineWritten;
    private static boolean rejoinVerified;
    private static boolean seedObserved;
    private static boolean deadlineVerified;
    private static boolean disabledObserved;
    private static long reloadReceivedMillis;
    private static long reloadPreviousHighWater;
    private static long coexistenceDueMillis;
    private static String coexistenceInitialStateSha256;
    private static Map<String, Object> loadedArtifact = Map.of("verified", false);
    private static Map<String, Object> loadedServerStopper = Map.of("verified", false);
    private static JsonObject beforeReload;
    private static JsonObject baseline;
    private static JsonObject lastProjection;
    private static JsonObject stoppingProjection;
    private static JsonObject coexistenceGuard;
    private static JsonObject coexistenceSeed;
    private static JsonObject disabledProjection;

    private CompatServerObserver() { }

    public static void register() {
        NeoForge.EVENT_BUS.addListener(CompatServerObserver::tick);
        NeoForge.EVENT_BUS.addListener(CompatServerObserver::command);
        NeoForge.EVENT_BUS.addListener(CompatServerObserver::stopping);
        NeoForge.EVENT_BUS.addListener(CompatServerObserver::stopped);
    }

    private static void initialize(MinecraftServer current) throws Exception {
        server = current;
        evidence = Path.of("evidence").toAbsolutePath().normalize();
        Files.createDirectories(evidence);
        String configuredPhase = System.getProperty("restartstudio.compatPhase", "");
        CompatSupport.require(List.of("initial", "rejoin", "coexistence").contains(configuredPhase), "Unknown or missing compatibility phase");
        phase = configuredPhase;
        exchange = CompatSupport.exchange();
        Files.createDirectories(exchange);
        startedUtc = Instant.now().toString();
        startNanos = System.nanoTime();
        CompatSupport.require(current.isDedicatedServer(), "Compatibility observation requires an actual dedicated server");
        CompatSupport.require(!ModList.get().isLoaded("restartstudio_smoke"), "Old mutation-based smoke harness must not be loaded");
        loadedArtifact = CompatSupport.verifyArtifact();
        stateFile = current.getWorldPath(LevelResource.ROOT).resolve("serverrestartstudio/state.json");
        SchedulerEngine.Snapshot snapshot = snapshot();
        PersistentState disk = disk();
        assertSame(projection(snapshot), projection(disk), "Initial in-memory and persisted settings differ");
        lastProjection = projection(snapshot);
        check("frozen-artifact", "NeoForge's owning mod file matches the immutable production JAR and SHA-256.");
        check("dedicated-process", "Actual dedicated-server JVM observed; PID " + PID + ", boot " + BOOT_ID + ".");

        if (phase.equals("initial")) {
            CompatSupport.require(!ModList.get().isLoaded("serverstopper"), "Initial native persistence phase must not include ServerStopper");
            CompatSupport.require(!snapshot.config().enabled && snapshot.config().revision == 0
                            && snapshot.config().schedules.isEmpty() && snapshot.occurrences().isEmpty(),
                    "Initial compatibility world is not fresh and inactive");
            check("fresh-inactive", "Actual fresh dedicated-server state is inactive, revision zero, with no schedules or pending occurrences.");
        } else if (phase.equals("rejoin")) {
            CompatSupport.require(!ModList.get().isLoaded("serverstopper"), "Persistence rejoin phase must not include ServerStopper");
            JsonObject saved = readExchange("baseline-server.json");
            verifyPriorProcess(saved);
            baseline = saved.getAsJsonObject("projection").deepCopy();
            assertSame(baseline, lastProjection, "New server process did not restore the same approved deferred occurrence");
            assertInitialDeferred(snapshot);
            CompatSupport.require(snapshot.occurrences().getFirst().due().isAfter(Instant.now()), "Restored deferred occurrence is no longer in the future");
            rejoinVerified = true;
            check("new-process-persistence", "Distinct game JVM/boot restored the identical approved config, occurrence ID, original/effective due, deferral counters, and nonempty warning ledger.");
        } else {
            loadedServerStopper = verifyLoadedServerStopper();
            JsonObject saved = readExchange("coexistence-server-seed.json");
            verifyPriorProcess(saved);
            assertSame(saved.getAsJsonObject("projection"), lastProjection, "Coexistence process did not restore the natively approved seed");
            assertSame(saved.getAsJsonObject("guardProjection"), guardProjection(disk), "Coexistence startup unexpectedly changed the seed's semantic scheduling state");
            assertCoexistenceSeed(snapshot, false);
            coexistenceDueMillis = snapshot.occurrences().getFirst().due().toEpochMilli();
            CompatSupport.require(System.currentTimeMillis() < coexistenceDueMillis - 30_000,
                    "Coexistence process started too late to observe the first warning threshold; test is inconclusive");
            CompatSupport.require(StudioService.get(server).snapshot("", false).status().startsWith("Blocked: ServerStopper"),
                    "Actual Studio status does not report the installed scheduler conflict");
            coexistenceGuard = guardProjection(disk);
            coexistenceInitialStateSha256 = CompatSupport.sha256(stateFile);
            check("exact-serverstopper", "Loader-selected ServerStopper 1.0.5 file/digest, actual loaded config values and UTC fixture schedule verified.");
            check("gate-preconditions", "Previously natively approved enabled occurrence is still pending, with no delivered warnings; process started before due minus 30 seconds.");
        }
        initialized = true;
        write("RUNNING", "Ready for the real connected operator's native workflow.");
        Files.writeString(evidence.resolve("ready-" + phase + ".txt"), "READY " + phase + " " + BOOT_ID + "\n", StandardCharsets.UTF_8);
    }

    private static void tick(ServerTickEvent.Post event) {
        if (failed) return;
        try {
            if (!initialized) initialize(event.getServer());
            if (event.getServer() != server || stoppingObserved) return;
            long nowNanos = System.nanoTime();
            if (nowNanos - startNanos > 600_000_000_000L) throw new IllegalStateException("Compatibility observer exceeded ten minutes without a native completed stop");
            if (nowNanos - lastPollNanos < 250_000_000L) return;
            lastPollNanos = nowNanos;
            SchedulerEngine.Snapshot snapshot = snapshot();
            JsonObject observed = projection(snapshot);
            lastProjection = observed;
            if (phase.equals("initial")) observeInitial(snapshot, observed);
            else if (phase.equals("rejoin")) observeRejoin(snapshot, observed);
            else observeCoexistence(snapshot, observed);
        } catch (Throwable failure) { fail(failure); }
    }

    private static void observeInitial(SchedulerEngine.Snapshot snapshot, JsonObject observed) throws IOException {
        if (!approvedObserved && snapshot.config().enabled && snapshot.config().schedules.size() == 1 && snapshot.occurrences().size() == 1) {
            approvedObserved = true;
            check("approved-settings-observed", "Read-only observer saw an approved enabled schedule after the real client's native Save workflow.");
            write("RUNNING", "Approved native settings observed; awaiting native deferral and reload.");
        }
        if (!deferredObserved && snapshot.occurrences().size() == 1 && snapshot.occurrences().getFirst().deferrals() == 1) {
            assertInitialDeferred(snapshot);
            deferredObserved = true;
            check("native-deferral-observed", "Actual pending occurrence has one seven-minute deferral and warnedSeconds=[3600].");
            write("RUNNING", "Deferred occurrence observed; awaiting native reload.");
        }
        if (reloadReceivedMillis > 0 && !baselineWritten) {
            PersistentState disk = disk();
            assertSame(beforeReload, observed, "Native reload changed the approved config or semantic occurrence fields");
            assertSame(observed, projection(disk), "Native reload's persisted state differs from memory");
            CompatSupport.require(disk.highWaterMillis >= reloadReceivedMillis && disk.highWaterMillis > reloadPreviousHighWater,
                    "No successful reload checkpoint was observed after the native command");
            assertInitialDeferred(snapshot);
            baseline = observed.deepCopy();
            JsonObject record = exchangeRecord(baseline, disk);
            record.addProperty("nativeReloadReceivedUtc", Instant.ofEpochMilli(reloadReceivedMillis).toString());
            record.addProperty("stateFileSha256", CompatSupport.sha256(stateFile));
            CompatSupport.writeJson(exchange.resolve("baseline-server.json"), record);
            baselineWritten = true;
            check("native-reload-preserved", "Native /restartstudio reload rewrote its durable checkpoint without changing the full approved configuration, deferral, identity, deadlines or warning ledger.");
            write("RUNNING", "Server baseline captured after native reload; awaiting native /stop.");
        }
        if (baselineWritten) assertSame(baseline, observed, "Approved persistence baseline changed before the native stop");
    }

    private static void observeRejoin(SchedulerEngine.Snapshot snapshot, JsonObject observed) throws IOException {
        CompatSupport.require(rejoinVerified, "Rejoin state was not verified before client activity");
        if (observed.equals(baseline)) return;
        CompatSupport.require(Boolean.getBoolean("restartstudio.compatPrepareCoexistence"), "Unexpected settings change during persistence rejoin");
        if (snapshot.config().enabled && snapshot.config().schedules.size() == 1
                && snapshot.config().schedules.getFirst().name.equals("Hosted coexistence gate")) {
            assertCoexistenceSeed(snapshot, !seedObserved);
            assertSame(observed, projection(disk()), "Native coexistence seed was not persisted");
            coexistenceSeed = observed.deepCopy();
            if (!seedObserved) {
                seedObserved = true;
                check("native-coexistence-seed", "Real native Save approved a future one-off named Hosted coexistence gate with 30/10-second warnings and no deferral.");
                write("RUNNING", "Native coexistence seed observed; awaiting native /stop.");
            }
        } else {
            // The native editor may save a draft while inactive before applying an enabled
            // replacement. No final success or seed is claimed for intermediate revisions.
            write("RUNNING", "Observed an intermediate native edit while preparing optional coexistence.");
        }
    }

    private static void observeCoexistence(SchedulerEngine.Snapshot snapshot, JsonObject observed) throws IOException {
        if (!deadlineVerified) {
            PersistentState disk = disk();
            assertSame(coexistenceGuard, guardProjection(disk), "Studio scheduling state changed while ServerStopper should block its tick processing");
            assertSame(coexistenceGuard.getAsJsonObject("projection"), observed, "In-memory pending work changed during the coexistence gate");
            CompatSupport.require(server.isRunning(), "Server stopped before the coexistence observation deadline");
            if (System.currentTimeMillis() >= coexistenceDueMillis + 8_000) {
                CompatSupport.require(coexistenceInitialStateSha256.equals(CompatSupport.sha256(stateFile)), "Studio state file changed during the blocked interval");
                JsonObject checkpoint = exchangeRecord(observed, disk);
                checkpoint.addProperty("status", "PASS");
                checkpoint.addProperty("due", Instant.ofEpochMilli(coexistenceDueMillis).toString());
                checkpoint.addProperty("heldPastSeconds", (System.currentTimeMillis() - coexistenceDueMillis) / 1000);
                checkpoint.addProperty("serverAlive", server.isRunning());
                checkpoint.addProperty("stateFileSha256", coexistenceInitialStateSha256);
                checkpoint.add("loadedServerStopper", CompatSupport.GSON.toJsonTree(loadedServerStopper));
                checkpoint.addProperty("scope", "Read-only real-time observation: warning thresholds and deadline crossed with enabled pending work unchanged. No scheduler methods were invoked by the observer.");
                CompatSupport.writeJson(exchange.resolve("coexistence-deadline.json"), checkpoint);
                deadlineVerified = true;
                check("blocked-warning-and-deadline", "Real wall time passed both warning thresholds and due plus eight seconds; enabled pending identity, warning ledger, consumed cursors, history and shutdown guard stayed unchanged, and the server remained running.");
                write("RUNNING", "Coexistence deadline checkpoint passed; awaiting native disable and rejected re-enable.");
            }
            return;
        }
        if (!snapshot.config().enabled) {
            PersistentState disk = disk();
            assertSame(observed, projection(disk), "Native disable was not persisted");
            CompatSupport.require(snapshot.config().revision == coexistenceGuard.getAsJsonObject("projection").getAsJsonObject("config").get("revision").getAsLong() + 1,
                    "Unexpected extra approved revision during coexistence disable/re-enable rejection");
            CompatSupport.require(disk.shutdownGuard.isEmpty() && disk.pausedReason.isEmpty(), "Unexpected shutdown attempt after native disable");
            CompatSupport.require(snapshot.occurrences().isEmpty(), "Expired occurrence remained pending after native disable");
            if (!disabledObserved) {
                disabledProjection = observed.deepCopy();
                disabledObserved = true;
                check("native-disable-observed", "After the preserved deadline checkpoint, native Save approved inactive settings; expired work was consumed without a shutdown attempt.");
                write("RUNNING", "Native disable observed. Subsequent native enable attempt must leave this revision unchanged.");
            } else assertSame(disabledProjection, observed, "Server accepted an unexpected mutation after the native disable");
        } else {
            CompatSupport.require(!disabledObserved, "Studio was re-enabled despite the installed ServerStopper conflict");
            assertSame(coexistenceGuard.getAsJsonObject("projection"), observed, "Unexpected enabled-state mutation after the coexistence checkpoint");
        }
    }

    private static void command(CommandEvent event) {
        if (!initialized || failed || stoppingObserved) return;
        try {
            var source = event.getParseResults().getContext().getSource();
            if (source.getServer() != server || !(source.getEntity() instanceof ServerPlayer player)
                    || !player.getGameProfile().getName().equals("StudioOperator")) return;
            String text = event.getParseResults().getReader().getString().strip();
            if (text.startsWith("/")) text = text.substring(1);
            if (!List.of("restartstudio", "restartstudio status", "restartstudio reload", "stop").contains(text)) return;
            Map<String, Object> observation = new LinkedHashMap<>();
            observation.put("command", "/" + text);
            observation.put("actor", player.getGameProfile().getName());
            observation.put("receivedUtc", Instant.now().toString());
            observation.put("eventCancelledAtObservation", event.isCanceled());
            observation.put("meaning", "Observed before execution; lifecycle/state and real client response provide completion evidence.");
            COMMANDS.add(observation);
            CompatSupport.require(!event.isCanceled(), "Required native compatibility command was already cancelled");
            if (text.equals("restartstudio reload") && phase.equals("initial")) {
                CompatSupport.require(source.hasPermission(2), "Native reload actor lacks permission");
                SchedulerEngine.Snapshot snapshot = snapshot();
                assertInitialDeferred(snapshot);
                beforeReload = projection(snapshot);
                reloadPreviousHighWater = disk().highWaterMillis;
                reloadReceivedMillis = System.currentTimeMillis();
            }
            if (text.equals("stop")) {
                CompatSupport.require(source.hasPermission(4), "Native /stop actor lacks operator level four");
                nativeStopReceived = true;
            }
            write("RUNNING", "Observed native operator command: /" + text);
        } catch (Throwable failure) { fail(failure); }
    }

    private static void stopping(ServerStoppingEvent event) {
        if (!initialized || event.getServer() != server || failed) return;
        try {
            CompatSupport.require(nativeStopReceived, "Server began stopping without the required native operator /stop");
            SchedulerEngine.Snapshot snapshot = snapshot();
            stoppingProjection = projection(snapshot);
            PersistentState disk = disk();
            assertSame(stoppingProjection, projection(disk), "Persisted projection differs before normal server shutdown");
            if (phase.equals("initial")) {
                CompatSupport.require(baselineWritten, "Native initial stop occurred before a successful deferred reload baseline");
                assertSame(baseline, stoppingProjection, "Initial baseline changed before native stop");
            } else if (phase.equals("rejoin")) {
                CompatSupport.require(rejoinVerified, "New-process state was not verified");
                if (Boolean.getBoolean("restartstudio.compatPrepareCoexistence")) {
                    assertCoexistenceSeed(snapshot, false);
                    CompatSupport.require(seedObserved, "No approved native coexistence seed was observed");
                    CompatSupport.require(snapshot.occurrences().getFirst().due().toEpochMilli() > System.currentTimeMillis() + 30_000,
                            "Coexistence seed is too close to its first warning threshold to restart meaningfully");
                    assertSame(coexistenceSeed, stoppingProjection, "Native coexistence seed changed before stop");
                    JsonObject seed = exchangeRecord(stoppingProjection, disk);
                    seed.addProperty("due", snapshot.occurrences().getFirst().due().toString());
                    seed.addProperty("secondsRemainingAtStop", Duration.between(Instant.now(), snapshot.occurrences().getFirst().due()).getSeconds());
                    CompatSupport.writeJson(exchange.resolve("coexistence-server-seed.json"), seed);
                } else assertSame(baseline, stoppingProjection, "Deferred baseline changed during rejoin");
            } else {
                CompatSupport.require(deadlineVerified && disabledObserved, "Coexistence stopped before the real deadline gate and native disable checks");
                assertSame(disabledProjection, stoppingProjection, "Rejected native re-enable changed the approved disabled settings");
            }
            CompatSupport.require(disk.shutdownGuard.isEmpty(), "Native stop unexpectedly became a scheduler-initiated shutdown");
            stoppingObserved = true;
            check("native-stop-begun", "Minecraft began its normal stopping lifecycle after the real operator's /stop; observer invoked no save/shutdown methods.");
            write("RUNNING", "Normal native stop is in progress; final disk readback pending.");
        } catch (Throwable failure) { fail(failure); }
    }

    private static void stopped(ServerStoppedEvent event) {
        if (event.getServer() != server || failed) return;
        try {
            CompatSupport.require(initialized && stoppingObserved && nativeStopReceived, "Normal native stop lifecycle was not observed");
            PersistentState persisted = disk();
            assertSame(stoppingProjection, projection(persisted), "Final disk readback lost approved settings or occurrence semantics");
            lastProjection = projection(persisted);
            check("disk-readback-after-stop", "ServerStopped lifecycle completed and disk readback matches the final approved semantic projection. Orchestrator separately checks process exit status.");
            write("PASS", "Read-only native compatibility observation complete; no host supervision or automatic relaunch claim.");
        } catch (Throwable failure) { fail(failure); }
    }

    private static void assertInitialDeferred(SchedulerEngine.Snapshot snapshot) {
        var config = snapshot.config();
        CompatSupport.require(config.enabled && config.zoneId.equals("UTC") && config.schedules.size() == 1
                        && config.schedules.getFirst().kind == ScheduleSpec.Kind.ONCE && config.schedules.getFirst().enabled
                        && config.warningSeconds.equals(List.of(3600, 60)) && config.maxDeferralMinutes == 15 && config.maxDeferrals == 2,
                "Initial native schedule does not match the agreed compatibility fixture");
        CompatSupport.require(snapshot.occurrences().size() == 1, "Expected exactly one pending native occurrence");
        var occurrence = snapshot.occurrences().getFirst();
        CompatSupport.require(occurrence.deferrals() == 1 && occurrence.deferredMinutes() == 7
                        && occurrence.due().equals(occurrence.originalDue().plusSeconds(7 * 60))
                        && occurrence.warnedSeconds().equals(List.of(3600)),
                "Native deferral or the nonempty delivered-warning ledger differs from the required fixture");
    }

    private static void assertCoexistenceSeed(SchedulerEngine.Snapshot snapshot, boolean requireInitialHeadroom) {
        var config = snapshot.config();
        CompatSupport.require(config.enabled && config.zoneId.equals("UTC") && config.schedules.size() == 1
                        && config.schedules.getFirst().kind == ScheduleSpec.Kind.ONCE && config.schedules.getFirst().enabled
                        && config.schedules.getFirst().name.equals("Hosted coexistence gate") && config.warningSeconds.equals(List.of(30, 10)),
                "Coexistence seed does not match the natively approved one-off fixture");
        CompatSupport.require(snapshot.occurrences().size() == 1, "Coexistence requires a real pending enabled occurrence");
        var occurrence = snapshot.occurrences().getFirst();
        CompatSupport.require(occurrence.deferrals() == 0 && occurrence.deferredMinutes() == 0
                        && occurrence.originalDue().equals(occurrence.due()) && occurrence.warnedSeconds().isEmpty(),
                "Coexistence seed was deferred or already processed a warning");
        if (requireInitialHeadroom) CompatSupport.require(occurrence.due().toEpochMilli() > System.currentTimeMillis() + 120_000,
                "Natively approved coexistence seed lacks two minutes of restart headroom");
    }

    private static Map<String, Object> verifyLoadedServerStopper() throws Exception {
        Map<String, Object> artifact = CompatSupport.verifyServerStopper();
        JsonObject fixture = readExchange("serverstopper-fixture.json");
        CompatSupport.require(CompatSupport.SERVERSTOPPER_SHA256.equals(fixture.get("sha256").getAsString()), "ServerStopper fixture provenance hash differs");
        Class<?> configClass = Class.forName("com.w0wk1d.serverstopper.ServerStopperConfig");
        Object timesField = configClass.getField("STOP_TIMES").get(null);
        Object warningsField = configClass.getField("WARNING_SECONDS").get(null);
        CompatSupport.require(timesField instanceof ModConfigSpec.ConfigValue<?> && warningsField instanceof ModConfigSpec.ConfigValue<?>, "ServerStopper public config field types differ");
        Object times = ((ModConfigSpec.ConfigValue<?>) timesField).get();
        Object warnings = ((ModConfigSpec.ConfigValue<?>) warningsField).get();
        assertSame(fixture.get("stopTimes"), CompatSupport.GSON.toJsonTree(times), "Actual loaded ServerStopper stop times differ from the disposable fixture");
        assertSame(fixture.get("warningSeconds"), CompatSupport.GSON.toJsonTree(warnings), "Actual loaded ServerStopper warning times differ from the disposable fixture");
        CompatSupport.require(fixture.getAsJsonArray("stopTimes").size() == 1 && fixture.getAsJsonArray("warningSeconds").size() == 0, "ServerStopper fixture must have one distant stop and no warnings");
        String zone = ZoneId.systemDefault().getId();
        CompatSupport.require("UTC".equals(fixture.get("jvmTimezone").getAsString()), "ServerStopper fixture must explicitly identify UTC");
        CompatSupport.require(zone.equals("UTC") || zone.equals("Etc/UTC"), "ServerStopper compatibility JVM must use UTC, not " + zone);
        LocalTime targetTime = LocalTime.parse(fixture.getAsJsonArray("stopTimes").get(0).getAsString());
        var now = Instant.now().atZone(ZoneOffset.UTC);
        var target = now.toLocalDate().atTime(targetTime).atZone(ZoneOffset.UTC);
        if (!target.isAfter(now)) target = target.plusDays(1);
        long secondsAway = Duration.between(now, target).getSeconds();
        CompatSupport.require(secondsAway > 5 * 3600 && secondsAway < 7 * 3600, "ServerStopper fixture stop is not safely approximately six hours in the future");
        Map<String, Object> result = new LinkedHashMap<>(artifact);
        result.put("actualStopTimes", times);
        result.put("actualWarningSeconds", warnings);
        result.put("jvmTimezone", zone);
        result.put("nextOwnStopUtc", target.toInstant().toString());
        result.put("actualConfigVerified", true);
        return result;
    }

    private static SchedulerEngine.Snapshot snapshot() { return StudioService.get(server).engine().status(); }

    private static PersistentState disk() throws IOException {
        PersistentState state = new FileStateStore(stateFile).load();
        CompatSupport.require(state != null, "Production persisted settings file is missing");
        return state;
    }

    private static JsonObject projection(SchedulerEngine.Snapshot snapshot) {
        JsonObject result = new JsonObject();
        result.add("config", CompatSupport.GSON.toJsonTree(snapshot.config()));
        JsonArray pending = new JsonArray();
        for (var item : snapshot.occurrences()) pending.add(occurrence(item.occurrenceId(), item.scheduleId(), item.scheduleName(), item.reason(),
                item.originalDue().toString(), item.due().toString(), item.deferrals(), item.deferredMinutes(), item.warnedSeconds()));
        result.add("occurrences", pending);
        return result;
    }

    private static JsonObject projection(PersistentState state) {
        JsonObject result = new JsonObject();
        result.add("config", CompatSupport.GSON.toJsonTree(state.config));
        JsonArray pending = new JsonArray();
        state.pending.stream().sorted(Comparator.comparingLong((PersistentState.Pending item) -> item.dueMillis).thenComparing(item -> item.occurrenceId))
                .forEach(item -> pending.add(occurrence(item.occurrenceId, item.scheduleId, item.scheduleName, item.reason,
                        Instant.ofEpochMilli(item.originalDueMillis).toString(), Instant.ofEpochMilli(item.dueMillis).toString(),
                        item.deferrals, item.deferredMinutes, item.warnedSeconds)));
        result.add("occurrences", pending);
        return result;
    }

    private static JsonObject occurrence(String id, String scheduleId, String name, String reason, String originalDue,
                                         String due, int deferrals, int minutes, List<Integer> warned) {
        JsonObject value = new JsonObject();
        value.addProperty("occurrenceId", id);
        value.addProperty("scheduleId", scheduleId);
        value.addProperty("scheduleName", name);
        value.addProperty("reason", reason);
        value.addProperty("originalDue", originalDue);
        value.addProperty("due", due);
        value.addProperty("deferrals", deferrals);
        value.addProperty("deferredMinutes", minutes);
        value.add("warnedSeconds", CompatSupport.GSON.toJsonTree(warned));
        return value;
    }

    private static JsonObject guardProjection(PersistentState state) {
        JsonObject result = new JsonObject();
        result.add("projection", projection(state));
        result.add("consumedThrough", CompatSupport.GSON.toJsonTree(state.consumedThrough));
        result.add("history", CompatSupport.GSON.toJsonTree(state.history));
        result.addProperty("shutdownGuard", state.shutdownGuard);
        result.addProperty("pausedReason", state.pausedReason);
        return result;
    }

    private static JsonObject exchangeRecord(JsonObject projection, PersistentState disk) {
        JsonObject value = new JsonObject();
        value.addProperty("schema", 1);
        value.add("production", CompatSupport.GSON.toJsonTree(CompatSupport.production()));
        value.add("loadedArtifact", CompatSupport.GSON.toJsonTree(loadedArtifact));
        value.addProperty("phase", phase);
        value.addProperty("bootId", BOOT_ID);
        value.addProperty("pid", PID);
        value.addProperty("observedUtc", Instant.now().toString());
        value.add("projection", projection.deepCopy());
        value.add("guardProjection", guardProjection(disk));
        return value;
    }

    private static JsonObject readExchange(String file) throws IOException {
        Path path = exchange.resolve(file);
        CompatSupport.require(Files.isRegularFile(path) && Files.size(path) < 1_048_576, "Missing or oversized compatibility exchange file: " + file);
        JsonObject result = CompatSupport.GSON.fromJson(Files.readString(path), JsonObject.class);
        CompatSupport.require(result != null, "Empty compatibility exchange file: " + file);
        return result;
    }

    private static void verifyPriorProcess(JsonObject record) {
        CompatSupport.require(CompatSupport.FROZEN_SHA256.equals(record.getAsJsonObject("production").get("sha256").getAsString()), "Prior process baseline targets a different production artifact");
        CompatSupport.require(!BOOT_ID.equals(record.get("bootId").getAsString()) && PID != record.get("pid").getAsLong(), "Compatibility restart did not use a distinct game JVM/boot");
    }

    private static void assertSame(JsonElement expected, JsonElement actual, String message) {
        CompatSupport.require(expected != null && expected.equals(actual), message);
    }

    private static void check(String name, String detail) {
        CHECKS.add(Map.of("name", name, "status", "PASS", "detail", detail, "observedUtc", Instant.now().toString()));
    }

    private static void write(String status, String detail) throws IOException {
        if (evidence == null) return;
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("schema", 1);
        result.put("status", status);
        result.put("phase", phase);
        result.put("production", CompatSupport.production());
        result.put("loadedArtifact", loadedArtifact);
        result.put("loadedServerStopper", loadedServerStopper);
        result.put("pid", PID);
        result.put("bootId", BOOT_ID);
        result.put("processStartedUtc", startedUtc);
        result.put("updatedUtc", Instant.now().toString());
        result.put("scope", "Headless read-only observer of an actual disposable Minecraft 1.21.1 / NeoForge 21.1.249 dedicated server; client UI evidence is separate.");
        result.put("detail", detail);
        result.put("checks", CHECKS);
        result.put("nativeCommands", COMMANDS);
        result.put("lastProjection", lastProjection);
        result.put("nativeStopReceived", nativeStopReceived);
        result.put("normalStoppingObserved", stoppingObserved);
        result.put("coexistenceDeadlineCheckpointPassed", deadlineVerified);
        result.put("hostRelaunchVerified", false);
        result.put("restartScope", "The CI orchestrator explicitly starts each new disposable process. No PufferPanel or supervisor behavior is represented.");
        result.put("screenshots", List.of());
        CompatSupport.writeJson(evidence.resolve("server-" + phase + ".json"), result);
    }

    private static void fail(Throwable failure) {
        if (failed) return;
        failed = true;
        failure.printStackTrace();
        try {
            if (evidence == null) {
                evidence = Path.of("evidence").toAbsolutePath().normalize();
                Files.createDirectories(evidence);
            }
            StringWriter stack = new StringWriter();
            failure.printStackTrace(new PrintWriter(stack));
            write("FAIL", stack.toString());
            Files.writeString(evidence.resolve("ready-" + phase + ".error.txt"), failure.toString() + "\n", StandardCharsets.UTF_8);
        } catch (Exception reportingFailure) { reportingFailure.printStackTrace(); }
        // Never force-save, halt, change a config or mutate a scheduler to make a test pass.
    }
}
