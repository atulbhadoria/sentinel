package com.sentinel.demo.faulty;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayDeque;
import java.util.Deque;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicLong;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;

/**
 * The service's recent logs, kept in memory and readable over HTTP for Sentinel's logs tool.
 * Repeated identical lines are rate-limited so the buffer shows variety, as real logs would.
 */
@Component
public class LogBuffer {

    public enum Level { DEBUG, INFO, WARN, ERROR }

    public record Line(Instant at, Level level, String message) {
    }

    static final int CAPACITY = 2000;
    private static final Logger log = LoggerFactory.getLogger("checkout");

    private final Deque<Line> lines = new ArrayDeque<>();
    private final ConcurrentHashMap<String, AtomicLong> lastByMessage = new ConcurrentHashMap<>();
    private final Clock clock;

    public LogBuffer(Clock clock) {
        this.clock = clock;
    }

    /** Records a line; the same message is kept at most once per {@code minGap}. */
    public void write(Level level, String message, Duration minGap) {
        long now = clock.millis();
        AtomicLong last = lastByMessage.computeIfAbsent(level + message, k -> new AtomicLong(0));
        long previous = last.get();
        if (now - previous < minGap.toMillis() || !last.compareAndSet(previous, now)) {
            return;
        }
        write(level, message);
    }

    public synchronized void write(Level level, String message) {
        switch (level) {
            case ERROR -> log.error(message);
            case WARN -> log.warn(message);
            default -> log.info(message);
        }
        lines.addLast(new Line(clock.instant(), level, message));
        while (lines.size() > CAPACITY) {
            lines.removeFirst();
        }
    }

    public synchronized List<Line> recent(String minLevel, Duration window, int limit) {
        Level min = Level.valueOf(minLevel.toUpperCase(Locale.ROOT));
        Instant since = clock.instant().minus(window);
        List<Line> matching = lines.stream()
                .filter(l -> !l.at().isBefore(since) && l.level().compareTo(min) >= 0)
                .toList();
        return matching.size() <= limit ? matching : matching.subList(matching.size() - limit, matching.size());
    }
}
