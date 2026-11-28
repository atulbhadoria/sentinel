package com.sentinel.tools.action;

import io.modelcontextprotocol.client.McpSyncClient;

/** Picks MCP clients by connection name, so read-only and action servers can never be mixed up. */
public final class McpConnections {

    public static final String READONLY = "readonly";
    public static final String ACTIONS = "actions";

    private McpConnections() {
    }

    /** Spring AI names each client "{client name} - {connection name}". */
    public static boolean is(McpSyncClient client, String connection) {
        String name = client.getClientInfo() == null ? "" : client.getClientInfo().name();
        return name.endsWith(" - " + connection);
    }
}
