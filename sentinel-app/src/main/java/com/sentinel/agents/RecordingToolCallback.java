package com.sentinel.agents;

import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.tool.execution.ToolExecutionException;
import org.springframework.ai.tool.metadata.ToolMetadata;

/** Decorates a tool so every call is budget-checked and recorded, whether it runs, fails or is refused. */
final class RecordingToolCallback implements ToolCallback {

    private final ToolCallback delegate;
    private final ToolCallRecorder recorder;

    RecordingToolCallback(ToolCallback delegate, ToolCallRecorder recorder) {
        this.delegate = delegate;
        this.recorder = recorder;
    }

    @Override
    public ToolDefinition getToolDefinition() {
        return delegate.getToolDefinition();
    }

    @Override
    public ToolMetadata getToolMetadata() {
        return delegate.getToolMetadata();
    }

    @Override
    public String call(String toolInput) {
        return call(toolInput, null);
    }

    @Override
    public String call(String toolInput, ToolContext toolContext) {
        String name = getToolDefinition().name();
        if (!recorder.tryBeginCall()) {
            // Not an error that stops the run: the model is told to conclude with what it has.
            // The round limit in AgentLoop remains the hard stop.
            String refusal = "Tool-call budget of " + recorder.maxCalls()
                    + " is exhausted; this call was not run. Give your final answer now with the evidence you have.";
            recorder.record(name, toolInput, refusal, false, 0);
            return refusal;
        }
        long start = System.nanoTime();
        try {
            String result = toolContext == null ? delegate.call(toolInput) : delegate.call(toolInput, toolContext);
            recorder.record(name, toolInput, result, true, elapsedMs(start));
            return result;
        } catch (ToolExecutionException e) {
            String reason = e.getCause() != null ? e.getCause().getMessage() : e.getMessage();
            recorder.record(name, toolInput, reason, false, elapsedMs(start));
            throw e;
        }
    }

    private static long elapsedMs(long startNanos) {
        return (System.nanoTime() - startNanos) / 1_000_000;
    }
}
