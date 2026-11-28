package com.sentinel.mcp.readonly.telemetry;

/** Log severities the logs tool can filter on; a filter returns that level and above. */
public enum LogLevel {
    DEBUG, INFO, WARN, ERROR;

    public static LogLevel parse(String level) {
        if (level == null) {
            throw new IllegalArgumentException("level is required (DEBUG, INFO, WARN, ERROR)");
        }
        try {
            return valueOf(level.trim().toUpperCase(java.util.Locale.ROOT));
        } catch (IllegalArgumentException e) {
            throw new IllegalArgumentException("level must be DEBUG, INFO, WARN or ERROR, got: " + level);
        }
    }
}
