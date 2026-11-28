package com.sentinel;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.autoconfigure.web.servlet.AutoConfigureMockMvc;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import com.sentinel.support.FakeReadOnlyToolsConfig;
import com.sentinel.support.PostgresTestConfig;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

/**
 * Slice 1 acceptance, wired end to end: the seeded alert goes in over HTTP, the real agent, tools,
 * guardrails and audit log run, and only the model is scripted.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import({FakeReadOnlyToolsConfig.class, PostgresTestConfig.class})
class SeededAlertDiagnosisTest {

    @Autowired
    private MockMvc mvc;

    @MockitoBean
    private ChatModel chatModel;

    @Test
    void seededAlertProducesAStructuredHypothesis() throws Exception {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("1", "queryMetrics",
                        "{\"service\":\"checkout\",\"metric\":\"db_pool_active_connections\",\"window\":\"1h\"}"),
                toolCall("2", "fetchLogs", "{\"service\":\"checkout\",\"level\":\"WARN\",\"window\":\"30m\"}"),
                new ChatResponse(List.of(new Generation(new AssistantMessage("""
                        {"rootCause": "DB connection pool exhausted by a slow unindexed orders query",
                         "confidence": 0.85,
                         "evidence": [
                           {"tool": "queryMetrics", "observation": "active connections pinned at max 10", "reference": "last 20m"},
                           {"tool": "fetchLogs", "observation": "HikariPool timeouts after 8s seq scan", "reference": "WARN Slow query"}]}
                        """)))));

        String body = mvc.perform(post("/api/dev/diagnose").contentType(MediaType.APPLICATION_JSON)
                        .content(Files.readString(Path.of("../demo/datasets/seed-alert-checkout-latency.json"))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DIAGNOSED"))
                .andExpect(jsonPath("$.hypothesis.confidence").value(0.85))
                .andExpect(jsonPath("$.hypothesis.toolCalls.length()").value(2))
                .andExpect(jsonPath("$.hypothesis.toolCalls[0].succeeded").value(true))
                .andExpect(jsonPath("$.hypothesis.toolCalls[1].tool").value("fetchLogs"))
                .andReturn().getResponse().getContentAsString();

        // Real tool output from the bundled fixture was recorded.
        assertThat(body).contains("HikariPool");
    }

    private static ChatResponse toolCall(String id, String name, String args) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, args))).build())));
    }
}
