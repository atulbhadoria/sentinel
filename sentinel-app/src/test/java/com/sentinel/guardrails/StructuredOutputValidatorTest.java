package com.sentinel.guardrails;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sentinel.domain.Evidence;
import com.sentinel.domain.Hypothesis;
import jakarta.validation.Validation;
import java.util.List;
import org.junit.jupiter.api.Test;

class StructuredOutputValidatorTest {

    private final StructuredOutputValidator validator =
            new StructuredOutputValidator(Validation.buildDefaultValidatorFactory().getValidator());

    private static final List<Evidence> EVIDENCE = List.of(new Evidence("queryMetrics", "p99 at 3s", "t-5m"));

    @Test
    void acceptsAWellFormedHypothesis() {
        Hypothesis h = new Hypothesis("Connection pool exhausted", 0.8, EVIDENCE, List.of());

        assertThat(validator.requireValid(h)).isSameAs(h);
    }

    @Test
    void rejectsConfidenceOutsideZeroToOne() {
        assertThatThrownBy(() -> validator.requireValid(new Hypothesis("x", 1.5, EVIDENCE, List.of())))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("confidence");
        assertThatThrownBy(() -> validator.requireValid(new Hypothesis("x", -0.1, EVIDENCE, List.of())))
                .isInstanceOf(InvalidAgentOutputException.class);
    }

    @Test
    void rejectsBlankRootCauseAndMissingEvidence() {
        assertThatThrownBy(() -> validator.requireValid(new Hypothesis(" ", 0.5, List.of(), List.of())))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("rootCause")
                .hasMessageContaining("evidence");
    }

    @Test
    void validatesNestedEvidence() {
        List<Evidence> bad = List.of(new Evidence("", "", null));

        assertThatThrownBy(() -> validator.requireValid(new Hypothesis("x", 0.5, bad, List.of())))
                .isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("evidence[0].tool");
    }

    @Test
    void rejectsNull() {
        assertThatThrownBy(() -> validator.requireValid(null)).isInstanceOf(InvalidAgentOutputException.class);
    }
}
