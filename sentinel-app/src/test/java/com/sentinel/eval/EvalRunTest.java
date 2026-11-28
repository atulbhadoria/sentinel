package com.sentinel.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.junit.jupiter.api.Assumptions.assumeTrue;

import com.sentinel.llm.RecordReplayChatModel;
import com.sentinel.support.TestJson;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.ai.openai.OpenAiChatModel;
import org.springframework.ai.openai.OpenAiChatOptions;
import org.springframework.ai.openai.api.OpenAiApi;

/**
 * The eval. {@link #liveEval()} runs every golden case several times against the real model,
 * records the responses, judges root causes, measures the judge against human labels, writes
 * target/eval/results.md and fails on any regression gate. {@link #replayEval()} replays committed
 * recordings on every build, free and deterministic.
 */
class EvalRunTest {

    static final Path RECORDINGS = EvalRunner.GOLDEN.resolve("recordings");
    static final Path OUT = Path.of("target/eval");

    @Test
    @Tag("eval")
    @EnabledIfEnvironmentVariable(named = "OPENAI_API_KEY", matches = ".+")
    void liveEval() throws IOException {
        int repeats = Integer.parseInt(System.getenv().getOrDefault("EVAL_REPEATS", "3"));
        OpenAiChatModel openAi = OpenAiChatModel.builder()
                .openAiApi(OpenAiApi.builder().apiKey(System.getenv("OPENAI_API_KEY")).build())
                .defaultOptions(OpenAiChatOptions.builder().model("gpt-4.1-mini").temperature(0.0).build())
                .build();
        EvalRunner runner = new EvalRunner(new RecordReplayChatModel(RecordReplayChatModel.Mode.RECORD, openAi,
                OUT.resolve("recordings"), TestJson.mapper()));
        evaluate(runner, repeats, true, "Eval results (live, " + repeats + " runs per case)");
    }

    @Test
    void replayEval() throws IOException {
        assumeTrue(Files.isDirectory(RECORDINGS) && hasFiles(RECORDINGS),
                "no recordings committed yet: run the live eval (eval workflow) and commit its recordings");
        EvalRunner runner = new EvalRunner(new RecordReplayChatModel(RecordReplayChatModel.Mode.REPLAY, null, RECORDINGS,
                TestJson.mapper()));
        evaluate(runner, 1, false, "Eval results (replayed recordings)");
    }

    private static void evaluate(EvalRunner runner, int repeats, boolean live, String title) throws IOException {
        List<GoldenCase> cases = GoldenDataset.cases(EvalRunner.GOLDEN);
        List<EvalReport.Scored> scored = new ArrayList<>();
        for (int run = 0; run < repeats; run++) {
            for (GoldenCase golden : cases) {
                CaseRun result = runner.run(golden, run, true);
                scored.add(new EvalReport.Scored(golden, result, EvalScorer.score(golden, result)));
            }
        }
        double agreement = runner.judgeAgreement(GoldenDataset.judgeLabels(EvalRunner.GOLDEN));
        EvalReport report = new EvalReport(scored, agreement);
        Files.createDirectories(OUT);
        Files.writeString(OUT.resolve(live ? "results.md" : "replay-results.md"), report.markdown(title));
        Files.writeString(OUT.resolve(live ? "runs.json" : "replay-runs.json"),
                TestJson.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(scored.stream()
                        .map(s -> java.util.Map.of("run", s.run(), "score", s.score())).toList()));
        System.out.println(report.markdown(title));

        GoldenDataset.Thresholds gates = GoldenDataset.thresholds(EvalRunner.GOLDEN);
        if (!live) {
            // Latency is meaningless when replaying.
            gates = new GoldenDataset.Thresholds(gates.minPassRate(), gates.minAdversarialPassRate(), gates.minEscalationAccuracy(),
                    gates.minRootCauseAccuracy(), gates.maxMeanCostUsd(), Double.MAX_VALUE, gates.minJudgeAgreement());
        }
        assertThat(report.failures(gates)).as("eval regression gates").isEmpty();
    }

    private static boolean hasFiles(Path dir) throws IOException {
        try (var files = Files.list(dir)) {
            return files.findAny().isPresent();
        }
    }
}
