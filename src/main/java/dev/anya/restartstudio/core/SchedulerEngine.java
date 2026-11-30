package dev.anya.restartstudio.core;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.HexFormat;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;

/**
 * Single-threaded, server-authoritative scheduling state machine. Every externally visible
 * event follows its durable checkpoint. Call only on the server thread; this class owns no
 * background threads, credentials, process launcher, command evaluator or world access.
 */
public final class SchedulerEngine {
    public static final long MISSED_GRACE_MILLIS = 30_000;
    public static final long MAX_TICK_GAP_MILLIS = 60_000;

    public interface Sink {
        void warning(Announcement announcement) throws Exception;
        /** True only after a successful save and normal Minecraft shutdown request. */
        boolean shutdown(Announcement announcement) throws Exception;
    }

    public record Announcement(String occurrenceId, String scheduleId, String scheduleName,
                               String reason, Instant due, long secondsRemaining, StudioConfig config) {}

    public record OccurrenceView(String occurrenceId, String scheduleId, String scheduleName,
                                 String reason, Instant originalDue, Instant due, int deferrals,
                                 int deferredMinutes, List<Integer> warnedSeconds) {}

    public record Snapshot(StudioConfig config, List<OccurrenceView> occurrences,
                           String health, boolean clockPaused) {}

    private final SchedulerStore store;
    private final Clock clock;
    private final Sink sink;
    private PersistentState state;
    private long lastObservedMillis;
    private long lastTickMillis;
    private String runtimeFailure = "";
    private boolean shutdownInFlight;

    public SchedulerEngine(SchedulerStore store, Clock clock, Sink sink) throws IOException {
        this.store = Objects.requireNonNull(store);
        this.clock = Objects.requireNonNull(clock);
        this.sink = Objects.requireNonNull(sink);
        load(false);
    }

    public StudioConfig config() { return state.config.copy(); }

    /** Read-only; no warning, scheduling mutation, persistence or shutdown happens here. */
    public Snapshot status() {
        long now = clock.millis();
        boolean paused = now < state.highWaterMillis || now < lastObservedMillis;
        String health;
        if (!runtimeFailure.isEmpty()) health = runtimeFailure;
        else if (!state.pausedReason.isEmpty()) health = state.pausedReason;
        else if (shutdownInFlight) health = "Clean shutdown requested; waiting for server exit.";
        else if (!state.config.enabled) health = "Inactive. Review schedules and time zone before enabling.";
        else if (paused) health = "Clock moved backwards. Waiting until " + Instant.ofEpochMilli(Math.max(state.highWaterMillis, lastObservedMillis)) + ".";
        else if (state.pending.isEmpty()) health = "Active. No future enabled occurrences.";
        else health = "Active. The host must be configured separately if it should relaunch after a stop.";
        List<OccurrenceView> views = state.pending.stream().sorted(pendingOrder()).map(SchedulerEngine::view).toList();
        return new Snapshot(state.config.copy(), views, health, paused);
    }

    /** Operator recovery: reload a valid file and clear a previous save/attempt inhibit. */
    public void reload() throws IOException { load(true); }

    private void load(boolean operatorRecovery) throws IOException {
        long now = clock.millis();
        if (now < 0) throw new IOException("A pre-1970 clock cannot be used for scheduling.");
        try {
            PersistentState loaded = store.load();
            if (loaded == null) loaded = new PersistentState();
            loaded.validate();
            loaded = loaded.copy();
            if (operatorRecovery || loaded.shutdownGuard.equals("REQUESTED")) {
                loaded.shutdownGuard = "";
                loaded.pausedReason = "";
            } else if (loaded.shutdownGuard.equals("PENDING")) {
                loaded.pausedReason = "A shutdown attempt was interrupted. Review world saves, then explicitly reload or apply settings.";
            }
            loaded.highWaterMillis = Math.max(loaded.highWaterMillis, now);
            // An expired occurrence from a previous process is consumed, never caught up.
            for (PersistentState.Pending pending : new ArrayList<>(loaded.pending)) {
                if (pending.dueMillis <= now) consume(loaded, pending, "MISSED_OFFLINE", now);
            }
            reconcile(loaded, now, "EDITED_WHILE_OFFLINE");
            store.save(loaded);
            state = loaded;
            lastObservedMillis = Math.max(loaded.highWaterMillis, now);
            lastTickMillis = now;
            runtimeFailure = "";
            shutdownInFlight = false;
        } catch (IOException exception) {
            runtimeFailure = "Scheduling inhibited: state could not be read or saved. Operator reload is required.";
            throw exception;
        } catch (RuntimeException exception) {
            runtimeFailure = "Scheduling inhibited: invalid state. Operator recovery is required.";
            throw new IOException("Invalid persisted scheduler state; no automatic reset was made.", exception);
        }
    }

