package com.sentinel.tools.action;

import com.sentinel.domain.ActionResult;
import java.util.Map;

/** Sends one action to the action MCP server. The only path from Sentinel to anything that changes state. */
public interface ActionClient {

    /**
     * @param tool          the action tool, e.g. {@code rollbackDeployment}
     * @param parameters    the approved parameters, exactly
     * @param approvalToken the step's signed approval; null only for a dry run
     */
    ActionResult call(String tool, Map<String, Object> parameters, String approvalToken, boolean dryRun);
}
