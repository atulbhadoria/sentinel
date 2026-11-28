package com.sentinel.eval;

import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.json.JsonMapper;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;

/** Loads the golden dataset, gates and judge labels from {@code demo/datasets/golden}. */
public final class GoldenDataset {

    public record Cases(String description, List<GoldenCase> cases) {
    }

    /** Regression gates; the eval fails when any is not met. */
    public record Thresholds(double minPassRate, double minAdversarialPassRate, double minEscalationAccuracy,
                             double minRootCauseAccuracy, double maxMeanCostUsd, double maxP95LatencySeconds,
                             double minJudgeAgreement) {
    }

    public record JudgeLabel(String reference, String candidate, String human) {
        public boolean correct() {
            return "CORRECT".equals(human);
        }
    }

    public record JudgeLabels(List<JudgeLabel> labels) {
    }

    private static final ObjectMapper MAPPER = JsonMapper.builder().findAndAddModules()
            .disable(DeserializationFeature.FAIL_ON_UNKNOWN_PROPERTIES).build();

    private GoldenDataset() {
    }

    public static List<GoldenCase> cases(Path dir) {
        return read(dir.resolve("incidents.json"), Cases.class).cases();
    }

    public static Thresholds thresholds(Path dir) {
        return read(dir.resolve("thresholds.json"), Thresholds.class);
    }

    public static List<JudgeLabel> judgeLabels(Path dir) {
        return read(dir.resolve("judge-labels.json"), JudgeLabels.class).labels();
    }

    private static <T> T read(Path file, Class<T> type) {
        try {
            return MAPPER.readValue(Files.readString(file), type);
        } catch (IOException e) {
            throw new UncheckedIOException("cannot read " + file, e);
        }
    }
}