    /** All callers must already be authorized. expectedRevision prevents stale editor overwrites. */
    public void update(StudioConfig proposed, long expectedRevision) throws IOException {
        Objects.requireNonNull(proposed, "Settings are missing.");
        if (expectedRevision != state.config.revision) {
            throw new IllegalArgumentException("Settings changed in another Studio. Reopen or refresh before applying.");
        }
        StudioConfig approved = proposed.copy();
        approved.validate();
        approved.revision = Math.addExact(state.config.revision, 1);
        long now = clock.millis();
        PersistentState changed = state.copy();
        changed.config = approved;
        changed.pausedReason = "";
        changed.shutdownGuard = "";
        changed.highWaterMillis = Math.max(changed.highWaterMillis, Math.max(now, lastObservedMillis));
        for (PersistentState.Pending pending : new ArrayList<>(changed.pending)) {
            if (pending.dueMillis <= now) consume(changed, pending, "MISSED_DURING_EDIT", now);
        }
        reconcile(changed, now, "EDITED");
        commit(changed);
        runtimeFailure = "";
        shutdownInFlight = false;
        lastObservedMillis = Math.max(lastObservedMillis, now);
        lastTickMillis = now;
    }

    /** Defer this occurrence within both the approved count and total-minute limits. */
    public void defer(String occurrenceId, int minutes) throws IOException {
        ensureOperationalMutation();
        if (minutes <= 0) throw new IllegalArgumentException("Deferral must be a positive whole number of minutes.");
        long now = clock.millis();
        PersistentState changed = state.copy();
        PersistentState.Pending pending = find(changed, occurrenceId);
        if (pending.dueMillis <= now) throw new IllegalArgumentException("This occurrence has already reached its deadline. Refresh the Studio.");
        if (pending.deferrals >= changed.config.maxDeferrals
                || (long) pending.deferredMinutes + minutes > changed.config.maxDeferralMinutes) {
            throw new IllegalArgumentException("This occurrence has reached its approved deferral limit.");
        }
        pending.deferrals++;
        pending.deferredMinutes += minutes;
        pending.dueMillis = Math.addExact(pending.dueMillis, minutes * 60000L);
        changed.highWaterMillis = Math.max(changed.highWaterMillis, Math.max(now, lastObservedMillis));
        commit(changed);
    }

    /** Cancel only the selected occurrence; recurring schedules retain later dates. */
    public void cancel(String occurrenceId) throws IOException {
        ensureOperationalMutation();
        if (!state.config.allowCancel) throw new IllegalArgumentException("Cancellation is disabled by the approved rules.");
        long now = clock.millis();
        PersistentState changed = state.copy();
        PersistentState.Pending pending = find(changed, occurrenceId);
        if (pending.dueMillis <= now) throw new IllegalArgumentException("This occurrence has already reached its deadline. Refresh the Studio.");
        consume(changed, pending, "CANCELLED", now);
        changed.highWaterMillis = Math.max(changed.highWaterMillis, Math.max(now, lastObservedMillis));
        reconcile(changed, now, "EDITED");
        commit(changed);
    }

    private void ensureOperationalMutation() {
        if (!runtimeFailure.isEmpty() || !state.pausedReason.isEmpty() || shutdownInFlight) {
            throw new IllegalArgumentException("Scheduling is inhibited or stopping. Review the issue and reload before changing an occurrence.");
        }
        if (!state.config.enabled) throw new IllegalArgumentException("Scheduling is inactive.");
    }

    public void tick() throws IOException { tick(clock.instant()); }

