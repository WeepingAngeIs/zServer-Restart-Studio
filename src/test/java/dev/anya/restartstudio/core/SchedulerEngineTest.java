package dev.anya.restartstudio.core;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class SchedulerEngineTest {
    @TempDir Path temporary;

    @Test
    void freshInstallIsInactiveAndStatusIsReadOnly() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:50:00Z");
        assertFalse(fixture.engine.config().enabled);
        int writes = fixture.store.writes;
        for (int index = 0; index < 5; index++) fixture.engine.status();
        assertEquals(writes, fixture.store.writes, "Opening/previewing a status must not persist or schedule anything");
        fixture.moveTo("2026-11-30T09:01:00Z");
        fixture.engine.tick();
        assertTrue(fixture.sink.warnings.isEmpty());
        assertTrue(fixture.sink.stops.isEmpty());
        assertTrue(fixture.engine.status().occurrences().isEmpty());
    }

    @Test
    void warningIsDurableAndDoesNotRepeatAfterReload() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:58:50Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.moveTo("2026-11-30T08:59:00Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
        assertEquals(60, fixture.sink.warnings.getFirst().secondsRemaining());
        assertTrue(fixture.store.disk.pending.getFirst().warnedSeconds.contains(60));
        fixture.engine.reload();
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
        fixture.moveTo("2026-11-30T08:59:10Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
    }

    @Test
    void warningCatchupIsOneMessageNotOnePerCrossedThreshold() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:35Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
        assertEquals(25, fixture.sink.warnings.getFirst().secondsRemaining());
        assertTrue(fixture.store.disk.pending.getFirst().warnedSeconds.containsAll(List.of(600, 300, 60)));
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
    }

    @Test
    void simultaneousSchedulesOnlyWarnOnceAndStopOnce() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning_a", "09:00"), daily("morning_b", "09:00"));
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
        fixture.moveTo("2026-11-30T09:00:00Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.stops.size());
        assertEquals(2, fixture.store.disk.history.stream().filter(item -> item.status.equals("STOP_ATTEMPTED")).count());
        assertEquals(2, fixture.sink.cursorCountAtStop, "All due identities must be durable before the first outward stop");
        assertEquals("PENDING", fixture.sink.guardAtStop);
        fixture.engine.tick();
        assertEquals(1, fixture.sink.stops.size());
    }

    @Test
    void successfulStopDoesNotRepeatAfterProcessRestartOrClockRollback() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.moveTo("2026-11-30T09:00:00Z");
        fixture.engine.tick();
        assertEquals("REQUESTED", fixture.store.disk.shutdownGuard);
        fixture.moveTo("2026-11-30T08:55:00Z");
        fixture.restart();
        fixture.engine.tick();
        assertTrue(fixture.engine.status().clockPaused());
        fixture.moveTo("2026-11-30T09:00:01Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.stops.size());
        assertEquals(Instant.parse("2026-12-01T09:00:00Z"), fixture.engine.status().occurrences().getFirst().due());
    }

    @Test
    void downtimeSkipsAnExpiredOneOffWithoutCatchupStop() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(once("one_off", "2026-11-30", "09:00"));
        fixture.moveTo("2026-11-30T09:10:00Z");
        fixture.restart();
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty());
        assertTrue(fixture.engine.status().occurrences().isEmpty());
        assertEquals("MISSED_OFFLINE", fixture.store.disk.history.getFirst().status);
    }

    @Test
    void largeForwardClockJumpSkipsEvenWhenItLandsExactlyOnDeadline() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:00:00Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.moveTo("2026-11-30T09:00:00Z");
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty());
        assertEquals("MISSED_CLOCK_OR_TICK_GAP", fixture.store.disk.history.getFirst().status);
        fixture.moveTo("2026-11-30T08:59:50Z");
        fixture.engine.tick();
        fixture.moveTo("2026-11-30T09:00:01Z");
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty());
    }

    @Test
    void aDeadlineMoreThanThirtySecondsLateIsConsumedNotForced() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.moveTo("2026-11-30T09:00:40Z");
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty());
        assertEquals("MISSED_LATE", fixture.store.disk.history.getFirst().status);
    }

    @Test
    void backwardsClockFreezesUntilDurableWatermarkAndDoesNotReplayWarnings() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:58:59Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.moveTo("2026-11-30T08:59:00Z");
        fixture.engine.tick();
        fixture.moveTo("2026-11-30T08:59:15Z");
        fixture.engine.tick();
        fixture.moveTo("2026-11-30T08:58:00Z");
        fixture.engine.tick();
        assertEquals(Instant.parse("2026-11-30T08:59:15Z").toEpochMilli(), fixture.store.disk.highWaterMillis);
        fixture.restart();
        assertTrue(fixture.engine.status().clockPaused());
        fixture.moveTo("2026-11-30T08:59:20Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
    }

    @Test
    void deferPersistsAcrossRestartAndHonorsTotalBudget() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning", "09:00"));
        String id = fixture.engine.status().occurrences().getFirst().occurrenceId();
        fixture.engine.defer(id, 20);
        fixture.engine.defer(id, 30);
        assertThrows(IllegalArgumentException.class, () -> fixture.engine.defer(id, 11));
        fixture.restart();
        var deferred = fixture.engine.status().occurrences().getFirst();
        assertEquals(id, deferred.occurrenceId());
        assertEquals(Instant.parse("2026-11-30T09:50:00Z"), deferred.due());
        assertEquals(2, deferred.deferrals());
        fixture.engine.defer(id, 10);
        assertThrows(IllegalArgumentException.class, () -> fixture.engine.defer(id, 1));
        assertEquals(60, fixture.engine.status().occurrences().getFirst().deferredMinutes());
    }

    @Test
    void deferredFutureWorkSurvivesStartupAfterItsOriginalTime() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(once("one_off", "2026-11-30", "09:00"));
        fixture.engine.defer(fixture.engine.status().occurrences().getFirst().occurrenceId(), 30);
        fixture.moveTo("2026-11-30T09:20:00Z");
        fixture.restart();
        assertEquals(Instant.parse("2026-11-30T09:30:00Z"), fixture.engine.status().occurrences().getFirst().due());
        assertTrue(fixture.sink.stops.isEmpty());
    }

    @Test
    void disablingReloadingAndReenablingPreservesDeferredDeadlineAndWarnings() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:50:00Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
        String id = fixture.engine.status().occurrences().getFirst().occurrenceId();
        fixture.engine.defer(id, 30);
        var approvedOccurrence = fixture.engine.status().occurrences().getFirst();
        assertEquals(Instant.parse("2026-11-30T09:30:00Z"), approvedOccurrence.due());
        assertEquals(List.of(600), approvedOccurrence.warnedSeconds());

        fixture.moveTo("2026-11-30T08:51:00Z");
        StudioConfig disabled = fixture.engine.config();
        disabled.enabled = false;
        fixture.engine.update(disabled, disabled.revision);
        fixture.engine.tick();
        fixture.engine.reload();
        assertFalse(fixture.engine.config().enabled);
        assertEquals(approvedOccurrence, fixture.engine.status().occurrences().getFirst());
        assertEquals(1, fixture.sink.warnings.size(), "Inactive scheduler must not emit messages");

        fixture.moveTo("2026-11-30T08:52:00Z");
        StudioConfig enabled = fixture.engine.config();
        enabled.enabled = true;
        fixture.engine.update(enabled, enabled.revision);
        assertEquals(approvedOccurrence, fixture.engine.status().occurrences().getFirst());
        fixture.moveTo("2026-11-30T09:00:00Z");
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty(), "Global activation must not restore the earlier original deadline");
        fixture.moveTo("2026-11-30T09:20:00Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size(), "The previously delivered ten-minute warning must not replay");
        fixture.moveTo("2026-11-30T09:29:50Z");
        fixture.engine.tick();
        fixture.moveTo("2026-11-30T09:30:00Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.stops.size());
        assertEquals(approvedOccurrence.due(), fixture.sink.stops.getFirst().due());
    }

    @Test
    void expiryWhileGloballyInactiveIsConsumedOnReloadOrReenableAndNeverReplayed() throws Exception {
        for (boolean reloadWhileInactive : List.of(false, true)) {
            Fixture fixture = new Fixture("2026-11-30T08:50:00Z");
            fixture.enable(once("maintenance", "2026-11-30", "09:00"));
            fixture.engine.defer(fixture.engine.status().occurrences().getFirst().occurrenceId(), 30);
            StudioConfig disabled = fixture.engine.config();
            disabled.enabled = false;
            fixture.engine.update(disabled, disabled.revision);

            fixture.moveTo("2026-11-30T09:31:00Z");
            fixture.engine.tick();
            assertTrue(fixture.sink.stops.isEmpty());
            assertTrue(fixture.sink.warnings.isEmpty());
            if (reloadWhileInactive) fixture.engine.reload();
            StudioConfig enabled = fixture.engine.config();
            enabled.enabled = true;
            fixture.engine.update(enabled, enabled.revision);
            fixture.engine.tick();
            assertTrue(fixture.engine.status().occurrences().isEmpty());
            assertEquals(1, fixture.store.disk.consumedThrough.size());
            assertEquals(reloadWhileInactive ? "MISSED_OFFLINE" : "MISSED_DURING_EDIT", fixture.store.disk.history.getFirst().status);

            fixture.moveTo("2026-11-30T09:20:00Z");
            fixture.restart();
            fixture.engine.tick();
            assertTrue(fixture.engine.status().occurrences().isEmpty());
            assertTrue(fixture.sink.stops.isEmpty(), "Expired inactive work must not revive after a clock rollback");
        }
    }

    @Test
    void cancellationSkipsOnlyThisDateAndSurvivesReloadAndRollback() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:00:00Z");
        fixture.enable(daily("morning", "09:00"));
        String id = fixture.engine.status().occurrences().getFirst().occurrenceId();
        fixture.engine.cancel(id);
        fixture.engine.reload();
        fixture.moveTo("2026-11-30T07:00:00Z");
        fixture.restart();
        assertEquals(Instant.parse("2026-12-01T09:00:00Z"), fixture.engine.status().occurrences().getFirst().due());
        assertThrows(IllegalArgumentException.class, () -> fixture.engine.cancel(id));
    }

    @Test
    void cancellationRuleCanDisableCancelAndZeroBudgetDisablesDeferral() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:00:00Z");
        fixture.enable(daily("morning", "09:00"));
        StudioConfig config = fixture.engine.config();
        config.allowCancel = false;
        config.maxDeferrals = 0;
        fixture.engine.update(config, config.revision);
        String id = fixture.engine.status().occurrences().getFirst().occurrenceId();
        assertThrows(IllegalArgumentException.class, () -> fixture.engine.cancel(id));
        assertThrows(IllegalArgumentException.class, () -> fixture.engine.defer(id, 1));
    }

    @Test
    void failedCheckpointPreventsWarningAndStopUntilExplicitRecovery() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.moveTo("2026-11-30T09:00:00Z");
        fixture.store.failNext = true;
        assertThrows(IOException.class, fixture.engine::tick);
        assertTrue(fixture.sink.stops.isEmpty());
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty());
        assertTrue(fixture.engine.status().health().contains("inhibited"));
        fixture.engine.reload();
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty(), "Recovery must consume the elapsed deadline, not retry it");
    }

    @Test
    void refusedWorldSaveConsumesAttemptAndPersistentlyInhibitsFutureStops() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.sink.acceptShutdown = false;
        fixture.moveTo("2026-11-30T09:00:00Z");
        fixture.engine.tick();
        assertEquals(1, fixture.sink.stops.size());
        assertEquals("FAILED", fixture.store.disk.shutdownGuard);
        fixture.restart();
        assertTrue(fixture.engine.status().health().contains("refused"));
        fixture.engine.tick();
        assertEquals(1, fixture.sink.stops.size());
        StudioConfig approved = fixture.engine.config();
        fixture.engine.update(approved, approved.revision);
        assertEquals("", fixture.store.disk.shutdownGuard);
        assertEquals(1, fixture.store.disk.consumedThrough.size(), "Recovery must preserve consumed identity");
    }

    @Test
    void interruptedStopAttemptIsInhibitedOnNextProcess() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.store.disk.shutdownGuard = "PENDING";
        fixture.restart();
        assertTrue(fixture.engine.status().health().contains("interrupted"));
        fixture.moveTo("2026-11-30T09:00:00Z");
        fixture.engine.tick();
        assertTrue(fixture.sink.stops.isEmpty());
    }

    @Test
    void staleEditorCannotOverwriteNewApprovedConfiguration() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:00:00Z");
        StudioConfig first = fixture.engine.config();
        StudioConfig stale = fixture.engine.config();
        first.zoneId = "America/Jamaica";
        fixture.engine.update(first, first.revision);
        stale.zoneId = "Europe/London";
        assertThrows(IllegalArgumentException.class, () -> fixture.engine.update(stale, stale.revision));
        assertEquals("America/Jamaica", fixture.engine.config().zoneId);
    }

    @Test
    void editingFutureTimeCanMoveItEarlierWithoutRevivingOldIdentity() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T07:00:00Z");
        fixture.enable(daily("morning", "09:00"));
        String oldId = fixture.engine.status().occurrences().getFirst().occurrenceId();
        StudioConfig edited = fixture.engine.config();
        edited.schedules.getFirst().time = "08:00";
        fixture.engine.update(edited, edited.revision);
        var occurrence = fixture.engine.status().occurrences().getFirst();
        assertEquals(Instant.parse("2026-11-30T08:00:00Z"), occurrence.due());
        assertNotEquals(oldId, occurrence.occurrenceId());
        assertThrows(IllegalArgumentException.class, () -> fixture.engine.defer(oldId, 1));
    }

    @Test
    void changingMessagePreservesDeferralAndWarningLedger() throws Exception {
        Fixture fixture = new Fixture("2026-11-30T08:59:50Z");
        fixture.enable(daily("morning", "09:00"));
        fixture.engine.tick();
        String id = fixture.engine.status().occurrences().getFirst().occurrenceId();
        fixture.engine.defer(id, 10);
        StudioConfig edited = fixture.engine.config();
        edited.warningMessage = "&6Maintenance in {remaining}";
        fixture.engine.update(edited, edited.revision);
        assertEquals(10, fixture.engine.status().occurrences().getFirst().deferredMinutes());
        fixture.engine.tick();
        assertEquals(1, fixture.sink.warnings.size());
    }

    @Test
    void daylightSavingGapIsSkippedAndOverlapRunsOnlyEarlierOffset() {
        ScheduleSpec spring = daily("spring", "02:30");
        ZoneId berlin = ZoneId.of("Europe/Berlin");
        assertEquals(Instant.parse("2026-03-30T00:30:00Z"), ScheduleTimes.nextAfter(spring, berlin, Instant.parse("2026-03-29T00:00:00Z")).orElseThrow());
        assertEquals(Instant.parse("2026-10-25T00:30:00Z"), ScheduleTimes.nextAfter(spring, berlin, Instant.parse("2026-10-25T00:00:00Z")).orElseThrow());
        assertEquals(Instant.parse("2026-10-26T01:30:00Z"), ScheduleTimes.nextAfter(spring, berlin, Instant.parse("2026-10-25T00:30:01Z")).orElseThrow());
        ScheduleSpec oneOff = once("overlap_once", "2026-10-25", "02:30");
        assertTrue(ScheduleTimes.nextAfter(oneOff, berlin, Instant.parse("2026-10-25T00:30:01Z")).isEmpty());
    }

    @Test
    void weeklyUsesChosenWeekdayInConfiguredZone() {
        ScheduleSpec weekly = daily("weekly", "09:00");
        weekly.kind = ScheduleSpec.Kind.WEEKLY;
        weekly.days = List.of(1, 5);
        assertEquals(Instant.parse("2026-12-04T14:00:00Z"), ScheduleTimes.nextAfter(weekly, ZoneId.of("America/Jamaica"), Instant.parse("2026-11-30T14:00:00Z")).orElseThrow());
    }

    @Test
    void invalidSettingsAndUnsafeControlTextAreRejected() {
        StudioConfig config = new StudioConfig();
        config.zoneId = "Mars/Olympus";
        assertThrows(IllegalArgumentException.class, config::validate);
        config.zoneId = "UTC";
        config.warningSeconds = List.of(10, 10);
        assertThrows(IllegalArgumentException.class, config::validate);
        config.warningSeconds = List.of(10);
        config.warningMessage = "Hello\nstop";
        assertThrows(IllegalArgumentException.class, config::validate);
        config.warningMessage = "🔥 {remaining} /stop";
        assertDoesNotThrow(config::validate, "Literal command-like text is data, not executable syntax");
        ScheduleSpec invalid = daily("bad", "29:00");
        assertThrows(IllegalArgumentException.class, invalid::validate);
    }

    @Test
    void repeatedPlaceholdersCannotOverflowAnyAnnouncementPayload() {
        String expansive = "{reason}".repeat(20);
        assertTrue(expansive.length() < StudioConfig.MAX_TEMPLATE_LENGTH);
        for (int field = 0; field < 4; field++) {
            StudioConfig config = new StudioConfig();
            switch (field) {
                case 0 -> config.warningMessage = expansive;
                case 1 -> config.warningFallback = expansive;
                case 2 -> config.finalMessage = expansive;
                case 3 -> config.finalFallback = expansive;
            }
            assertThrows(IllegalArgumentException.class, config::validate);
        }
        StudioConfig literal = new StudioConfig();
        literal.warningMessage = "&6 Literal /stop {unknown} [safe] 🔥 {remaining} {reason}";
        assertDoesNotThrow(literal::validate, "Unknown braces and command-like text stay literal; known placeholders fit the bound");
        literal.warningMessage = "{reason}".repeat(12) + " readable";
        assertDoesNotThrow(literal::validate, "A bounded one-pass expansion remains valid");
    }

    @Test
    void atomicFileStoreRoundTripsAndRejectsMalformedOrOversizedExistingState() throws Exception {
        Path path = temporary.resolve("scheduler.json");
        FileStateStore store = new FileStateStore(path);
        assertNull(store.load());
        PersistentState state = new PersistentState();
        state.config.zoneId = "America/Jamaica";
        store.save(state);
        assertEquals("America/Jamaica", store.load().config.zoneId);
        try (var files = Files.list(temporary)) {
            assertTrue(files.allMatch(file -> file.getFileName().toString().equals("scheduler.json")));
        }
        String valid = Files.readString(path);
        Files.writeString(path, valid.replaceFirst("\\{", "{\"schema\":1,"));
        assertThrows(IOException.class, store::load, "Duplicate authority fields must be rejected");
        Files.writeString(path, valid + " {}");
        assertThrows(IOException.class, store::load, "A second document must be rejected");
        Files.writeString(path, "{}");
        assertThrows(IOException.class, store::load);
        assertEquals("{}", Files.readString(path), "Invalid files are never overwritten during load");
        Files.write(path, new byte[FileStateStore.MAX_BYTES + 1]);
        assertThrows(IOException.class, store::load);
    }

    private static ScheduleSpec daily(String id, String time) {
        ScheduleSpec spec = new ScheduleSpec();
        spec.id = id;
        spec.name = id;
        spec.time = time;
        return spec;
    }

    private static ScheduleSpec once(String id, String date, String time) {
        ScheduleSpec spec = daily(id, time);
        spec.kind = ScheduleSpec.Kind.ONCE;
        spec.date = date;
        return spec;
    }

    private static final class MutableClock extends Clock {
        Instant now;
        MutableClock(String now) { this.now = Instant.parse(now); }
        @Override public ZoneId getZone() { return ZoneOffset.UTC; }
        @Override public Clock withZone(ZoneId zone) { return this; }
        @Override public Instant instant() { return now; }
    }

    private static final class MemoryStore implements SchedulerStore {
        PersistentState disk;
        boolean failNext;
        int writes;
        @Override public PersistentState load() { return disk == null ? null : disk.copy(); }
        @Override public void save(PersistentState state) throws IOException {
            if (failNext) {
                failNext = false;
                throw new IOException("injected disk failure");
            }
            disk = state.copy();
            writes++;
        }
    }

    private static final class RecordingSink implements SchedulerEngine.Sink {
        final MemoryStore store;
        final List<SchedulerEngine.Announcement> warnings = new ArrayList<>();
        final List<SchedulerEngine.Announcement> stops = new ArrayList<>();
        boolean acceptShutdown = true;
        int cursorCountAtStop;
        String guardAtStop;
        RecordingSink(MemoryStore store) { this.store = store; }
        @Override public void warning(SchedulerEngine.Announcement announcement) { warnings.add(announcement); }
        @Override public boolean shutdown(SchedulerEngine.Announcement announcement) {
            cursorCountAtStop = store.disk.consumedThrough.size();
            guardAtStop = store.disk.shutdownGuard;
            stops.add(announcement);
            return acceptShutdown;
        }
    }

    private static final class Fixture {
        final MutableClock clock;
        final MemoryStore store = new MemoryStore();
        final RecordingSink sink = new RecordingSink(store);
        SchedulerEngine engine;
        Fixture(String now) throws IOException {
            clock = new MutableClock(now);
            restart();
        }
        void restart() throws IOException { engine = new SchedulerEngine(store, clock, sink); }
        void moveTo(String now) { clock.now = Instant.parse(now); }
        void enable(ScheduleSpec... schedules) throws IOException {
            StudioConfig config = engine.config();
            config.enabled = true;
            config.schedules = new ArrayList<>(List.of(schedules));
            engine.update(config, config.revision);
        }
    }
}
