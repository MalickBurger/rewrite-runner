package io.github.skhokhlov.rewriterunner.config;

import java.time.Duration;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Parses user-facing timeout values such as {@code 120s}, {@code 10m}, {@code 30000ms}, or {@code
 * PT2M}.
 */
public final class DurationParser {
    private static final Pattern HUMAN_DURATION_PATTERN = Pattern.compile("^(\\d+)(ms|s|m|h|d)$");

    private DurationParser() {}

    public static Duration parse(String value) {
        return parse(value, "duration");
    }

    public static Duration parse(String value, String fieldName) {
        String text = value.strip();
        if (text.isEmpty()) {
            throw new IllegalArgumentException(fieldName + " must not be empty");
        }

        Duration duration;
        Matcher match = HUMAN_DURATION_PATTERN.matcher(text.toLowerCase(Locale.ROOT));
        if (match.matches()) {
            long amount = Long.parseLong(match.group(1));
            duration =
                    switch (match.group(2)) {
                        case "ms" -> Duration.ofMillis(amount);
                        case "s" -> Duration.ofSeconds(amount);
                        case "m" -> Duration.ofMinutes(amount);
                        case "h" -> Duration.ofHours(amount);
                        case "d" -> Duration.ofDays(amount);
                        default -> throw new IllegalStateException("unreachable");
                    };
        } else {
            duration = parseIsoDuration(text, fieldName);
        }

        return requirePositive(duration, fieldName);
    }

    public static Duration requirePositive(Duration duration, String fieldName) {
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(fieldName + " must be greater than 0: " + duration);
        }
        return duration;
    }

    public static int toMillisInt(Duration duration, String fieldName) {
        requirePositive(duration, fieldName);
        long millis = duration.toMillis();
        if (millis <= 0) {
            throw new IllegalArgumentException(fieldName + " must be at least 1ms: " + duration);
        }
        if (millis > Integer.MAX_VALUE) {
            throw new IllegalArgumentException(
                    fieldName + " must be <= " + Integer.MAX_VALUE + "ms: " + duration);
        }
        return (int) millis;
    }

    private static Duration parseIsoDuration(String text, String fieldName) {
        if (!text.regionMatches(true, 0, "P", 0, 1)) {
            throw new IllegalArgumentException(
                    fieldName
                            + " must include a duration unit (ms, s, m, h, d) or use ISO-8601, "
                            + "for example 120s or PT2M");
        }
        try {
            return Duration.parse(text.toUpperCase(Locale.ROOT));
        } catch (Exception e) {
            throw new IllegalArgumentException(
                    fieldName
                            + " must include a valid duration unit (ms, s, m, h, d) or "
                            + "ISO-8601 value, for example 120s or PT2M",
                    e);
        }
    }
}
