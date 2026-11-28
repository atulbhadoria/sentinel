package com.sentinel.support;

import com.sentinel.domain.ActionResult;
import com.sentinel.tools.action.ActionClient;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

/**
 * Stand-in for the action MCP server: records every call and answers like mcp-actions does
 * (the target's own answer is a JSON string under "response"). Tests can make a tool fail or be
 * refused at dry-run.
 */
public class FakeActionClient implements ActionClient {

    public record Call(String tool, Map<String, Object> parameters, String approvalToken, boolean dryRun) {
    }

    public final List<Call> calls = new CopyOnWriteArrayList<>();
    public volatile String failTool;
    public volatile String refuseDryRunTool;

    public void reset() {
        calls.clear();
        failTool = null;
        refuseDryRunTool = null;
    }

    public List<Call> executions() {
        return calls.stream().filter(c -> !c.dryRun()).toList();
    }

    @Override
    public ActionResult call(String tool, Map<String, Object> parameters, String approvalToken, boolean dryRun) {
        calls.add(new Call(tool, parameters, approvalToken, dryRun));
        if (dryRun) {
            return tool.equals(refuseDryRunTool)
                    ? new ActionResult(ActionResult.Status.REFUSED, "replicas must be between 1 and 10 (blast-radius limit)", Instant.now())
                    : new ActionResult(ActionResult.Status.DRY_RUN, "{\"status\":\"DRY_RUN\"}", Instant.now());
        }
        if (approvalToken == null) {
            return new ActionResult(ActionResult.Status.REFUSED, "not approved: missing approval token", Instant.now());
        }
        if (tool.equals(failTool)) {
            return new ActionResult(ActionResult.Status.FAILED, "{\"status\":\"FAILED\",\"httpStatus\":500}", Instant.now());
        }
        String response = switch (tool) {
            case "rollbackDeployment" -> "{\\\"previousVersion\\\":\\\"v2.14.0\\\",\\\"version\\\":\\\"" + parameters.get("version") + "\\\"}";
            case "scaleService" -> "{\\\"previousReplicas\\\":2}";
            default -> "{\\\"ok\\\":true}";
        };
        return new ActionResult(ActionResult.Status.EXECUTED,
                "{\"status\":\"EXECUTED\",\"action\":\"" + tool + "\",\"httpStatus\":200,\"response\":\"" + response + "\"}", Instant.now());
    }
}
