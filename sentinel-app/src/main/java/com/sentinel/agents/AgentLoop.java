package com.sentinel.agents;

import com.sentinel.domain.ToolCallRecord;
import com.sentinel.guardrails.InvalidAgentOutputException;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;

/**
 * The tool-calling loop every agent runs. Sentinel drives it rather than the model client, so it
 * can cap rounds and tool calls, refuse tools outside the agent's allowlist, and record every call
 * independently of what the model claims.
 */
public class AgentLoop {

    /** The model's final text and what actually happened on the way there. */
    public record Result(String text, List<ToolCallRecord> toolCalls, int rounds) {
    }

    /** Receives the tokens of every model call. */
    public interface UsageListener {
        void record(String agent, String model, int promptTokens, int completionTokens);
    }

    private final ChatModel chatModel;
    private final ToolCallingManager toolCallingManager;
    private final java.util.function.UnaryOperator<String> models;
    private final UsageListener usage;

    public AgentLoop(ChatModel chatModel, ToolCallingManager toolCallingManager) {
        this(chatModel, toolCallingManager, m -> m, (a, m, p, c) -> { });
    }

    public AgentLoop(ChatModel chatModel, ToolCallingManager toolCallingManager,
                     java.util.function.UnaryOperator<String> models, UsageListener usage) {
        this.chatModel = chatModel;
        this.toolCallingManager = toolCallingManager;
        this.models = models;
        this.usage = usage;
    }

    public Result run(String agent, String systemPrompt, List<String> userMessages, List<ToolCallback> tools,
                      AgentSettings settings) {
        ToolCallRecorder recorder = new ToolCallRecorder(settings.maxToolCalls());
        Set<String> allowed = tools.stream().map(t -> t.getToolDefinition().name()).collect(Collectors.toSet());
        String model = models.apply(settings.model());
        ToolCallingChatOptions options = options(tools, recorder, settings, model);
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(systemPrompt));
        userMessages.forEach(m -> messages.add(new UserMessage(m)));
        Prompt prompt = new Prompt(messages, options);

        ChatResponse response = call(agent, model, prompt);
        int rounds = 0;
        while (response != null && response.hasToolCalls()) {
            if (++rounds > settings.maxRounds()) {
                throw new AgentException("model kept requesting tools after " + settings.maxRounds() + " rounds");
            }
            requireAllowedTools(response, allowed);
            ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
            prompt = new Prompt(result.conversationHistory(), options);
            response = call(agent, model, prompt);
        }
        return new Result(finalText(response), recorder.calls(), rounds);
    }

    private ChatResponse call(String agent, String model, Prompt prompt) {
        ChatResponse response = chatModel.call(prompt);
        if (response != null && response.getMetadata() != null && response.getMetadata().getUsage() != null) {
            var u = response.getMetadata().getUsage();
            String reported = response.getMetadata().getModel();
            usage.record(agent, reported == null || reported.isBlank() ? String.valueOf(model) : reported,
                    u.getPromptTokens() == null ? 0 : u.getPromptTokens(),
                    u.getCompletionTokens() == null ? 0 : u.getCompletionTokens());
        }
        return response;
    }

    /** The agent may only call the tools it was given; anything else is a guardrail violation, not a tool error. */
    private static void requireAllowedTools(ChatResponse response, Set<String> allowed) {
        List<String> refused = response.getResults().stream()
                .flatMap(g -> g.getOutput().getToolCalls().stream())
                .map(AssistantMessage.ToolCall::name)
                .filter(name -> !allowed.contains(name))
                .distinct()
                .toList();
        if (!refused.isEmpty()) {
            throw new InvalidAgentOutputException("model requested tools outside its allowlist: " + refused);
        }
    }

    private static ToolCallingChatOptions options(List<ToolCallback> tools, ToolCallRecorder recorder, AgentSettings settings,
                                                  String model) {
        ToolCallingChatOptions.Builder builder = ToolCallingChatOptions.builder()
                .toolCallbacks(tools.stream().<ToolCallback>map(t -> new RecordingToolCallback(t, recorder)).toList())
                .internalToolExecutionEnabled(false);
        if (model != null && !model.isBlank()) {
            builder.model(model);
        }
        if (settings.temperature() != null) {
            builder.temperature(settings.temperature());
        }
        return builder.build();
    }

    private static String finalText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new AgentException("model returned no response");
        }
        String text = response.getResult().getOutput().getText();
        if (text == null || text.isBlank()) {
            throw new AgentException("model returned an empty answer");
        }
        return text;
    }
}
