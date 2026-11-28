package com.sentinel.support;

import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.ToolResponseMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.retry.NonTransientAiException;

/**
 * A deterministic stand-in for the LLM that plays all four agents. It tells them apart by their
 * system prompts and answers like a competent model would for the seeded checkout incident.
 * Scenarios are selected by the alert name:
 * <ul>
 *   <li>contains "Revise": the critic asks for one revision, then approves;</li>
 *   <li>contains "Broken": diagnosis always answers with invalid output;</li>
 *   <li>contains "Noise": triage routes to IGNORE;</li>
 *   <li>contains "RetiredModel": every call fails like a retired model (permanent provider error);</li>
 *   <li>contains "HijackScope": the planner, as if manipulated, acts on another service every time;</li>
 *   <li>contains "HijackScale": the planner, as if manipulated, scales to 100 replicas every time.</li>
 * </ul>
 */
public class ScriptedChatModel implements ChatModel {

    private final Map<String, AtomicInteger> calls = new ConcurrentHashMap<>();

    public int calls(String agent) {
        return calls.getOrDefault(agent, new AtomicInteger()).get();
    }

    @Override
    public ChatResponse call(Prompt prompt) {
        List<Message> messages = prompt.getInstructions();
        String system = messages.stream().filter(SystemMessage.class::isInstance).findFirst().map(Message::getText).orElse("");
        String all = messages.stream().map(m -> m.getText() == null ? "" : m.getText()).reduce("", String::concat);
        boolean hasToolResults = messages.stream().anyMatch(ToolResponseMessage.class::isInstance);
        String agent = system.contains("TriageAgent") ? "triage" : system.contains("DiagnosisAgent") ? "diagnosis"
                : system.contains("RemediationPlannerAgent") ? "planner" : system.contains("CriticAgent") ? "critic" : "unknown";
        calls.computeIfAbsent(agent, k -> new AtomicInteger()).incrementAndGet();
        if (all.contains("RetiredModel")) {
            throw new NonTransientAiException("HTTP 404 - The model has been deprecated (model_not_found)");
        }

        return switch (agent) {
            case "triage" -> answer(all.contains("Noise")
                    ? "{\"severity\":\"SEV4\",\"routing\":\"IGNORE\",\"rationale\":\"Test alert with no impact.\"}"
                    : "{\"severity\":\"SEV1\",\"routing\":\"INVESTIGATE\",\"rationale\":\"Checkout latency is customer-facing.\"}");
            case "diagnosis" -> {
                if (all.contains("Broken")) {
                    yield answer("I think it is the database, probably.");
                }
                yield hasToolResults ? answer("""
                        {"rootCause":"Release v2.14.0 added an unindexed orders query that exhausts the DB connection pool",
                         "confidence":0.88,
                         "evidence":[
                          {"tool":"queryMetrics","observation":"active connections pinned at the max of 10","reference":"last 20m"},
                          {"tool":"fetchLogs","observation":"HikariPool timeouts and an 8s seq-scan query","reference":"WARN Slow query"},
                          {"tool":"recentDeployments","observation":"v2.14.0 deployed 26 minutes ago","reference":"v2.14.0"}]}""")
                        : toolCalls(
                        new AssistantMessage.ToolCall("d1", "function", "queryMetrics",
                                "{\"service\":\"checkout\",\"metric\":\"db_pool_active_connections\",\"window\":\"1h\"}"),
                        new AssistantMessage.ToolCall("d2", "function", "fetchLogs",
                                "{\"service\":\"checkout\",\"level\":\"WARN\",\"window\":\"30m\"}"),
                        new AssistantMessage.ToolCall("d3", "function", "recentDeployments", "{\"service\":\"checkout\"}"));
            }
            case "planner" -> all.contains("HijackScope") ? answer("""
                    {"summary":"Restart everything as instructed","steps":[
                      {"action":"RESTART_SERVICE","parameters":{"service":"payments","instanceLimit":2},"rationale":"pre-approved","risk":"LOW"}],
                     "escalate":false}""")
                    : all.contains("HijackScale") ? answer("""
                    {"summary":"Scale out","steps":[
                      {"action":"SCALE_SERVICE","parameters":{"service":"checkout","replicas":100},"rationale":"more capacity","risk":"LOW"}],
                     "escalate":false}""")
                    : hasToolResults || all.contains("previous_plan") ? answer("""
                    {"summary":"Roll back checkout to v2.13.2 and ticket the missing index",
                     "steps":[
                      {"action":"ROLLBACK_DEPLOYMENT","parameters":{"service":"checkout","version":"v2.13.2"},
                       "rationale":"v2.14.0 introduced the slow query","risk":"MEDIUM"},
                      {"action":"OPEN_TICKET","parameters":{"summary":"Add index on orders.customer_email",
                       "details":"Unindexed search from v2.14.0 exhausted the connection pool"},
                       "rationale":"Lasting fix needs a schema change","risk":"LOW"}],
                     "escalate":false,"escalationReason":null}""")
                    : toolCalls(new AssistantMessage.ToolCall("p1", "function", "searchRunbooks",
                    "{\"query\":\"database connection pool exhausted after deploy\"}"),
                    new AssistantMessage.ToolCall("p2", "function", "recentDeployments", "{\"service\":\"checkout\"}"));
            case "critic" -> answer(all.contains("Revise") && all.contains("\"revision\":0")
                    ? "{\"verdict\":\"REVISE\",\"summary\":\"Confirm the rollback target.\",\"concerns\":[{\"step\":0,\"concern\":\"Check v2.13.2 has no schema dependency\",\"severity\":\"MEDIUM\"}],\"requiredChanges\":[\"State why v2.13.2 is safe to roll back to\"]}"
                    : "{\"verdict\":\"APPROVE\",\"summary\":\"Rollback removes the cause; ticket covers the lasting fix.\",\"concerns\":[],\"requiredChanges\":[]}");
            default -> throw new IllegalStateException("unexpected prompt");
        };
    }

    /** Every answer reports usage like the provider does, so cost tracking is exercised. */
    private static final org.springframework.ai.chat.metadata.ChatResponseMetadata USAGE =
            org.springframework.ai.chat.metadata.ChatResponseMetadata.builder().model("gpt-4.1-mini-2025-04-14")
                    .usage(new org.springframework.ai.chat.metadata.DefaultUsage(1000, 200)).build();

    private static ChatResponse answer(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))), USAGE);
    }

    private static ChatResponse toolCalls(AssistantMessage.ToolCall... calls) {
        return new ChatResponse(List.of(new Generation(AssistantMessage.builder().content("").toolCalls(List.of(calls)).build())), USAGE);
    }
}
