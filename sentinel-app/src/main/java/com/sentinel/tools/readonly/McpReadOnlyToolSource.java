package com.sentinel.tools.readonly;

import io.modelcontextprotocol.client.McpSyncClient;
import java.util.Arrays;
import java.util.List;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.mcp.McpToolNamePrefixGenerator;
import org.springframework.ai.mcp.SyncMcpToolCallbackProvider;
import org.springframework.ai.tool.ToolCallback;

/** Read-only tools from the mcp-readonly server, filtered to {@link ReadOnlyTools#NAMES}. */
public class McpReadOnlyToolSource implements ReadOnlyToolSource {

    private static final Logger log = LoggerFactory.getLogger(McpReadOnlyToolSource.class);

    private final List<McpSyncClient> clients;

    public McpReadOnlyToolSource(List<McpSyncClient> clients) {
        this.clients = List.copyOf(clients);
    }

    @Override
    public List<ToolCallback> tools() {
        ToolCallback[] advertised = SyncMcpToolCallbackProvider.builder()
                .mcpClients(clients)
                .toolNamePrefixGenerator(McpToolNamePrefixGenerator.noPrefix())
                .build()
                .getToolCallbacks();
        List<ToolCallback> allowed = Arrays.stream(advertised)
                .filter(t -> ReadOnlyTools.NAMES.contains(t.getToolDefinition().name()))
                .toList();
        if (allowed.size() != advertised.length) {
            log.warn("ignoring tools outside the read-only allowlist: {}", Arrays.stream(advertised)
                    .map(t -> t.getToolDefinition().name())
                    .filter(n -> !ReadOnlyTools.NAMES.contains(n)).toList());
        }
        return allowed;
    }
}
