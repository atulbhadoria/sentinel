package com.sentinel.mcp.readonly.telemetry;

import java.time.Duration;
import java.util.List;

/** Read-only access to service logs. Slice 1 uses a stub. */
public interface LogSource {

    /** Lines at {@code minLevel} or above over the last {@code window}, oldest first, at most {@code limit}. */
    List<LogLine> fetch(String service, LogLevel minLevel, Duration window, int limit);
}
