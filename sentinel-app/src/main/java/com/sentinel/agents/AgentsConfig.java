package com.sentinel.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.tools.readonly.LogsTool;
import com.sentinel.tools.readonly.MetricsTool;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

/** Wires agents to the configured model and to their allowed tools. Each agent gets an explicit tool list. */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(DiagnosisAgentProperties.class)
public class AgentsConfig {

    @Bean
    DiagnosisAgent diagnosisAgent(ChatModel chatModel,
                                  ToolCallingManager toolCallingManager,
                                  MetricsTool metricsTool,
                                  LogsTool logsTool,
                                  StructuredOutputValidator validator,
                                  DiagnosisAgentProperties properties,
                                  ObjectMapper mapper,
                                  @Value("classpath:prompts/diagnosis-agent.v1.md") Resource systemPrompt) {
        // Read-only tools only. Action tools are never handed to an investigating agent.
        var tools = MethodToolCallbackProvider.builder()
                .toolObjects(metricsTool, logsTool)
                .build()
                .getToolCallbacks();
        return new DiagnosisAgent(chatModel, toolCallingManager, tools, validator, properties, mapper, systemPrompt);
    }
}
