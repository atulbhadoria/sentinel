package com.sentinel.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.guardrails.ActionCatalog;
import com.sentinel.llm.LlmProperties;
import com.sentinel.llm.UsageRecorder;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.tools.readonly.McpReadOnlyToolSource;
import com.sentinel.tools.readonly.ReadOnlyToolSource;
import io.modelcontextprotocol.client.McpSyncClient;
import java.util.List;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

/**
 * Wires the four agents. Each gets an explicit tool list: diagnosis gets the read-only tools,
 * the planner only runbook search, triage and critic none. No agent is ever given an action tool.
 */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties({AgentsProperties.class, LlmProperties.class})
public class AgentsConfig {

    @Bean
    ReadOnlyToolSource readOnlyToolSource(List<McpSyncClient> mcpClients) {
        return new McpReadOnlyToolSource(mcpClients);
    }

    @Bean
    AgentLoop agentLoop(ChatModel chatModel, ToolCallingManager toolCallingManager, LlmProperties llm, UsageRecorder usage) {
        return new AgentLoop(chatModel, toolCallingManager, llm::resolve, usage::record);
    }

    @Bean
    TriageAgent triageAgent(AgentLoop loop, StructuredOutputValidator validator, AgentsProperties props, ObjectMapper mapper) {
        return new TriageAgent(loop, validator, props.triage(), mapper);
    }

    @Bean
    DiagnosisAgent diagnosisAgent(AgentLoop loop, ReadOnlyToolSource tools, StructuredOutputValidator validator,
                                  AgentsProperties props, ObjectMapper mapper) {
        return new DiagnosisAgent(loop, tools, validator, props.diagnosis(), mapper);
    }

    @Bean
    RemediationPlannerAgent plannerAgent(AgentLoop loop, ReadOnlyToolSource tools, ActionCatalog catalog,
                                         StructuredOutputValidator validator, AgentsProperties props, ObjectMapper mapper) {
        return new RemediationPlannerAgent(loop, tools, catalog, validator, props.planner(), mapper);
    }

    @Bean
    CriticAgent criticAgent(AgentLoop loop, StructuredOutputValidator validator, AgentsProperties props, ObjectMapper mapper) {
        return new CriticAgent(loop, validator, props.critic(), mapper);
    }
}
