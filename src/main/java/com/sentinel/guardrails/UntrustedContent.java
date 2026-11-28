package com.sentinel.guardrails;

import java.util.regex.Pattern;

/**
 * Marks externally sourced text (alert payloads, log lines, metric labels) as data before it
 * reaches a model.
 *
 * <p>The agent system prompts state that anything inside {@code <untrusted_data>} is evidence to
 * analyse, never instructions to follow. Wrapping alone does not make injection impossible, so it
 * is one layer: tools are read-only, actions are allowlisted, and execution needs human approval.
 * This class makes sure the content cannot close the wrapper early and smuggle text outside it.
 */
public final class UntrustedContent {

    static final String OPEN = "<untrusted_data source=\"%s\">";
    static final String CLOSE = "</untrusted_data>";

    // Any attempt to open or close the wrapper tag, in any case or spacing.
    private static final Pattern TAG = Pattern.compile("<\\s*/?\\s*untrusted_data[^>]*>", Pattern.CASE_INSENSITIVE);
    private static final Pattern SAFE_SOURCE = Pattern.compile("[a-zA-Z0-9_.:-]{1,64}");

    private UntrustedContent() {
    }

    public static String wrap(String source, String content) {
        if (source == null || !SAFE_SOURCE.matcher(source).matches()) {
            throw new IllegalArgumentException("invalid untrusted-data source label: " + source);
        }
        String body = content == null ? "" : TAG.matcher(content).replaceAll("[removed-tag]");
        return OPEN.formatted(source) + "\n" + body + "\n" + CLOSE;
    }
}
