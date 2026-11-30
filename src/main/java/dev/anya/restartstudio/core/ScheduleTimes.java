package dev.anya.restartstudio.core;

import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Optional;

/** Calendar calculation shared by the engine and read-only Studio previews. */
public final class ScheduleTimes {
    private ScheduleTimes() {}

    /**
     * Strictly future occurrence. A spring gap is skipped; a repeated autumn time uses
     * the earlier offset once. A local date therefore never creates two shutdowns.
     */
    public static Optional<Instant> nextAfter(ScheduleSpec schedule, ZoneId zone, Instant after) {
        schedule.validate();
        if (!schedule.enabled) return Optional.empty();
        if (schedule.kind == ScheduleSpec.Kind.ONCE) {
            return resolve(schedule.localDate().atTime(schedule.localTime()), zone).filter(value -> value.isAfter(after));
        }
        LocalDate start = after.atZone(zone).toLocalDate();
        for (int offset = 0; offset < 370; offset++) {
            LocalDate date = start.plusDays(offset);
            if (schedule.kind == ScheduleSpec.Kind.WEEKLY && !schedule.days.contains(date.getDayOfWeek().getValue())) continue;
            Optional<Instant> candidate = resolve(date.atTime(schedule.localTime()), zone);
            if (candidate.isPresent() && candidate.get().isAfter(after)) return candidate;
        }
        return Optional.empty();
    }

    private static Optional<Instant> resolve(LocalDateTime local, ZoneId zone) {
        List<ZoneOffset> offsets = zone.getRules().getValidOffsets(local);
        return offsets.isEmpty() ? Optional.empty() : Optional.of(local.toInstant(offsets.getFirst()));
    }
}
