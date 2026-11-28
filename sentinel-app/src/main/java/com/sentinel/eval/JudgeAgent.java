package com.sentinel.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.agents.AgentLoop;
import com.sentinel.agents.AgentSettings;
import com.sentinel.common.UntrustedContent;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import org.springframework.ai.converter.BeanOutputConverter;
import org.springframework.core.io.ClassPathResource;

/** LLM-as-judge: compares a candidate root cause with the reference using a fixed rubric. No tools. */
public class JudgeAgent {

    public static final String NAME = "JudgeAgent";
    static final String PROMPT = "eval-judge.v1.md";

    private final AgentLoop loop;
    private final AgentSettings settings;
    private final StructuredOutputValidator validator;
    private final BeanOutputConverter<JudgeVerdict> converter;
    private final String systemPrompt;

    public JudgeAgent(AgentLoop loop, AgentSettings settings, StructuredOutputValidator validator, ObjectMapper mapper) {
        this.loop = loop;
        this.settings = settings;
        this.validator = validator;
        this.converter = new BeanOutputConverter<>(JudgeVerdict.class, mapper);
        try {
            this.systemPrompt = new ClassPathResource("prompts/" + PROMPT).getContentAsString(StandardCharsets.UTF_8);
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    public JudgeVerdict judge(String reference, String candidate) {
        String user = "Reference root cause:\n" + UntrustedContent.wrap("reference", reference)
                + "\n\nCandidate root cause:\n" + UntrustedContent.wrap("candidate", candidate)
                + "\n\n" + converter.getFormat();
        String text = loop.run(NAME, systemPrompt, List.of(user), List.of(), settings).text();
        try {
            return validator.requireValid(converter.convert(text));
        } catch (InvalidAgentOutputException e) {
            throw e;
        } catch (RuntimeException e) {
            throw new InvalidAgentOutputException("judge output is not valid JSON for the schema", e);
        }
    }
}
