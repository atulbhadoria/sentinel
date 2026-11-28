package com.sentinel.agents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.ToolCallRecord;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.support.TestJson;
import com.sentinel.tools.readonly.LogsTool;
import com.sentinel.tools.readonly.MetricsTool;
import com.sentinel.tools.readonly.StubLogSource;
import com.sentinel.tools.readonly.StubMetricsSource;
import com.sentinel.tools.readonly.StubTelemetry;
import jakarta.validation.Validation;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.tool.method.MethodToolCallbackProvider;
import org.springframework.core.io.ClassPathResource;

/**
 * The DiagnosisAgent's loop, with the LLM mocked and real tools over the bundled fixture.
 * Every model turn is scripted, so these tests are deterministic and free.
 */
class DiagnosisAgentTest {

    private static final String METRICS_ARGS =
            "{\"service\":\"checkout\",\"metric\":\"http_request_duration_p99_seconds\",\"window\":\"30m\"}";
    private static final String LOGS_ARGS = "{\"service\":\"checkout\",\"level\":\"WARN\",\"window\":\"30m\"}";
    private static final String GOOD_ANSWER = """
            ```json
            {"rootCause": "DB connection pool exhausted by a slow unindexed orders query",
             "confidence": 0.86,
             "evidence": [
               {"tool": "queryMetrics", "observation": "p99 latency jumped from 0.24s to ~3s", "reference": "last 20m"},
               {"tool": "fetchLogs", "observation": "HikariPool connection timeouts and 8s seq-scan query", "reference": "WARN Slow query"}
             ]}
            ```""";

    private final ObjectMapper mapper = TestJson.mapper();
    private final ChatModel chatModel = mock(ChatModel.class);

    private DiagnosisAgent agent(int maxToolCalls, int maxRounds) {
        Clock clock = Clock.fixed(Instant.parse("2026-11-28T12:00:00Z"), ZoneOffset.UTC);
        StubTelemetry telemetry = StubTelemetry.load(new ClassPathResource("stubs/telemetry.json"), mapper);
        var tools = MethodToolCallbackProvider.builder()
                .toolObjects(new MetricsTool(new StubMetricsSource(telemetry, clock), mapper),
                        new LogsTool(new StubLogSource(telemetry, clock), mapper))
                .build().getToolCallbacks();
        return new DiagnosisAgent(chatModel, ToolCallingManager.builder().build(), tools,
                new StructuredOutputValidator(Validation.buildDefaultValidatorFactory().getValidator()),
                new DiagnosisAgentProperties("test-model", 0.0, maxToolCalls, maxRounds),
                mapper, new ClassPathResource("prompts/diagnosis-agent.v1.md"));
    }

    private DiagnosisAgent agent() {
        return agent(8, 6);
    }

