package dev.anya.restartstudio.core;

import java.time.ZoneId;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Approved operator settings; runtime state is deliberately stored separately. */
public final class StudioConfig {
    public static final int MAX_SCHEDULES = 32;
    public static final int MAX_TEMPLATE_LENGTH = 512;
    public static final int MAX_EXPANDED_LENGTH = 2048;
    private static final Pattern PLACEHOLDER = Pattern.compile("\\{(remaining|seconds|time|reason|schedule)\\}");

    public int schema = 1;
    public long revision = 0;
    public boolean enabled = false;
    public String zoneId = "UTC";
    public List<Integer> warningSeconds = new ArrayList<>(List.of(600, 300, 60, 10));
    /** Maximum total deferral for one occurrence, rather than a per-click allowance. */
    public int maxDeferralMinutes = 60;
    public int maxDeferrals = 3;
    public boolean allowCancel = true;
    public String warningMessage = "&6[Server] &eStopping in {remaining}. &f{reason}";
    public String warningFallback = "[Server] Stopping in {remaining}. {reason}";
    public String finalMessage = "&6[Server] &eSaving and stopping now. &f{reason}";
    public String finalFallback = "[Server] Saving and stopping now. {reason}";
    public List<ScheduleSpec> schedules = new ArrayList<>();

    public StudioConfig copy() {
        StudioConfig value = new StudioConfig();
        value.schema = schema;
        value.revision = revision;
        value.enabled = enabled;
        value.zoneId = zoneId;
        value.warningSeconds = warningSeconds == null ? null : new ArrayList<>(warningSeconds);
        value.maxDeferralMinutes = maxDeferralMinutes;
        value.maxDeferrals = maxDeferrals;
        value.allowCancel = allowCancel;
        value.warningMessage = warningMessage;
        value.warningFallback = warningFallback;
        value.finalMessage = finalMessage;
        value.finalFallback = finalFallback;
        value.schedules = schedules == null ? null : schedules.stream().map(schedule -> schedule == null ? null : schedule.copy()).collect(java.util.stream.Collectors.toCollection(ArrayList::new));
        return value;
    }

    public void validate() {
        if (schema != 1) throw new IllegalArgumentException("Unsupported settings version.");
        if (revision < 0 || revision == Long.MAX_VALUE) throw new IllegalArgumentException("Invalid settings revision.");
        if (zoneId == null || zoneId.length() > 128) throw new IllegalArgumentException("Choose a valid time zone.");
        try {
            ZoneId.of(zoneId);
        } catch (java.time.DateTimeException exception) {
            throw new IllegalArgumentException("Unknown time zone: " + zoneId, exception);
        }
        if (warningSeconds == null || warningSeconds.size() > 12
                || warningSeconds.stream().anyMatch(second -> second == null || second < 1 || second > 86400)
                || new HashSet<>(warningSeconds).size() != warningSeconds.size()) {
            throw new IllegalArgumentException("Use up to 12 unique warning times between 1 and 86400 seconds.");
        }
        if (maxDeferralMinutes < 0 || maxDeferralMinutes > 120 || maxDeferrals < 0 || maxDeferrals > 10) {
            throw new IllegalArgumentException("Deferral limits must be 0–120 total minutes and 0–10 deferrals.");
        }
        checkText(warningMessage, "Warning template", MAX_TEMPLATE_LENGTH, false);
        checkText(warningFallback, "Warning fallback", MAX_TEMPLATE_LENGTH, false);
        checkText(finalMessage, "Final template", MAX_TEMPLATE_LENGTH, false);
        checkText(finalFallback, "Final fallback", MAX_TEMPLATE_LENGTH, false);
        checkExpansion(warningMessage, "Warning template");
        checkExpansion(warningFallback, "Warning fallback");
        checkExpansion(finalMessage, "Final template");
        checkExpansion(finalFallback, "Final fallback");
        if (schedules == null || schedules.size() > MAX_SCHEDULES) {
            throw new IllegalArgumentException("Use no more than " + MAX_SCHEDULES + " schedules.");
        }
        HashSet<String> ids = new HashSet<>();
        for (ScheduleSpec schedule : schedules) {
            if (schedule == null) throw new IllegalArgumentException("A schedule cannot be empty.");
            schedule.validate();
            if (!ids.add(schedule.id)) throw new IllegalArgumentException("Schedule IDs must be unique.");
        }
    }

    /** One-pass expansion bounds, matching the renderer: substituted text is not parsed again. */
    private static void checkExpansion(String template, String label) {
        int maximum = template.length();
        Matcher matcher = PLACEHOLDER.matcher(template);
        while (matcher.find()) {
            int replacement = switch (matcher.group(1)) {
                case "remaining" -> 32;
                case "seconds" -> 10;
                case "time" -> 80;
                case "reason" -> 160;
                case "schedule" -> 64;
                default -> throw new IllegalStateException("Unknown placeholder.");
            };
            maximum += replacement - matcher.group().length();
        }
        if (maximum > MAX_EXPANDED_LENGTH) {
            throw new IllegalArgumentException(label + " could exceed " + MAX_EXPANDED_LENGTH
                    + " displayed characters. Use fewer repeated placeholders.");
        }
    }

    public static void checkText(String text, String label, int maxLength, boolean allowEmpty) {
        if (text == null || text.length() > maxLength || (!allowEmpty && text.isBlank())) {
            throw new IllegalArgumentException(label + " must contain " + (allowEmpty ? "0" : "1") + "–" + maxLength + " characters.");
        }
        for (int index = 0; index < text.length(); index++) {
            char character = text.charAt(index);
            if (Character.isISOControl(character) || character == '\u2028' || character == '\u2029'
                    || (character >= '\u202a' && character <= '\u202e') || (character >= '\u2066' && character <= '\u2069')) {
                throw new IllegalArgumentException(label + " must be a single line without control characters.");
            }
            if (Character.isHighSurrogate(character)) {
                if (index + 1 >= text.length() || !Character.isLowSurrogate(text.charAt(++index))) {
                    throw new IllegalArgumentException(label + " contains invalid Unicode.");
                }
            } else if (Character.isLowSurrogate(character)) {
                throw new IllegalArgumentException(label + " contains invalid Unicode.");
            }
        }
    }
}
