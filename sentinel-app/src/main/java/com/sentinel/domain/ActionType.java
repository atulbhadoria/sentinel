package com.sentinel.domain;

/**
 * The allowlist of state-changing actions. A plan can only name one of these; the type system has
 * no way to express arbitrary command execution.
 */
public enum ActionType {
    RESTART_SERVICE("restartService"),
    SCALE_SERVICE("scaleService"),
    ROLLBACK_DEPLOYMENT("rollbackDeployment"),
    CLEAR_CACHE("clearCache"),
    TOGGLE_FEATURE_FLAG("toggleFeatureFlag"),
    OPEN_TICKET("openTicket");

    private final String toolName;

    ActionType(String toolName) {
        this.toolName = toolName;
    }

    /** The tool on the action MCP server that performs this action. */
    public String toolName() {
        return toolName;
    }
}
