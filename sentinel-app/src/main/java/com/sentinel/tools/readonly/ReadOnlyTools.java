package com.sentinel.tools.readonly;

import java.util.Set;

/**
 * The app's own allowlist of read-only tools. Whatever the MCP server advertises, agents are only
 * ever handed tools named here, so a misconfigured or compromised server cannot slip a
 * state-changing tool into an investigation. Kept in step with contracts/readonly-tools.json by a test.
 */
public final class ReadOnlyTools {

    public static final Set<String> NAMES = Set.of("queryMetrics", "fetchLogs", "recentDeployments", "searchRunbooks");

    private ReadOnlyTools() {
    }
}
