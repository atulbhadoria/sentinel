package com.sentinel.mcp.readonly;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.mcp.readonly.runbooks.RunbookIngestor;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.core.JdbcTemplate;

/**
 * The server as a client sees it: real MCP over HTTP, real Postgres + pgvector, seed runbooks
 * ingested, embeddings faked. Also the provider side of the read-only tool contract.
 */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT,
        properties = {"spring.ai.model.embedding=none", "sentinel.rag.runbooks-dir=../demo/runbooks"})
@Import(PgVectorTestConfig.class)
class ReadOnlyMcpServerIT {

    @LocalServerPort
    int port;

    @Autowired
    ObjectMapper mapper;

    @Autowired
    JdbcTemplate jdbc;

    @Autowired
    RunbookIngestor ingestor;

    private McpSyncClient client;

    @BeforeEach
    void connect() {
        client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port).build())
                .requestTimeout(Duration.ofSeconds(20))
                .build();
        client.initialize();
    }

    @AfterEach
    void close() {
        client.closeGracefully();
    }

    @Test
    void exposesExactlyTheContractedToolsWithTheirParameters() throws Exception {
        JsonNode contract = mapper.readTree(new ClassPathResource("contracts/readonly-tools.json").getInputStream());
        Map<String, List<String>> expected = new java.util.TreeMap<>();
        contract.get("tools").forEach(t -> {
            List<String> params = new ArrayList<>();
            t.get("parameters").forEach(p -> params.add(p.asText()));
            expected.put(t.get("name").asText(), params);
        });

        List<McpSchema.Tool> tools = client.listTools().tools();
        Map<String, List<String>> actual = tools.stream().collect(Collectors.toMap(
                McpSchema.Tool::name, t -> List.copyOf(t.inputSchema().properties().keySet()), (a, b) -> a, java.util.TreeMap::new));

        assertThat(actual.keySet()).isEqualTo(expected.keySet());
        expected.forEach((name, params) -> {
            assertThat(actual.get(name)).as(name + " parameters").containsExactlyInAnyOrderElementsOf(params);
            McpSchema.Tool tool = tools.stream().filter(t -> t.name().equals(name)).findFirst().orElseThrow();
            assertThat(tool.inputSchema().required()).as(name + " required").containsExactlyInAnyOrderElementsOf(params);
            assertThat(tool.description()).as(name + " declares itself read-only").startsWith("Read-only.");
        });
    }

    @Test
    void queryMetricsReturnsWrappedTelemetry() {
        String text = call("queryMetrics", Map.of("service", "checkout",
                "metric", "db_pool_active_connections", "window", "30m"));

        assertThat(text).startsWith("<untrusted_data source=\"metrics\">").contains("\"samples\"");
    }

    @Test
    void recentDeploymentsShowsTheDeployBeforeTheIncident() {
        String text = call("recentDeployments", Map.of("service", "checkout"));

        assertThat(text).startsWith("<untrusted_data source=\"deployments\">")
                .contains("v2.14.0").contains("order search by customer email");
    }

    @Test
    void searchRunbooksFindsThePoolExhaustionRunbook() throws Exception {
        ingestor.ingest(Path.of("../demo/runbooks")); // startup ingestion runs in the background
        String text = call("searchRunbooks", Map.of("query", "database connection pool exhausted HikariPool timeouts"));

        assertThat(text).startsWith("<untrusted_data source=\"runbooks\">");
        JsonNode results = mapper.readTree(text.substring(text.indexOf('\n') + 1, text.lastIndexOf('\n'))).get("results");
        assertThat(results).isNotEmpty();
        List<String> sources = new ArrayList<>();
        results.forEach(r -> sources.add(r.get("source").asText()));
        assertThat(sources).anyMatch(s -> s.contains("connection-pool") || s.contains("pool-exhaustion"));
    }

    @Test
    void invalidArgumentsComeBackAsToolErrorsNotServerFailures() {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("queryMetrics",
                Map.of("service", "checkout; rm -rf /", "metric", "cpu_usage_ratio", "window", "30m")));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("invalid service name");
    }

    @Test
    void ingestionIsIdempotent() {
        int first = ingestor.ingest(Path.of("../demo/runbooks"));
        Integer before = jdbc.queryForObject("select count(*) from rag.runbook_chunks", Integer.class);
        assertThat(before).isEqualTo(first);

        int stored = ingestor.ingest(Path.of("../demo/runbooks"));

        assertThat(stored).isEqualTo(before);
        assertThat(jdbc.queryForObject("select count(*) from rag.runbook_chunks", Integer.class)).isEqualTo(before);
    }

    private String call(String tool, Map<String, Object> args) {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest(tool, args));
        assertThat(result.isError()).as(text(result)).isNotEqualTo(Boolean.TRUE);
        return text(result);
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream()
                .filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text())
                .collect(Collectors.joining());
    }
}
