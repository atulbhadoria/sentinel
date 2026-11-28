package com.sentinel.llm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.util.Map;
import org.junit.jupiter.api.Test;

class LlmPropertiesTest {

    private final LlmProperties llm = new LlmProperties(Map.of("cheap", "small-model", "strong", "big-model"),
            Map.of("small-model", new LlmProperties.Price(0.10, 0.40), "big-model", new LlmProperties.Price(2.00, 8.00)));

    @Test
    void resolvesTiersAndPassesModelIdsThrough() {
        assertThat(llm.resolve("cheap")).isEqualTo("small-model");
        assertThat(llm.resolve("strong")).isEqualTo("big-model");
        assertThat(llm.resolve("some-explicit-model")).isEqualTo("some-explicit-model");
        assertThat(llm.resolve(null)).isNull();
    }

    @Test
    void costsCallsPerMillionTokensIncludingDatedModelVariants() {
        assertThat(llm.cost("big-model", 1_000_000, 0)).isEqualTo(2.00);
        assertThat(llm.cost("small-model-2026-01-01", 10_000, 5_000)).isCloseTo(0.001 + 0.002, within(1e-12));
        assertThat(llm.cost("unpriced-model", 1_000_000, 1_000_000)).isZero();
    }

    @Test
    void datedVariantsUseTheLongestMatchingPrice() {
        LlmProperties prices = new LlmProperties(Map.of(), Map.of(
                "gpt-4.1", new LlmProperties.Price(2.00, 8.00), "gpt-4.1-mini", new LlmProperties.Price(0.40, 1.60)));

        assertThat(prices.cost("gpt-4.1-mini-2025-04-14", 1_000_000, 0)).isEqualTo(0.40);
        assertThat(prices.cost("gpt-4.1-2025-04-14", 1_000_000, 0)).isEqualTo(2.00);
    }
}
