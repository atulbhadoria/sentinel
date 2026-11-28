package com.sentinel.mcp.actions;

import com.sentinel.common.Identifiers;
import java.net.URI;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.regex.Pattern;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/**
 * The six allowlisted actions. Each validates its parameters and blast-radius limits, then goes
 * through {@link ActionGate}, which refuses anything without a matching human approval. Agents
 * never see these tools; only Sentinel's executor calls them.
 */
public class ActionTools {

    private static final Pattern SERVICE = Pattern.compile(Identifiers.SERVICE);
    private static final Pattern VERSION = Pattern.compile("^v?\\d{1,4}\\.\\d{1,4}\\.\\d{1,4}$");
    private static final Pattern CACHE_KEY = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9:_.-]{0,127}$");
    private static final Pattern FLAG = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");
    static final int MAX_SUMMARY = 200;
    static final int MAX_DETAILS = 4000;

    private static final String TOKEN_DESC = "Approval token issued by Sentinel for exactly this action and parameters";
    private static final String DRY_RUN_DESC = "true to describe the call without contacting the target (no approval needed)";

    private final ActionsProperties properties;
    private final ActionGate gate;
    private final TargetClient client;
    private final TicketLog tickets;

    public ActionTools(ActionsProperties properties, ActionGate gate, TargetClient client, TicketLog tickets) {
        this.properties = properties;
        this.gate = gate;
        this.client = client;
        this.tickets = tickets;
    }

    @Tool(name = "restartService", description = "State-changing. Restart up to instanceLimit instances of a service, one at a time.")
    public String restartService(@ToolParam(description = "Service name") String service,
                                 @ToolParam(description = "How many instances to restart") int instanceLimit,
                                 @ToolParam(description = TOKEN_DESC, required = false) String approvalToken,
                                 @ToolParam(description = DRY_RUN_DESC, required = false) Boolean dryRun) {
        URI base = target(service);
        int max = properties.limits().maxRestartInstances();
        if (instanceLimit < 1 || instanceLimit > max) {
            throw new ActionRejectedException("instanceLimit must be between 1 and " + max + " (blast-radius limit)");
        }
        Map<String, Object> body = Map.of("instanceLimit", instanceLimit);
        return post("restartService", params("service", service, "instanceLimit", instanceLimit),
                approvalToken, dryRun, base.resolve("/admin/restart"), body);
    }

    @Tool(name = "scaleService", description = "State-changing. Set the number of replicas of a service.")
    public String scaleService(@ToolParam(description = "Service name") String service,
                               @ToolParam(description = "Target replica count") int replicas,
                               @ToolParam(description = TOKEN_DESC, required = false) String approvalToken,
                               @ToolParam(description = DRY_RUN_DESC, required = false) Boolean dryRun) {
        URI base = target(service);
        ActionsProperties.Limits l = properties.limits();
        if (replicas < l.minReplicas() || replicas > l.maxReplicas()) {
            throw new ActionRejectedException("replicas must be between " + l.minReplicas() + " and " + l.maxReplicas()
                    + " (blast-radius limit)");
        }
        return post("scaleService", params("service", service, "replicas", replicas),
                approvalToken, dryRun, base.resolve("/admin/scale"), Map.of("replicas", replicas));
    }

    @Tool(name = "rollbackDeployment", description = "State-changing. Roll a service back to a previous version.")
    public String rollbackDeployment(@ToolParam(description = "Service name") String service,
                                     @ToolParam(description = "Version to roll back to, e.g. v2.13.2") String version,
                                     @ToolParam(description = TOKEN_DESC, required = false) String approvalToken,
                                     @ToolParam(description = DRY_RUN_DESC, required = false) Boolean dryRun) {
        URI base = target(service);
        if (version == null || !VERSION.matcher(version).matches()) {
            throw new ActionRejectedException("version must look like v1.2.3");
        }
        return post("rollbackDeployment", params("service", service, "version", version),
                approvalToken, dryRun, base.resolve("/admin/rollback"), Map.of("version", version));
    }

    @Tool(name = "clearCache", description = "State-changing. Clear cache entries under one key prefix of a service.")
    public String clearCache(@ToolParam(description = "Service name") String service,
                             @ToolParam(description = "Key prefix to clear; clearing everything is not allowed") String cacheKey,
                             @ToolParam(description = TOKEN_DESC, required = false) String approvalToken,
                             @ToolParam(description = DRY_RUN_DESC, required = false) Boolean dryRun) {
        URI base = target(service);
        if (cacheKey == null || !CACHE_KEY.matcher(cacheKey).matches()) {
            throw new ActionRejectedException("cacheKey must be a specific key prefix (no wildcards, no full clears)");
        }
        return post("clearCache", params("service", service, "cacheKey", cacheKey),
                approvalToken, dryRun, base.resolve("/admin/cache/clear"), Map.of("cacheKey", cacheKey));
    }

    @Tool(name = "toggleFeatureFlag", description = "State-changing. Turn a feature flag on or off.")
    public String toggleFeatureFlag(@ToolParam(description = "Flag name") String flag,
                                    @ToolParam(description = "true to enable, false to disable") boolean state,
                                    @ToolParam(description = TOKEN_DESC, required = false) String approvalToken,
                                    @ToolParam(description = DRY_RUN_DESC, required = false) Boolean dryRun) {
        if (flag == null || !FLAG.matcher(flag).matches()) {
            throw new ActionRejectedException("invalid flag name: " + flag);
        }
        URI url = properties.featureFlags().baseUrl().resolve("/admin/flags/" + flag);
        return post("toggleFeatureFlag", params("flag", flag, "state", state),
                approvalToken, dryRun, url, Map.of("enabled", state));
    }

    @Tool(name = "openTicket", description = "State-changing. Open a ticket for the owning team.")
    public String openTicket(@ToolParam(description = "One-line summary") String summary,
                             @ToolParam(description = "Details for the owning team") String details,
                             @ToolParam(description = TOKEN_DESC, required = false) String approvalToken,
                             @ToolParam(description = DRY_RUN_DESC, required = false) Boolean dryRun) {
        if (summary == null || summary.isBlank() || summary.length() > MAX_SUMMARY) {
            throw new ActionRejectedException("summary must be 1 to " + MAX_SUMMARY + " characters");
        }
        if (details == null || details.length() > MAX_DETAILS) {
            throw new ActionRejectedException("details must be at most " + MAX_DETAILS + " characters");
        }
        Map<String, Object> params = params("summary", summary, "details", details);
        return gate.run("openTicket", params, approvalToken, Boolean.TRUE.equals(dryRun),
                new ActionGate.TargetCall("RECORD", "ticket-log", params), () -> tickets.open(summary, details));
    }

    private String post(String action, Map<String, Object> params, String token, Boolean dryRun, URI url,
                        Map<String, Object> body) {
        return gate.run(action, params, token, Boolean.TRUE.equals(dryRun),
                new ActionGate.TargetCall("POST", url.toString(), body), () -> client.post(url, body));
    }

    private URI target(String service) {
        if (service == null || !SERVICE.matcher(service).matches()) {
            throw new ActionRejectedException("invalid service name: " + service);
        }
        ActionsProperties.Target target = properties.targets().get(service);
        if (target == null) {
            throw new ActionRejectedException("service " + service + " is not a registered target");
        }
        return target.baseUrl();
    }

    private static Map<String, Object> params(Object... kv) {
        Map<String, Object> map = new LinkedHashMap<>();
        for (int i = 0; i < kv.length; i += 2) {
            map.put((String) kv[i], kv[i + 1]);
        }
        return map;
    }
}
