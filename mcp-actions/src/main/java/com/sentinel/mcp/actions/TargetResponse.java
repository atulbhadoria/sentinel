package com.sentinel.mcp.actions;

/** What a target's admin endpoint answered. {@code body} is untrusted text, truncated. */
public record TargetResponse(int status, String body) {

    static final int MAX_BODY = 500;

    public TargetResponse {
        body = body == null ? "" : body.length() <= MAX_BODY ? body : body.substring(0, MAX_BODY) + "...[truncated]";
    }

    public boolean success() {
        return status >= 200 && status < 300;
    }
}
