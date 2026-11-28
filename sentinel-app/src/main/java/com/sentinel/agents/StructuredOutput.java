package com.sentinel.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import org.springframework.ai.converter.BeanOutputConverter;

/** Schema instructions for a model and strict parsing plus validation of its answer. */
final class StructuredOutput<T> {

    private final BeanOutputConverter<T> converter;
    private final StructuredOutputValidator validator;
    private final String name;

    StructuredOutput(Class<T> type, ObjectMapper mapper, StructuredOutputValidator validator) {
        this.converter = new BeanOutputConverter<>(type, mapper);
        this.validator = validator;
        this.name = type.getSimpleName();
    }

    /** The format instructions (including JSON schema) to append to the user message. */
    String format() {
        return converter.getFormat();
    }

    T parse(String text) {
        T value;
        try {
            value = converter.convert(text);
        } catch (RuntimeException e) {
            throw new InvalidAgentOutputException(name + " output is not valid JSON for the schema", e);
        }
        return validator.requireValid(value);
    }
}
