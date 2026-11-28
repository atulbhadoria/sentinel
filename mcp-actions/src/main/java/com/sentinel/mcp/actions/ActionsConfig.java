package com.sentinel.mcp.actions;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.ApprovalTokens;
import java.time.Clock;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.web.client.RestClient;

@Configuration(proxyBeanMethods = false)
public class ActionsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    /** Fails startup if the approval secret is missing or shorter than 32 bytes. */
    @Bean
    ApprovalTokens approvalTokens(ActionsProperties properties) {
        return new ApprovalTokens(properties.approvalSecret());
    }

    @Bean
    ActionGate actionGate(ApprovalTokens tokens, Clock clock, ObjectMapper mapper) {
        return new ActionGate(tokens, clock, mapper);
    }

    @Bean
    ActionTools actionTools(ActionsProperties properties, ActionGate gate, RestClient.Builder http) {
        return new ActionTools(properties, gate, new TargetClient(http, properties.targetAdminToken()), new TicketLog());
    }

    @Bean
    ToolCallbackProvider actionToolCallbacks(ActionTools tools) {
        return MethodToolCallbackProvider.builder().toolObjects(tools).build();
    }
}
