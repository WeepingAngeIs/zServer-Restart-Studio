package dev.anya.restartstudio.core;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Disk DTO. Never exposed as the live engine's mutable state. Timestamps are UTC millis. */
public final class PersistentState {
    public int schema = 1;
    public StudioConfig config = new StudioConfig();
    public long highWaterMillis = 0;
    public String pausedReason = "";
    public String shutdownGuard = "";
    public List<Pending> pending = new ArrayList<>();
    public Map<String, Long> consumedThrough = new LinkedHashMap<>();
    public List<Completion> history = new ArrayList<>();

    public static final class Pending {
        public String occurrenceId;
        public String scheduleId;
        public String scheduleKey;
        public String scheduleName;
        public String reason;
        public long originalDueMillis;
        public long dueMillis;
        public int deferrals;
        public int deferredMinutes;
        public List<Integer> warnedSeconds = new ArrayList<>();

        public Pending copy() {
            Pending value = new Pending();
            value.occurrenceId = occurrenceId;
            value.scheduleId = scheduleId;
            value.scheduleKey = scheduleKey;
            value.scheduleName = scheduleName;
            value.reason = reason;
            value.originalDueMillis = originalDueMillis;
            value.dueMillis = dueMillis;
            value.deferrals = deferrals;
            value.deferredMinutes = deferredMinutes;
            value.warnedSeconds = warnedSeconds == null ? null : new ArrayList<>(warnedSeconds);
            return value;
        }
    }

    public static final class Completion {
        public String occurrenceId;
        public String status;
        public long originalDueMillis;
        public long recordedAtMillis;

        public Completion copy() {
            Completion value = new Completion();
            value.occurrenceId = occurrenceId;
            value.status = status;
            value.originalDueMillis = originalDueMillis;
            value.recordedAtMillis = recordedAtMillis;
            return value;
        }
    }

    public PersistentState copy() {
        PersistentState value = new PersistentState();
        value.schema = schema;
        value.config = config == null ? null : config.copy();
        value.highWaterMillis = highWaterMillis;
        value.pausedReason = pausedReason;
        value.shutdownGuard = shutdownGuard;
        value.pending = pending == null ? null : pending.stream().map(item -> item == null ? null : item.copy()).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        value.consumedThrough = consumedThrough == null ? null : new LinkedHashMap<>(consumedThrough);
        value.history = history == null ? null : history.stream().map(item -> item == null ? null : item.copy()).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        return value;
    }

    public void validate() {
        if (schema != 1 || config == null || highWaterMillis < 0) throw new IllegalArgumentException("Unsupported or invalid scheduler state.");
        config.validate();
        StudioConfig.checkText(pausedReason, "Pause reason", 512, true);
        if (shutdownGuard == null || !List.of("", "PENDING", "REQUESTED", "FAILED").contains(shutdownGuard)) {
            throw new IllegalArgumentException("Invalid shutdown guard.");
        }
        if (pending == null || pending.size() > StudioConfig.MAX_SCHEDULES || consumedThrough == null
                || consumedThrough.size() > 512 || history == null || history.size() > 128) {
            throw new IllegalArgumentException("Scheduler state exceeds its bounds.");
        }
        HashSet<String> pendingIds = new HashSet<>();
        HashSet<String> scheduleIds = new HashSet<>();
        for (Pending item : pending) {
            if (item == null || item.occurrenceId == null || item.occurrenceId.length() > 160
                    || item.scheduleId == null || !item.scheduleId.matches("[A-Za-z0-9_-]{1,64}")
                    || item.scheduleKey == null || !item.scheduleKey.matches("[A-Za-z0-9_-]{1,64}~[0-9a-f]{32}")
                    || !item.occurrenceId.equals(item.scheduleKey + "@" + item.originalDueMillis)
                    || item.originalDueMillis < 0 || item.dueMillis < item.originalDueMillis
                    || item.deferrals < 0 || item.deferrals > 10 || item.deferredMinutes < 0 || item.deferredMinutes > 120
                    || item.dueMillis - item.originalDueMillis != item.deferredMinutes * 60000L
                    || item.warnedSeconds == null || item.warnedSeconds.size() > 12
                    || item.warnedSeconds.stream().anyMatch(second -> second == null || second < 1 || second > 86400)
                    || item.originalDueMillis <= consumedThrough.getOrDefault(item.scheduleKey, 0L)
                    || !pendingIds.add(item.occurrenceId) || !scheduleIds.add(item.scheduleId)) {
                throw new IllegalArgumentException("Invalid pending occurrence.");
            }
            StudioConfig.checkText(item.scheduleName, "Pending schedule name", 64, false);
            StudioConfig.checkText(item.reason, "Pending reason", 160, true);
        }
        for (Map.Entry<String, Long> cursor : consumedThrough.entrySet()) {
            if (cursor.getKey() == null || !cursor.getKey().matches("[A-Za-z0-9_-]{1,64}~[0-9a-f]{32}")
                    || cursor.getValue() == null || cursor.getValue() < 0) {
                throw new IllegalArgumentException("Invalid occurrence cursor.");
            }
        }
        for (Completion item : history) {
            if (item == null || item.occurrenceId == null || item.occurrenceId.length() > 160
                    || item.status == null || item.status.length() > 40 || item.originalDueMillis < 0 || item.recordedAtMillis < 0) {
                throw new IllegalArgumentException("Invalid occurrence history.");
            }
        }
    }
}
