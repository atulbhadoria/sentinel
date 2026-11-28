package com.sentinel.mcp.actions;

/** The call was refused before anything was done: bad parameters, outside limits, or not approved. */
public class ActionRejectedException extends RuntimeException {

    public ActionRejectedException(String message) {
        super(message);
    }
}