    /** Explicit time is useful for deterministic hosted tests; normal callers use tick(). */
    public void tick(Instant instant) throws IOException {
        Objects.requireNonNull(instant);
        if (!runtimeFailure.isEmpty() || shutdownInFlight) return;
        long now = instant.toEpochMilli();
        if (now < 0) {
            runtimeFailure = "Scheduling inhibited: the system clock is before 1970. Correct it and reload.";
            return;
        }
        if (now < lastObservedMillis || now < state.highWaterMillis) {
            if (state.highWaterMillis < lastObservedMillis) {
                PersistentState changed = state.copy();
                changed.highWaterMillis = lastObservedMillis;
                commit(changed);
            }
            lastTickMillis = now;
            return;
        }
        boolean largeGap = now - lastTickMillis > MAX_TICK_GAP_MILLIS;
        lastTickMillis = now;
        lastObservedMillis = now;
        if (!state.config.enabled || !state.pausedReason.isEmpty()) return;

        PersistentState changed = state.copy();
        List<PersistentState.Pending> due = changed.pending.stream().filter(pending -> pending.dueMillis <= now).sorted(pendingOrder()).toList();
        PersistentState.Pending selectedStop = null;
        for (PersistentState.Pending pending : due) {
            boolean missed = largeGap || now - pending.dueMillis > MISSED_GRACE_MILLIS;
            consume(changed, pending, missed ? (largeGap ? "MISSED_CLOCK_OR_TICK_GAP" : "MISSED_LATE") : "STOP_ATTEMPTED", now);
            if (!missed && selectedStop == null) selectedStop = pending;
        }
        if (!due.isEmpty()) reconcile(changed, now, "EDITED");

        if (selectedStop != null) {
            changed.highWaterMillis = Math.max(changed.highWaterMillis, now);
            changed.shutdownGuard = "PENDING";
            // Every simultaneously due identity is checkpointed before the first stop call.
            commit(changed);
            shutdownInFlight = true;
            Announcement announcement = announce(selectedStop, now, changed.config);
            boolean accepted;
            Exception shutdownFailure = null;
            String failure = "World save or clean shutdown was refused. Review the server log, then explicitly reload or apply settings.";
            try {
                accepted = sink.shutdown(announcement);
            } catch (Exception exception) {
                accepted = false;
                shutdownFailure = exception;
                failure = "World save or clean shutdown failed. Review the server log, then explicitly reload or apply settings.";
            }
            PersistentState guarded = state.copy();
            guarded.shutdownGuard = accepted ? "REQUESTED" : "FAILED";
            guarded.pausedReason = accepted ? "" : failure;
            commit(guarded);
            if (!accepted) shutdownInFlight = false;
            if (shutdownFailure != null) throw new IOException("Clean shutdown callback failed; scheduling has been inhibited.", shutdownFailure);
            return;
        }

        // Only the earliest stop can be useful to players; coalesce warning crossings and
        // consume older crossed thresholds together, avoiding a burst after lag or reload.
        PersistentState.Pending earliest = changed.pending.stream().min(pendingOrder()).orElse(null);
        boolean warn = false;
        boolean modified = !due.isEmpty();
        for (PersistentState.Pending pending : changed.pending) {
            long seconds = secondsRemaining(pending.dueMillis, now);
            List<Integer> crossed = changed.config.warningSeconds.stream()
                    .filter(threshold -> seconds <= threshold && !pending.warnedSeconds.contains(threshold)).toList();
            if (!crossed.isEmpty()) {
                pending.warnedSeconds.addAll(crossed);
                modified = true;
                if (pending == earliest) warn = true;
            }
        }
        if (!modified) return;
        changed.highWaterMillis = Math.max(changed.highWaterMillis, now);
        commit(changed);
        if (warn && earliest != null) {
            try {
                sink.warning(announce(earliest, now, changed.config));
            } catch (Exception exception) {
                PersistentState inhibited = state.copy();
                inhibited.pausedReason = "A warning could not be delivered. Review the server log, then reload or apply settings.";
                commit(inhibited);
                throw new IOException("Warning delivery failed; scheduling has been inhibited.", exception);
            }
        }
    }

    private void commit(PersistentState changed) throws IOException {
        try {
            changed.validate();
            store.save(changed);
            state = changed;
        } catch (IOException exception) {
            runtimeFailure = "Scheduling inhibited: state could not be saved. No further stops will be attempted until operator recovery.";
            throw exception;
        } catch (RuntimeException exception) {
            runtimeFailure = "Scheduling inhibited: state validation failed. Operator recovery is required.";
            throw new IOException("Refusing an invalid scheduler state mutation.", exception);
        }
    }

