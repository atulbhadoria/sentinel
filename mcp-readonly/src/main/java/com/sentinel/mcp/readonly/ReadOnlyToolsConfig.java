package com.sentinel.mcp.readonly;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.mcp.readonly.deployments.DeploymentHistory;
import com.sentinel.mcp.readonly.deployments.StubDeploymentHistory;
import com.sentinel.mcp.readonly.runbooks.RunbookIngestor;
import com.sentinel.mcp.readonly.telemetry.LogSource;
import com.sentinel.mcp.readonly.telemetry.MetricsSource;
import com.sentinel.mcp.readonly.telemetry.StubLogSource;
import com.sentinel.mcp.readonly.telemetry.StubMetricsSource;
import com.sentinel.mcp.readonly.telemetry.StubTelemetry;
import com.sentinel.mcp.readonly.tools.DeploymentsTool;
import com.sentinel.mcp.readonly.tools.LogsTool;
import com.sentinel.mcp.readonly.tools.MetricsTool;
import com.sentinel.mcp.readonly.tools.RunbookSearchTool;
import java.nio.file.Path;
import java.time.Clock;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.io.Resource;

/** The read-only tools this server exposes over MCP. Telemetry and deployments are stubbed until Slice 3. */
@Configuration(proxyBeanMethods = false)
public class ReadOnlyToolsConfig {

    @Bean
    Clock clock() {
        return Clock.systemUTC();
    }

    @Bean
    StubTelemetry stubTelemetry(@Value("${sentinel.stubs.telemetry:classpath:stubs/telemetry.json}") Resource fixture,
                                ObjectMapper mapper) {
        return StubTelemetry.load(fixture, mapper);
    }

    @Bean
    MetricsSource metricsSource(StubTelemetry telemetry, Clock clock) {
        return new StubMetricsSource(telemetry, clock);
    }

    @Bean
    LogSource logSource(StubTelemetry telemetry, Clock clock) {
        return new StubLogSource(telemetry, clock);
    }

    @Bean
    DeploymentHistory deploymentHistory(
            @Value("${sentinel.stubs.deployments:classpath:stubs/deployments.json}") Resource fixture,
            ObjectMapper mapper, Clock clock) {
        return StubDeploymentHistory.load(fixture, mapper, clock);
    }

    @Bean
    ToolCallbackProvider readOnlyTools(MetricsSource metrics, LogSource logs, DeploymentHistory deployments,
                                       VectorStore store, ObjectMapper mapper) {
        return MethodToolCallbackProvider.builder()
                .toolObjects(new MetricsTool(metrics, mapper), new LogsTool(logs, mapper),
                        new DeploymentsTool(deployments, mapper), new RunbookSearchTool(store, mapper))
                .build();
    }

    @Bean
    RunbookIngestor runbookIngestor(VectorStore store) {
        return new RunbookIngestor(store);
    }

    @Bean
    @ConditionalOnProperty(name = "sentinel.rag.ingest-on-startup", havingValue = "true", matchIfMissing = true)
    ApplicationRunner ingestRunbooks(RunbookIngestor ingestor, @Value("${sentinel.rag.runbooks-dir:../demo/runbooks}") String dir) {
        return args -> {
            try {
                ingestor.ingest(Path.of(dir));
            } catch (RuntimeException e) {
                // Embeddings unavailable (no key, provider down): the other tools still work;
                // searchRunbooks returns errors until ingestion succeeds on a later start.
                LoggerFactory.getLogger(ReadOnlyToolsConfig.class)
                        .error("runbook ingestion failed; runbook search will be unavailable: {}", e.getMessage());
            }
        };
    }
}
