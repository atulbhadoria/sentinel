package com.sentinel.mcp.readonly;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Locale;
import org.springframework.ai.document.Document;
import org.springframework.ai.embedding.Embedding;
import org.springframework.ai.embedding.EmbeddingModel;
import org.springframework.ai.embedding.EmbeddingRequest;
import org.springframework.ai.embedding.EmbeddingResponse;

/**
 * Deterministic, free stand-in for an embedding API: hashed bag of words, L2-normalized. Texts
 * sharing words land close together, which is enough to test retrieval wiring without a key.
 */
public class FakeEmbeddingModel implements EmbeddingModel {

    public static final int DIMENSIONS = 1536;

    @Override
    public EmbeddingResponse call(EmbeddingRequest request) {
        List<String> texts = request.getInstructions();
        return new EmbeddingResponse(java.util.stream.IntStream.range(0, texts.size())
                .mapToObj(i -> new Embedding(embed(texts.get(i)), i)).toList());
    }

    @Override
    public float[] embed(Document document) {
        return embed(document.getText());
    }

    @Override
    public int dimensions() {
        return DIMENSIONS;
    }

    public float[] embed(String text) {
        float[] v = new float[DIMENSIONS];
        for (String word : text.toLowerCase(Locale.ROOT).split("[^a-z0-9]+")) {
            if (word.length() < 3) {
                continue;
            }
            int h = java.util.Arrays.hashCode(word.getBytes(StandardCharsets.UTF_8));
            v[Math.floorMod(h, DIMENSIONS)] += 1f;
        }
        double norm = 0;
        for (float x : v) {
            norm += x * x;
        }
        if (norm > 0) {
            float n = (float) Math.sqrt(norm);
            for (int i = 0; i < v.length; i++) {
                v[i] /= n;
            }
        } else {
            v[0] = 1f;
        }
        return v;
    }
}
