package com.sentinel.agents;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Evidence;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.ToolCallRecord;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.tools.readonly.ReadOnlyToolSource;
import com.sentinel.common.UntrustedContent;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.Message;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;
import org.springframework.ai.model.tool.ToolExecutionResult;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.Resource;

/**
 * Investigates one incident with read-only tools and returns a validated {@link Hypothesis}.
 *
 * <p>Sentinel runs the tool loop itself rather than letting the model client do it, so it can
 * enforce hard limits on tool calls and round-trips, and record every call independently of what
 * the model claims.
 */
public class DiagnosisAgent {

    static final String NAME = "DiagnosisAgent";
    private static final Logger log = LoggerFactory.getLogger(DiagnosisAgent.class);

    private final ChatModel chatModel;
    private final ToolCallingManager toolCallingManager;
    private final ReadOnlyToolSource toolSource;
    private final StructuredOutputValidator validator;
    private final DiagnosisAgentProperties properties;
    private final ObjectMapper mapper;
    private final String systemPrompt;
    private final BeanOutputConverter<DiagnosisOutput> converter;

    public DiagnosisAgent(ChatModel chatModel,
                          ToolCallingManager toolCallingManager,
                          ReadOnlyToolSource toolSource,
                          StructuredOutputValidator validator,
                          DiagnosisAgentProperties properties,
                          ObjectMapper mapper,
                          Resource systemPrompt) {
        this.chatModel = chatModel;
        this.toolCallingManager = toolCallingManager;
        this.toolSource = toolSource;
        this.validator = validator;
        this.properties = properties;
        this.mapper = mapper;
        this.systemPrompt = read(systemPrompt);
        this.converter = new BeanOutputConverter<>(DiagnosisOutput.class, mapper);
    }

    public Hypothesis diagnose(Incident incident) {
        ToolCallRecorder recorder = new ToolCallRecorder(properties.maxToolCalls());
        List<ToolCallback> tools = toolSource.tools();
        Set<String> allowed = tools.stream().map(t -> t.getToolDefinition().name()).collect(Collectors.toSet());
        ToolCallingChatOptions options = options(tools, recorder);
        Prompt prompt = new Prompt(List.<Message>of(
                new SystemMessage(systemPrompt),
                new UserMessage(userMessage(incident))), options);

        ChatResponse response = chatModel.call(prompt);
        int rounds = 0;
        try {
            while (response != null && response.hasToolCalls()) {
                if (++rounds > properties.maxRounds()) {
                    throw new DiagnosisException("model kept requesting tools after " + properties.maxRounds() + " rounds");
                }
                requireAllowedTools(response, allowed);
                ToolExecutionResult result = toolCallingManager.executeToolCalls(prompt, response);
                prompt = new Prompt(result.conversationHistory(), options);
                response = chatModel.call(prompt);
            }
        } catch (ToolCallRecorder.ToolBudgetExceededException e) {
            throw new DiagnosisException(e.getMessage());
        }

        String text = finalText(response);
        Hypothesis hypothesis = toHypothesis(parse(text), recorder.calls());
        log.info("incident {} diagnosed in {} rounds, {} tool calls, confidence {}",
                incident.id(), rounds, hypothesis.toolCalls().size(), hypothesis.confidence());
        return hypothesis;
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

    private ToolCallingChatOptions options(List<ToolCallback> tools, ToolCallRecorder recorder) {
        List<ToolCallback> recording = tools.stream()
                .<ToolCallback>map(t -> new RecordingToolCallback(t, recorder))
                .toList();
        ToolCallingChatOptions.Builder builder = ToolCallingChatOptions.builder()
                .toolCallbacks(recording)
                .internalToolExecutionEnabled(false);
        if (properties.model() != null && !properties.model().isBlank()) {
            builder.model(properties.model());
        }
        if (properties.temperature() != null) {
            builder.temperature(properties.temperature());
        }
        return builder.build();
    }

    private String userMessage(Incident incident) {
        Map<String, Object> alert = new LinkedHashMap<>();
        alert.put("alertName", incident.canonical().alertName());
        alert.put("service", incident.canonical().service());
        alert.put("metric", incident.canonical().metric());
        alert.put("summary", incident.canonical().summary());
        alert.put("labels", incident.canonical().labels());
        alert.put("startsAt", incident.canonical().startsAt());
        String alertJson;
        try {
            alertJson = mapper.writeValueAsString(alert);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("cannot serialize alert", e);
        }
        return "Investigate the root cause of this alert.\n\n"
                + UntrustedContent.wrap("alert", alertJson)
                + "\n\n" + converter.getFormat();
    }

    private static String finalText(ChatResponse response) {
        if (response == null || response.getResult() == null || response.getResult().getOutput() == null) {
            throw new DiagnosisException("model returned no response");
        }
        String text = response.getResult().getOutput().getText();
        if (text == null || text.isBlank()) {
            throw new DiagnosisException("model returned an empty answer");
        }
        return text;
    }

    private DiagnosisOutput parse(String text) {
        try {
            return converter.convert(text);
        } catch (RuntimeException e) {
            throw new InvalidAgentOutputException("diagnosis output is not valid JSON for the schema", e);
        }
    }

    /** Applies schema constraints plus the rule that evidence must cite tools that actually ran. */
    private Hypothesis toHypothesis(DiagnosisOutput output, List<ToolCallRecord> calls) {
        if (output == null) {
            throw new InvalidAgentOutputException("diagnosis output is empty");
        }
        Hypothesis hypothesis = validator.requireValid(
                new Hypothesis(output.rootCause(), output.confidence(), output.evidence(), calls));

        Set<String> succeeded = calls.stream()
                .filter(ToolCallRecord::succeeded)
                .map(ToolCallRecord::tool)
                .collect(Collectors.toSet());
        if (succeeded.isEmpty()) {
            throw new InvalidAgentOutputException("diagnosis gathered no evidence: no tool call succeeded");
        }
        List<Evidence> evidence = hypothesis.evidence().stream()
                .map(e -> new Evidence(canonicalToolName(e.tool(), succeeded), e.observation(), e.reference()))
                .toList();
        List<String> unbacked = evidence.stream()
                .map(Evidence::tool)
                .filter(tool -> !succeeded.contains(tool))
                .distinct()
                .toList();
        if (!unbacked.isEmpty()) {
            throw new InvalidAgentOutputException(
                    "evidence cites tools that were not successfully called: " + unbacked);
        }
        return new Hypothesis(hypothesis.rootCause(), hypothesis.confidence(), evidence, hypothesis.toolCalls());
    }

    /**
     * Strips a provider namespace such as OpenAI's {@code functions.} from a cited tool name, but
     * only when the remainder is a tool that actually ran. Anything else is returned unchanged and
     * then rejected, so this relaxes the format and never the rule.
     */
    static String canonicalToolName(String cited, Set<String> succeeded) {
        String name = cited.trim();
        int dot = name.lastIndexOf('.');
        if (!succeeded.contains(name) && dot >= 0 && succeeded.contains(name.substring(dot + 1))) {
            return name.substring(dot + 1);
        }
        return name;
    }

    private static String read(Resource resource) {
        try {
            return resource.getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read system prompt " + resource, e);
        }
    }
}