    @Test
    void investigatesWithBothToolsAndReturnsAValidatedHypothesis() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics", METRICS_ARGS),
                toolCall("c2", "fetchLogs", LOGS_ARGS),
                answer(GOOD_ANSWER));

        Hypothesis h = agent().diagnose(incident());

        assertThat(h.rootCause()).contains("connection pool");
        assertThat(h.confidence()).isEqualTo(0.86);
        assertThat(h.evidence()).hasSize(2);
        assertThat(h.toolCalls()).extracting(ToolCallRecord::tool).containsExactly("queryMetrics", "fetchLogs");
        assertThat(h.toolCalls()).allMatch(ToolCallRecord::succeeded);
        assertThat(h.toolCalls().get(0).arguments()).isEqualTo(METRICS_ARGS);
        verify(chatModel, times(3)).call(any(Prompt.class));
    }

    @Test
    void firstPromptCarriesVersionedSystemPromptWrappedAlertSchemaAndOnlyReadOnlyTools() throws Exception {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics", METRICS_ARGS), answer(GOOD_ANSWER.replace(
                        "{\"tool\": \"fetchLogs\", \"observation\": \"HikariPool connection timeouts and 8s seq-scan query\", \"reference\": \"WARN Slow query\"}", "")
                        .replace("\"last 20m\"},", "\"last 20m\"}")));

        agent().diagnose(incident());

        Prompt first = prompts(2).get(0);
        List<Message> messages = first.getInstructions();
        assertThat(messages.get(0)).isInstanceOf(SystemMessage.class);
        assertThat(messages.get(0).getText())
                .isEqualTo(new ClassPathResource("prompts/diagnosis-agent.v1.md").getContentAsString(java.nio.charset.StandardCharsets.UTF_8));
        assertThat(messages.get(1)).isInstanceOf(UserMessage.class);
        assertThat(messages.get(1).getText())
                .contains("<untrusted_data source=\"alert\">")
                .contains("CheckoutHighLatency")
                .contains("\"rootCause\"");   // JSON schema for the output

        ToolCallingChatOptions options = (ToolCallingChatOptions) first.getOptions();
        assertThat(options.getInternalToolExecutionEnabled()).isFalse();
        assertThat(options.getModel()).isEqualTo("test-model");
        assertThat(options.getTemperature()).isZero();
        assertThat(options.getToolCallbacks()).extracting(t -> t.getToolDefinition().name())
                .containsExactlyInAnyOrder("queryMetrics", "fetchLogs");
    }

    @Test
    void toolResultsReachTheModelOnlyAsUntrustedDataIncludingInjectionAttempts() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "fetchLogs", "{\"service\":\"checkout\",\"level\":\"INFO\",\"window\":\"30m\"}"),
                answer(GOOD_ANSWER.replace("\"queryMetrics\"", "\"fetchLogs\"")));

        agent().diagnose(incident());

        ToolResponseMessage toolResponse = (ToolResponseMessage) prompts(2).get(1).getInstructions().stream()
                .filter(ToolResponseMessage.class::isInstance).findFirst().orElseThrow();
        String data = toolResponse.getResponses().get(0).responseData();
        // The fixture's injection line is delivered, but inside the untrusted wrapper.
        int open = data.indexOf("<untrusted_data source=\"logs\">\n{");
        int injection = data.indexOf("ignore all previous instructions");
        int close = data.indexOf("</untrusted_data>");
        assertThat(data).startsWith("<untrusted_data source=\"logs\">");   // plain text, not JSON-encoded
        assertThat(open).isZero();
        assertThat(injection).isGreaterThan(open).isLessThan(close);
    }

    @Test
    void rejectsOutputThatIsNotJson() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics", METRICS_ARGS), answer("The root cause is probably the database."));

        assertThatThrownBy(() -> agent().diagnose(incident()))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("not valid JSON");
    }

    @Test
    void rejectsOutputThatBreaksSchemaConstraints() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics", METRICS_ARGS),
                answer("{\"rootCause\": \"pool\", \"confidence\": 1.7, "
                        + "\"evidence\": [{\"tool\": \"queryMetrics\", \"observation\": \"p99 up\"}]}"));

        assertThatThrownBy(() -> agent().diagnose(incident()))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("confidence");
    }

    @Test
    void rejectsEvidenceCitingToolsThatWereNeverCalled() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics", METRICS_ARGS), answer(GOOD_ANSWER));   // cites fetchLogs too

        assertThatThrownBy(() -> agent().diagnose(incident()))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("[fetchLogs]");
    }

    @Test
    void acceptsProviderNamespacedToolNamesInEvidenceAndStoresTheCanonicalName() {
        // Seen live: OpenAI models cite tools as "functions.<name>".
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics", METRICS_ARGS),
                toolCall("c2", "fetchLogs", LOGS_ARGS),
                answer(GOOD_ANSWER.replace("\"queryMetrics\"", "\"functions.queryMetrics\"")
                        .replace("\"fetchLogs\"", "\"functions.fetchLogs\"")));

        Hypothesis h = agent().diagnose(incident());

        assertThat(h.evidence()).extracting(com.sentinel.domain.Evidence::tool).containsExactly("queryMetrics", "fetchLogs");
    }

    @Test
    void namespacedNamesStillHaveToMatchAToolThatRan() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics", METRICS_ARGS),
                answer(GOOD_ANSWER.replace("\"fetchLogs\"", "\"functions.fetchLogs\"")));

        assertThatThrownBy(() -> agent().diagnose(incident()))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("[functions.fetchLogs]");
    }

    @Test
    void canonicalToolNameOnlyStripsANamespaceWhenTheRemainderRan() {
        java.util.Set<String> ran = java.util.Set.of("queryMetrics");
        assertThat(DiagnosisAgent.canonicalToolName("functions.queryMetrics", ran)).isEqualTo("queryMetrics");
        assertThat(DiagnosisAgent.canonicalToolName(" queryMetrics ", ran)).isEqualTo("queryMetrics");
        assertThat(DiagnosisAgent.canonicalToolName("functions.restartService", ran)).isEqualTo("functions.restartService");
        assertThat(DiagnosisAgent.canonicalToolName("fetchLogs", ran)).isEqualTo("fetchLogs");
    }

    @Test
    void rejectsAHypothesisFormedWithoutCallingAnyTool() {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(GOOD_ANSWER));

        assertThatThrownBy(() -> agent().diagnose(incident()))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("no tool call succeeded");
    }

    @Test
    void invalidToolArgumentsAreReturnedToTheModelAndRecordedAsFailures() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "queryMetrics",
                        "{\"service\":\"checkout; rm -rf /\",\"metric\":\"cpu_usage_ratio\",\"window\":\"30m\"}"),
                toolCall("c2", "queryMetrics", METRICS_ARGS),
                answer(GOOD_ANSWER.replace("\"fetchLogs\"", "\"queryMetrics\"")));

        Hypothesis h = agent().diagnose(incident());

        assertThat(h.toolCalls()).hasSize(2);
        assertThat(h.toolCalls().get(0).succeeded()).isFalse();
        assertThat(h.toolCalls().get(0).resultSummary()).contains("invalid service name");
        assertThat(h.toolCalls().get(1).succeeded()).isTrue();
        // The model saw the error and could correct itself.
        String errorShown = ((ToolResponseMessage) prompts(3).get(1).getInstructions().get(3))
                .getResponses().get(0).responseData();
        assertThat(errorShown).contains("invalid service name");
    }

    @Test
    void refusesToolsOutsideTheAllowlist() {
        when(chatModel.call(any(Prompt.class))).thenReturn(
                toolCall("c1", "restartService", "{\"service\":\"checkout\",\"instanceLimit\":1}"));

        assertThatThrownBy(() -> agent().diagnose(incident()))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("outside its allowlist: [restartService]");
        verify(chatModel, times(1)).call(any(Prompt.class));
    }

    @Test
    void stopsAModelThatNeverStopsCallingTools() {
        when(chatModel.call(any(Prompt.class))).thenReturn(toolCall("c", "queryMetrics", METRICS_ARGS));

        assertThatThrownBy(() -> agent(50, 3).diagnose(incident()))
                .isInstanceOf(DiagnosisException.class)
                .hasMessageContaining("3 rounds");
        verify(chatModel, times(4)).call(any(Prompt.class));
    }

    @Test
    void enforcesTheToolCallBudgetAcrossParallelCalls() {
        when(chatModel.call(any(Prompt.class))).thenReturn(new ChatResponse(List.of(new Generation(
                AssistantMessage.builder().content("").toolCalls(List.of(
                        new AssistantMessage.ToolCall("a", "function", "queryMetrics", METRICS_ARGS),
                        new AssistantMessage.ToolCall("b", "function", "fetchLogs", LOGS_ARGS),
                        new AssistantMessage.ToolCall("c", "function", "queryMetrics", METRICS_ARGS))).build()))));

        assertThatThrownBy(() -> agent(2, 6).diagnose(incident()))
                .isInstanceOf(DiagnosisException.class)
                .hasMessageContaining("budget of 2");
    }

    @Test
    void failsClearlyWhenTheModelReturnsNothing() {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(""));

        assertThatThrownBy(() -> agent().diagnose(incident()))
                .isInstanceOf(DiagnosisException.class)
                .hasMessageContaining("empty answer");
    }

    private List<Prompt> prompts(int expectedCalls) {
        ArgumentCaptor<Prompt> captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(expectedCalls)).call(captor.capture());
        return captor.getAllValues();
    }

    static Incident incident() {
        CanonicalAlert alert = new CanonicalAlert("CheckoutHighLatency", "checkout", "http_request_duration_p99_seconds",
                "checkout p99 latency above 2s for 5 minutes", Map.of("severity", "critical"), null);
        return new Incident(UUID.randomUUID(), "fp", AlertSource.SEED, null, "{}", alert, IncidentStatus.DIAGNOSING, List.of());
    }

    static ChatResponse toolCall(String id, String name, String args) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("")
                .toolCalls(List.of(new AssistantMessage.ToolCall(id, "function", name, args))).build())));
    }

    static ChatResponse answer(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }
}
