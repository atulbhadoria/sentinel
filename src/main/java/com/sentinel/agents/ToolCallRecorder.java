package com.sentinel.agents;

import com.sentinel.domain.ToolCallRecord;
import java.util.ArrayList;
import java.util.List;

/** Records every tool call in one diagnosis and enforces the tool-call budget. One instance per diagnosis. */
final class ToolCallRecorder {

    static final int MAX_SUMMARY = 500;

    private final int maxCalls;
    private final List<ToolCallRecord> calls = new ArrayList<>();
    private int started;

    ToolCallRecorder(int maxCalls) {
        this.maxCalls = maxCalls;
    }

    synchronized void beginCall(String tool) {
        if (started >= maxCalls) {
            throw new ToolBudgetExceededException("tool-call budget of " + maxCalls + " exhausted before calling " + tool);
        }
        started++;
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

    /** Thrown to abort the loop: not a tool error the model may retry around. */
    static final class ToolBudgetExceededException extends RuntimeException {
        ToolBudgetExceededException(String message) {
            super(message);
        }
    }
}
