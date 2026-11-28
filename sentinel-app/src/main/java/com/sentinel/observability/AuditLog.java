package com.sentinel.observability;

import com.sentinel.domain.AuditEntry;

/** Append-only record of every decision and action. Slice 2 replaces the logging implementation with a database table. */
public interface AuditLog {

    void record(AuditEntry entry);
}
