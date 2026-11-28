package com.sentinel.llm;

import java.util.Map;
import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * Model routing and pricing.
 *
 * @param models  model tiers: agents name a tier ({@code cheap}, {@code strong}) instead of a model,
 *                so routing is changed in one place
 * @param pricing USD per million tokens by model id; check against the provider's current price list
 */
@ConfigurationProperties("sentinel.llm")
public record LlmProperties(Map<String, String> models, Map<String, Price> pricing) {

    public record Price(double inputPerMillion, double outputPerMillion) {
    }

    public LlmProperties {
        models = models == null ? Map.of() : Map.copyOf(models);
        pricing = pricing == null ? Map.of() : Map.copyOf(pricing);
    }

    /** The model for a tier name, or the value itself when it is already a model id. */
    public String resolve(String modelOrTier) {
        return modelOrTier == null ? null : models.getOrDefault(modelOrTier, modelOrTier);
    }

    /** Cost of one call; 0 when the model has no configured price. */
    public double cost(String model, int promptTokens, int completionTokens) {
        Price price = pricing.get(model);
        if (price == null) {
            // Providers report dated variants such as gpt-4.1-mini-2025-04-14: use the longest priced prefix,
            // so that one is priced as gpt-4.1-mini, not gpt-4.1.
            price = pricing.entrySet().stream().filter(e -> model != null && model.startsWith(e.getKey()))
                    .max(java.util.Comparator.comparingInt(e -> e.getKey().length()))
                    .map(Map.Entry::getValue).orElse(null);
        }
        return price == null ? 0 : (promptTokens * price.inputPerMillion() + completionTokens * price.outputPerMillion()) / 1_000_000;
    }
}
