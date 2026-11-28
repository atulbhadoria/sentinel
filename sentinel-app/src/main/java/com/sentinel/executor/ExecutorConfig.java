package com.sentinel.executor;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.tools.action.ActionClient;
import com.sentinel.tools.action.McpActionClient;
import io.modelcontextprotocol.client.McpSyncClient;
import java.time.Clock;
import java.util.List;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/** The executor's connection to the action server. Agents are wired separately and never see it. */
@Configuration(proxyBeanMethods = false)
public class ExecutorConfig {

    @Bean
    ActionClient actionClient(List<McpSyncClient> mcpClients, ObjectMapper mapper, Clock clock) {
        return new McpActionClient(mcpClients, mapper, clock);
    }
}
