package com.sentinel.mcp.actions;

import static com.github.tomakehurst.wiremock.client.WireMock.aResponse;
import static com.github.tomakehurst.wiremock.client.WireMock.post;
import static com.github.tomakehurst.wiremock.client.WireMock.postRequestedFor;
import static com.github.tomakehurst.wiremock.client.WireMock.urlEqualTo;
import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.github.tomakehurst.wiremock.WireMockServer;
import com.github.tomakehurst.wiremock.core.WireMockConfiguration;
import com.sentinel.common.ApprovalTokens;
import io.modelcontextprotocol.client.McpClient;
import io.modelcontextprotocol.client.McpSyncClient;
import io.modelcontextprotocol.client.transport.HttpClientStreamableHttpTransport;
import io.modelcontextprotocol.spec.McpSchema;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.boot.builder.SpringApplicationBuilder;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.core.io.ClassPathResource;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/** The action server over real MCP: contract, approval enforcement end to end, and fail-closed startup. */
@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT)
class ActionsMcpServerIT {

    static final WireMockServer TARGET = new WireMockServer(WireMockConfiguration.options().dynamicPort());

    static {
        TARGET.start();
    }

    @DynamicPropertySource
    static void props(DynamicPropertyRegistry registry) {
        registry.add("sentinel.actions.approval-secret", () -> ActionToolsTest.SECRET);
        registry.add("sentinel.actions.targets.checkout.base-url", TARGET::baseUrl);
        registry.add("sentinel.actions.feature-flags.base-url", TARGET::baseUrl);
    }

    @AfterAll
    static void stopTarget() {
        TARGET.stop();
    }

    @LocalServerPort
    int port;

    private McpSyncClient client;

    @BeforeEach
    void connect() {
        TARGET.resetAll();
        TARGET.stubFor(post(urlEqualTo("/admin/restart")).willReturn(aResponse().withStatus(200).withBody("ok")));
        client = McpClient.sync(HttpClientStreamableHttpTransport.builder("http://localhost:" + port).build())
                .requestTimeout(Duration.ofSeconds(20)).build();
        client.initialize();
    }

    @AfterEach
    void close() {
        client.closeGracefully();
    }

    @Test
    void exposesExactlyTheContractedActions() throws Exception {
        JsonNode contract = new ObjectMapper().readTree(new ClassPathResource("contracts/action-tools.json").getInputStream());
        Map<String, List<String>> expected = new HashMap<>();
        contract.get("tools").forEach(t -> {
            List<String> params = new ArrayList<>();
            t.get("parameters").forEach(p -> params.add(p.asText()));
            params.add("approvalToken");
            params.add("dryRun");
            expected.put(t.get("name").asText(), params);
        });

        Map<String, McpSchema.Tool> tools = client.listTools().tools().stream()
                .collect(Collectors.toMap(McpSchema.Tool::name, t -> t));

        assertThat(tools.keySet()).containsExactlyInAnyOrderElementsOf(expected.keySet());
        expected.forEach((name, params) -> {
            assertThat(tools.get(name).inputSchema().properties().keySet()).as(name).containsExactlyInAnyOrderElementsOf(params);
            assertThat(tools.get(name).inputSchema().required()).as(name + " required")
                    .doesNotContain("approvalToken", "dryRun");
            assertThat(tools.get(name).description()).startsWith("State-changing.");
        });
    }

    @Test
    void unapprovedCallIsAToolErrorAndNothingHappens() {
        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("restartService",
                Map.of("service", "checkout", "instanceLimit", 1)));

        assertThat(result.isError()).isTrue();
        assertThat(text(result)).contains("missing approval token");
        TARGET.verify(0, postRequestedFor(urlEqualTo("/admin/restart")));
    }

    @Test
    void approvedCallActs() {
        String token = new ApprovalTokens(ActionToolsTest.SECRET).sign(new ApprovalTokens.Claims("inc", "plan", 0,
                "restartService", ApprovalTokens.paramsDigest(Map.of("service", "checkout", "instanceLimit", 1)),
                "it-" + System.nanoTime(), "alice", Instant.now().plusSeconds(300)));

        McpSchema.CallToolResult result = client.callTool(new McpSchema.CallToolRequest("restartService",
                Map.of("service", "checkout", "instanceLimit", 1, "approvalToken", token)));

        assertThat(result.isError()).isNotEqualTo(Boolean.TRUE);
        assertThat(text(result)).contains("EXECUTED");
        TARGET.verify(1, postRequestedFor(urlEqualTo("/admin/restart")));
    }

    @Test
    void refusesToStartWithoutAnApprovalSecret() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(ActionsMcpServerApplication.class)
                .run("--server.port=0", "--sentinel.actions.approval-secret=").close())
                .hasStackTraceContaining("approvalSecret").hasStackTraceContaining("must not be blank");
    }

    @Test
    void refusesToStartWithAShortApprovalSecret() {
        assertThatThrownBy(() -> new SpringApplicationBuilder(ActionsMcpServerApplication.class)
                .run("--server.port=0", "--sentinel.actions.approval-secret=too-short").close())
                .hasStackTraceContaining("approval secret must be at least 32 bytes");
    }

    private static String text(McpSchema.CallToolResult result) {
        return result.content().stream().filter(McpSchema.TextContent.class::isInstance)
                .map(c -> ((McpSchema.TextContent) c).text()).collect(Collectors.joining());
    }
}