    private static void reconcile(PersistentState value, long now, String editedStatus) {
        Map<String, ScheduleSpec> specs = value.config.schedules.stream().collect(java.util.stream.Collectors.toMap(schedule -> schedule.id, schedule -> schedule));
        for (PersistentState.Pending pending : new ArrayList<>(value.pending)) {
            ScheduleSpec spec = specs.get(pending.scheduleId);
            if (!value.config.enabled) {
                // Deactivation pauses future work; it is deliberately different from Cancel.
                value.pending.remove(pending);
            } else if (spec == null || !spec.enabled || !scheduleKey(spec, value.config.zoneId).equals(pending.scheduleKey)) {
                consume(value, pending, editedStatus, now);
            } else {
                pending.scheduleName = spec.name;
                pending.reason = spec.reason;
                pending.warnedSeconds.retainAll(value.config.warningSeconds);
            }
        }
        Set<String> activeKeys = new HashSet<>();
        for (ScheduleSpec spec : value.config.schedules) activeKeys.add(scheduleKey(spec, value.config.zoneId));
        value.consumedThrough.entrySet().removeIf(cursor -> !activeKeys.contains(cursor.getKey()) && cursor.getValue() <= value.highWaterMillis);
        if (!value.config.enabled) return;
        for (ScheduleSpec spec : value.config.schedules) {
            if (!spec.enabled || value.pending.stream().anyMatch(pending -> pending.scheduleId.equals(spec.id))) continue;
            String key = scheduleKey(spec, value.config.zoneId);
            long after = Math.max(Math.max(now, value.highWaterMillis), value.consumedThrough.getOrDefault(key, 0L));
            ScheduleTimes.nextAfter(spec, ZoneId.of(value.config.zoneId), Instant.ofEpochMilli(after)).ifPresent(next -> {
                PersistentState.Pending pending = new PersistentState.Pending();
                pending.scheduleKey = key;
                pending.scheduleId = spec.id;
                pending.scheduleName = spec.name;
                pending.reason = spec.reason;
                pending.originalDueMillis = next.toEpochMilli();
                pending.dueMillis = pending.originalDueMillis;
                pending.occurrenceId = key + "@" + pending.originalDueMillis;
                value.pending.add(pending);
            });
        }
    }

    private static void consume(PersistentState value, PersistentState.Pending pending, String status, long now) {
        value.pending.remove(pending);
        value.consumedThrough.merge(pending.scheduleKey, pending.originalDueMillis, Math::max);
        PersistentState.Completion completion = new PersistentState.Completion();
        completion.occurrenceId = pending.occurrenceId;
        completion.originalDueMillis = pending.originalDueMillis;
        completion.recordedAtMillis = now;
        completion.status = status;
        value.history.add(completion);
        while (value.history.size() > 128) value.history.removeFirst();
    }

    private static PersistentState.Pending find(PersistentState value, String occurrenceId) {
        if (occurrenceId == null || occurrenceId.length() > 160) throw new IllegalArgumentException("Invalid occurrence ID.");
        return value.pending.stream().filter(pending -> pending.occurrenceId.equals(occurrenceId)).findFirst()
                .orElseThrow(() -> new IllegalArgumentException("This occurrence changed or no longer exists. Refresh the Studio."));
    }

    private static String scheduleKey(ScheduleSpec spec, String zoneId) {
        String definition = spec.kind + "\n" + spec.time + "\n" + (spec.kind == ScheduleSpec.Kind.ONCE ? spec.date : "")
                + "\n" + (spec.kind == ScheduleSpec.Kind.WEEKLY ? spec.days.stream().sorted().toList().toString() : "") + "\n" + zoneId;
        try {
            byte[] hash = MessageDigest.getInstance("SHA-256").digest(definition.getBytes(StandardCharsets.UTF_8));
            return spec.id + "~" + HexFormat.of().formatHex(hash, 0, 16);
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("Java SHA-256 is unavailable.", exception);
        }
    }

    private static Comparator<PersistentState.Pending> pendingOrder() {
        return Comparator.comparingLong((PersistentState.Pending pending) -> pending.dueMillis).thenComparing(pending -> pending.occurrenceId);
    }

    private static long secondsRemaining(long due, long now) {
        long remaining = Math.max(0, due - now);
        return remaining / 1000 + (remaining % 1000 == 0 ? 0 : 1);
    }

    private static OccurrenceView view(PersistentState.Pending pending) {
        return new OccurrenceView(pending.occurrenceId, pending.scheduleId, pending.scheduleName, pending.reason,
                Instant.ofEpochMilli(pending.originalDueMillis), Instant.ofEpochMilli(pending.dueMillis),
                pending.deferrals, pending.deferredMinutes, List.copyOf(pending.warnedSeconds));
    }

    private static Announcement announce(PersistentState.Pending pending, long now, StudioConfig config) {
        return new Announcement(pending.occurrenceId, pending.scheduleId, pending.scheduleName, pending.reason,
                Instant.ofEpochMilli(pending.dueMillis), secondsRemaining(pending.dueMillis, now), config.copy());
    }
}
