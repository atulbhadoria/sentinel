package com.sentinel.domain;

/**
 * A tool call that actually happened, recorded by Sentinel rather than reported by the model.
 *
 * @param arguments     the raw JSON arguments the model sent
 * @param resultSummary truncated tool output, or the error if the call failed
 */
public record ToolCallRecord(String tool, String arguments, String resultSummary, boolean succeeded, long durationMs) {
}
