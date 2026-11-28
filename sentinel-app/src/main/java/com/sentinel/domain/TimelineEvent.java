package com.sentinel.domain;

import java.time.Instant;

/** One entry in an incident's timeline. */
public record TimelineEvent(Instant at, String step, String detail) {
}
