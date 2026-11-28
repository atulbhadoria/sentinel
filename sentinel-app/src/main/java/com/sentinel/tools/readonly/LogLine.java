package com.sentinel.tools.readonly;

import java.time.Instant;

/** One log line. {@code message} is untrusted text from the target service. */
public record LogLine(Instant at, LogLevel level, String message) {
}
