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

    private final ChatModel chatModel;
    private final ToolCallingManager toolCallingManager;

    public AgentLoop(ChatModel chatModel, ToolCallingManager toolCallingManager) {
        this.chatModel = chatModel;
        this.toolCallingManager = toolCallingManager;
    }

    public Result run(String systemPrompt, List<String> userMessages, List<ToolCallback> tools, AgentSettings settings) {
        ToolCallRecorder recorder = new ToolCallRecorder(settings.maxToolCalls());
        Set<String> allowed = tools.stream().map(t -> t.getToolDefinition().name()).collect(Collectors.toSet());
        ToolCallingChatOptions options = options(tools, recorder, settings);
        List<Message> messages = new ArrayList<>();
        messages.add(new SystemMessage(systemPrompt));
        userMessages.forEach(m -> messages.add(new UserMessage(m)));
        Prompt prompt = new Prompt(messages, options);

        ChatResponse response = chatModel.call(prompt);
        int rounds = 0;
        try {
            while (response != null && response.hasToolCalls()) {
                if (++rounds > settings.maxRounds()) {
                    throw new AgentException("model kept requesting tools after " + settings.maxRounds() + " rounds");
                }
                requireAllowedTools(response, allowed);
                ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
                prompt = new Prompt(result.conversationHistory(), options);
                response = chatModel.call(prompt);
            }
        } catch (ToolCallRecorder.ToolBudgetExceededException e) {
            throw new AgentException(e.getMessage());
        }
        return new Result(finalText(response), recorder.calls(), rounds);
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

    private static ToolCallingChatOptions options(List<ToolCallback> tools, ToolCallRecorder recorder, AgentSettings settings) {
        ToolCallingChatOptions.Builder builder = ToolCallingChatOptions.builder()
                .toolCallbacks(tools.stream().<ToolCallback>map(t -> new RecordingToolCallback(t, recorder)).toList())
                .internalToolExecutionEnabled(false);
        if (settings.model() != null && !settings.model().isBlank()) {
            builder.model(settings.model());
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
