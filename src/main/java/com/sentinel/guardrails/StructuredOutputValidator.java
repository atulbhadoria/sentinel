package com.sentinel.guardrails;

import jakarta.validation.ConstraintViolation;
import jakarta.validation.Validator;
import java.util.Comparator;
import java.util.Set;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;

/**
 * Validates agent outputs against their declared constraints. Parsing against the JSON schema
 * happens in the agent; this enforces the semantic rules (ranges, required fields) the schema
 * alone cannot.
 */
@Component
public class StructuredOutputValidator {

    private final Validator validator;

    public StructuredOutputValidator(Validator validator) {
        this.validator = validator;
    }

    public <T> T requireValid(T output) {
        if (output == null) {
            throw new InvalidAgentOutputException("agent returned no output");
        }
        Set<ConstraintViolation<T>> violations = validator.validate(output);
        if (!violations.isEmpty()) {
            String detail = violations.stream()
                    .map(v -> v.getPropertyPath() + " " + v.getMessage())
                    .sorted(Comparator.naturalOrder())
                    .collect(Collectors.joining("; "));
            throw new InvalidAgentOutputException("agent output failed validation: " + detail);
        }
        return output;
    }
}
