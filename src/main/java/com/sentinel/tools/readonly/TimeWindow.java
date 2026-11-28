package com.sentinel.tools.readonly;

import java.time.Duration;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** Parses look-back windows like "15m", "2h" or "1d", bounded so a tool call cannot ask for unbounded data. */
public final class TimeWindow {

    static final Duration MAX = Duration.ofHours(24);
    private static final Pattern FORMAT = Pattern.compile("^(\\d{1,4})([smhd])$");

    private TimeWindow() {
    }

    public static Duration parse(String window) {
        Matcher m = window == null ? null : FORMAT.matcher(window.trim());
        if (m == null || !m.matches()) {
            throw new IllegalArgumentException("window must look like 30s, 15m, 2h or 1d, got: " + window);
        }
        long amount = Long.parseLong(m.group(1));
        Duration d = switch (m.group(2)) {
            case "s" -> Duration.ofSeconds(amount);
            case "m" -> Duration.ofMinutes(amount);
            case "h" -> Duration.ofHours(amount);
            default -> Duration.ofDays(amount);
        };
        if (d.isZero() || d.compareTo(MAX) > 0) {
            throw new IllegalArgumentException("window must be between 1s and 24h, got: " + window);
        }
        return d;
    }
}
