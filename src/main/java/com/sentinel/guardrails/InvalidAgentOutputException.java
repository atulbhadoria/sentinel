package com.sentinel.guardrails;

/** An agent produced output that does not match its schema or constraints. Never passed downstream. */
public class InvalidAgentOutputException extends RuntimeException {

    public InvalidAgentOutputException(String message) {
        super(message);
    }

    public InvalidAgentOutputException(String message, Throwable cause) {
        super(message, cause);
    }
}
