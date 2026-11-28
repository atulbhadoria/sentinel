package com.sentinel.agents;

/** An agent run could not complete (budget exhausted, no answer, ...). Distinct from rejected output. */
public class AgentException extends RuntimeException {

    public AgentException(String message) {
        super(message);
    }
}
