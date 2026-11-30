package dev.anya.restartstudio.core;

import java.time.LocalDate;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.UUID;

/** User-editable schedule. Its identity survives edits and is never a display name. */
public final class ScheduleSpec {
    public enum Kind { DAILY, WEEKLY, ONCE }

    public String id = UUID.randomUUID().toString();
    public String name = "Maintenance";
    public boolean enabled = true;
    public Kind kind = Kind.DAILY;
    public String time = "09:00";
    public String date = "";
    public List<Integer> days = new ArrayList<>(List.of(1, 2, 3, 4, 5, 6, 7));
    public String reason = "Scheduled maintenance";

    public ScheduleSpec copy() {
        ScheduleSpec value = new ScheduleSpec();
        value.id = id;
        value.name = name;
        value.enabled = enabled;
        value.kind = kind;
        value.time = time;
        value.date = date;
        value.days = days == null ? null : new ArrayList<>(days);
        value.reason = reason;
        return value;
    }

    public LocalTime localTime() {
        if (time == null || !time.matches("[0-2][0-9]:[0-5][0-9]")) {
            throw new IllegalArgumentException("Schedule time must be HH:mm in 24-hour time.");
        }
        return LocalTime.parse(time, DateTimeFormatter.ofPattern("HH:mm").withResolverStyle(ResolverStyle.STRICT));
    }

    public LocalDate localDate() {
        if (date == null || !date.matches("[0-9]{4}-[0-9]{2}-[0-9]{2}")) {
            throw new IllegalArgumentException("A one-off date must be yyyy-MM-dd.");
        }
        LocalDate parsed = LocalDate.parse(date, DateTimeFormatter.ISO_LOCAL_DATE);
        if (parsed.getYear() < 2000 || parsed.getYear() > 9998) {
            throw new IllegalArgumentException("A one-off year must be between 2000 and 9998.");
        }
        return parsed;
    }

    public void validate() {
        if (id == null || !id.matches("[A-Za-z0-9_-]{1,64}")) {
            throw new IllegalArgumentException("Schedule IDs must contain 1–64 letters, digits, dashes or underscores.");
        }
        StudioConfig.checkText(name, "Schedule name", 64, false);
        StudioConfig.checkText(reason, "Reason", 160, true);
        if (kind == null) throw new IllegalArgumentException("Choose a schedule type.");
        try {
            localTime();
            if (kind == Kind.ONCE) localDate();
        } catch (java.time.DateTimeException exception) {
            throw new IllegalArgumentException("Invalid schedule date or time: " + name, exception);
        }
        if (date == null || date.length() > 10) throw new IllegalArgumentException("Invalid schedule date.");
        if (days == null || days.size() > 7 || days.stream().anyMatch(day -> day == null || day < 1 || day > 7)
                || new HashSet<>(days).size() != days.size()) {
            throw new IllegalArgumentException("Weekdays must be unique values from Monday (1) to Sunday (7).");
        }
        if (kind == Kind.WEEKLY && days.isEmpty()) {
            throw new IllegalArgumentException("A weekly schedule needs at least one weekday.");
        }
    }
}
