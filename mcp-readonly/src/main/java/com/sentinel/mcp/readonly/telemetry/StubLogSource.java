package com.sentinel.mcp.readonly.telemetry;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.Comparator;
import java.util.List;

/** Serves logs from {@link StubTelemetry}. */
public class StubLogSource implements LogSource {

    private final StubTelemetry telemetry;
    private final Clock clock;

    public StubLogSource(StubTelemetry telemetry, Clock clock) {
        this.telemetry = telemetry;
        this.clock = clock;
    }

    @Override
    public List<LogLine> fetch(String service, LogLevel minLevel, Duration window, int limit) {
        Instant now = clock.instant();
        List<LogLine> matching = telemetry.service(service).logs().stream()
                .filter(e -> e.secondsAgo() >= 0 && e.secondsAgo() <= window.toSeconds())
                .filter(e -> e.level().compareTo(minLevel) >= 0)
                .sorted(Comparator.comparingLong(StubTelemetry.Entry::secondsAgo).reversed())
                .map(e -> new LogLine(now.minusSeconds(e.secondsAgo()), e.level(), e.message()))
                .toList();
        // Keep the most recent lines when over the limit.
        return matching.size() <= limit ? matching : matching.subList(matching.size() - limit, matching.size());
    }
}
