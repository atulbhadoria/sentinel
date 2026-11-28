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
import com.sentinel.mcp.readonly.live.OpsEndpoints;
import com.sentinel.mcp.readonly.live.PrometheusMetricsSource;
import com.sentinel.mcp.readonly.live.TelemetryProperties;
import java.nio.file.Path;
import java.time.Duration;
import java.time.Clock;
import org.slf4j.LoggerFactory;
import org.springframework.ai.tool.ToolCallbackProvider;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.ai.vectorstore.VectorStore;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.ApplicationRunner;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Bean;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;
import org.springframework.core.io.Resource;

/** The read-only tools this server exposes over MCP, over stub fixtures or live telemetry ({@code sentinel.telemetry.mode}). */
@Configuration(proxyBeanMethods = false)
@EnableConfigurationProperties(TelemetryProperties.class)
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
    RestClient telemetryHttp(RestClient.Builder builder) {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(Duration.ofSeconds(3));
        factory.setReadTimeout(Duration.ofSeconds(10));
        return builder.requestFactory(factory).build();
    }

    @Bean
    MetricsSource metricsSource(TelemetryProperties telemetry, StubTelemetry stub, RestClient telemetryHttp, Clock clock) {
        return telemetry.live() ? new PrometheusMetricsSource(telemetryHttp, telemetry.prometheusUrl(), clock)
                : new StubMetricsSource(stub, clock);
    }

    @Bean
    LogSource logSource(TelemetryProperties telemetry, StubTelemetry stub, RestClient telemetryHttp, Clock clock) {
        return telemetry.live() ? new OpsEndpoints(telemetryHttp, telemetry)::fetch : new StubLogSource(stub, clock);
    }

    @Bean
    DeploymentHistory deploymentHistory(TelemetryProperties telemetry, RestClient telemetryHttp,
            @Value("${sentinel.stubs.deployments:classpath:stubs/deployments.json}") Resource fixture,
            ObjectMapper mapper, Clock clock) {
        return telemetry.live() ? new OpsEndpoints(telemetryHttp, telemetry)::recent
                : StubDeploymentHistory.load(fixture, mapper, clock);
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
        // In the background: the tools serve requests while runbooks are embedded.
        return args -> Thread.ofVirtual().name("runbook-ingestion").start(() -> {
            try {
                ingestor.ingest(Path.of(dir));
            } catch (RuntimeException e) {
                // Embeddings unavailable (no key, provider down): the other tools still work;
                // searchRunbooks returns errors until ingestion succeeds on a later start.
                LoggerFactory.getLogger(ReadOnlyToolsConfig.class)
                        .error("runbook ingestion failed; runbook search will be unavailable: {}", e.getMessage());
            }
        });
    }
}
