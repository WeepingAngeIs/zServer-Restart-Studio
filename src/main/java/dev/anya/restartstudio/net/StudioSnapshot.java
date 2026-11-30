package dev.anya.restartstudio.net;

import dev.anya.restartstudio.core.StudioConfig;
import java.util.List;

/** Operator-only state. Time strings are ISO instants, independent of the client's clock. */
public record StudioSnapshot(StudioConfig config, String status, String message, boolean error,
                             boolean denied, long nowEpochMillis, List<Occurrence> occurrences) {
    public record Occurrence(String occurrenceId, String scheduleId, String scheduleName,
                             String reason, String originalDue, String due, long remainingSeconds,
                             int deferrals, int deferredMinutes) { }
}
