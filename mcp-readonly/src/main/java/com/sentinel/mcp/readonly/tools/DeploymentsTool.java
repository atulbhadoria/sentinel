package com.sentinel.mcp.readonly.tools;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.UntrustedContent;
import com.sentinel.mcp.readonly.deployments.DeploymentHistory;
import java.util.Map;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;

/** Read-only investigation tool: recent deployments of one service. */
public class DeploymentsTool {

    static final int MAX_DEPLOYMENTS = 10;

    private final DeploymentHistory history;
    private final ObjectMapper mapper;

    public DeploymentsTool(DeploymentHistory history, ObjectMapper mapper) {
        this.history = history;
        this.mapper = mapper;
    }

    @Tool(name = "recentDeployments", resultConverter = PlainTextResultConverter.class, description = """
            Read-only. Returns up to 10 of the most recent deployments of one service, newest first, \
            with version, previous version, time and change summary. Use it to check whether a problem \
            started right after a deploy.""")
    public String recentDeployments(
            @ToolParam(description = "Service name, lowercase, e.g. checkout") String service) {
        String svc = ToolArguments.service(service);
        try {
            return UntrustedContent.wrap("deployments", mapper.writeValueAsString(Map.of(
                    "service", svc, "deployments", history.recent(svc, MAX_DEPLOYMENTS))));
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize deployments", e);
        }
    }
}
