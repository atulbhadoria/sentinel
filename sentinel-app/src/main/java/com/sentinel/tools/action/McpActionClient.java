package com.sentinel.tools.action;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.ActionResult;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Clock;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/** {@link ActionClient} over MCP to the mcp-actions server (the "actions" client connection). */
public class McpActionClient implements ActionClient {

    private final List<McpSyncClient> clients;
    private final ObjectMapper mapper;
    private final Clock clock;

    public McpActionClient(List<McpSyncClient> clients, ObjectMapper mapper, Clock clock) {
        this.clients = clients.stream().filter(c -> McpConnections.is(c, McpConnections.ACTIONS)).toList();
        this.mapper = mapper;
        this.clock = clock;
    }

    @Override
    public ActionResult call(String tool, Map<String, Object> parameters, String approvalToken, boolean dryRun) {
        if (clients.isEmpty()) {
            throw new IllegalStateException("no MCP connection named '" + McpConnections.ACTIONS + "' is configured");
        }
        Map<String, Object> args = new LinkedHashMap<>(parameters);
        args.put("dryRun", dryRun);
        if (approvalToken != null) {
            args.put("approvalToken", approvalToken);
        }
        McpSchema.CallToolResult result = clients.get(0).callTool(new McpSchema.CallToolRequest(tool, args));
        String text = result.content().stream().filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text()).collect(Collectors.joining());
        if (Boolean.TRUE.equals(result.isError())) {
            return new ActionResult(ActionResult.Status.REFUSED, text, clock.instant());
        }
        return new ActionResult(statusOf(text), text, clock.instant());
    }

    private ActionResult.Status statusOf(String text) {
        try {
            JsonNode json = mapper.readTree(text);
            return switch (json.path("status").asText()) {
                case "EXECUTED" -> ActionResult.Status.EXECUTED;
                case "DRY_RUN" -> ActionResult.Status.DRY_RUN;
                default -> ActionResult.Status.FAILED;
            };
        } catch (Exception e) {
            return ActionResult.Status.FAILED;
        }
    }
}
