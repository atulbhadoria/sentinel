package com.sentinel.agents;

import com.sentinel.domain.ToolCallRecord;
import java.util.ArrayList;
import java.util.List;

/** Records every tool call in one agent run and enforces the tool-call budget. One instance per run. */
final class ToolCallRecorder {

    static final int MAX_SUMMARY = 500;

    private final int maxCalls;
    private final List<ToolCallRecord> calls = new ArrayList<>();
    private int started;

    ToolCallRecorder(int maxCalls) {
        this.maxCalls = maxCalls;
    }

    /** Reserves a call; false when the budget is spent and the call must not run. */
    synchronized boolean tryBeginCall() {
        if (started >= maxCalls) {
            return false;
        }
        started++;
        return true;
    }

    int maxCalls() {
        return maxCalls;
    }

    synchronized void record(String tool, String arguments, String result, boolean succeeded, long durationMs) {
        calls.add(new ToolCallRecord(tool, arguments, summarize(result), succeeded, durationMs));
    }

    synchronized List<ToolCallRecord> calls() {
        return List.copyOf(calls);
    }

    private static String summarize(String result) {
        if (result == null) {
            return "";
        }
        return result.length() <= MAX_SUMMARY ? result : result.substring(0, MAX_SUMMARY) + "...[truncated]";
    }

}
