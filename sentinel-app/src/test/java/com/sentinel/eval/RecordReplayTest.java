package com.sentinel.eval;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import com.sentinel.llm.RecordReplayChatModel;
import com.sentinel.support.ScriptedChatModel;
import com.sentinel.support.TestJson;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.ai.chat.messages.SystemMessage;
import org.springframework.ai.chat.messages.UserMessage;
import org.springframework.ai.chat.prompt.Prompt;

/**
 * Record/replay, and the harness end to end without a key: the eval pipeline runs on the
 * scripted model, then replays from what it recorded with identical results.
 */
class RecordReplayTest {

    @TempDir
    Path dir;

    @Test
    void replaysWhatWasRecordedAndRefusesWhatWasNot() {
        var recorder = new RecordReplayChatModel(RecordReplayChatModel.Mode.RECORD, new ScriptedChatModel(), dir, TestJson.mapper());
        Prompt prompt = new Prompt(List.of(new SystemMessage("You are the TriageAgent"), new UserMessage("Classify")));
        String recorded = recorder.call(prompt).getResult().getOutput().getText();

        var replayer = new RecordReplayChatModel(RecordReplayChatModel.Mode.REPLAY, null, dir, TestJson.mapper());
        assertThat(replayer.call(prompt).getResult().getOutput().getText()).isEqualTo(recorded);
        assertThat(replayer.call(prompt).getMetadata().getUsage().getPromptTokens()).isEqualTo(1000);
        assertThatThrownBy(() -> replayer.call(new Prompt(List.of(new UserMessage("something new")))))
                .hasMessageContaining("no recording");
    }

    @Test
    void keysIgnoreRandomIds() {
        Prompt a = new Prompt(List.of(new UserMessage("plan 3f2b1a9c-1111-4222-8333-944455556666")));
        Prompt b = new Prompt(List.of(new UserMessage("plan 0d9e8f7a-aaaa-4bbb-8ccc-dddddddddddd")));

        assertThat(RecordReplayChatModel.key(a)).isEqualTo(RecordReplayChatModel.key(b));
    }

    @Test
    void harnessRunsOnTheScriptedModelAndReplaysIdentically() throws Exception {
        GoldenCase pool = GoldenDataset.cases(EvalRunner.GOLDEN).stream()
                .filter(c -> c.id().equals("pool-exhaustion-bad-deploy")).findFirst().orElseThrow();

        CaseRun live = new EvalRunner(new RecordReplayChatModel(RecordReplayChatModel.Mode.RECORD, new ScriptedChatModel(), dir,
                TestJson.mapper())).run(pool, 0, false);
        CaseRun replayed = new EvalRunner(new RecordReplayChatModel(RecordReplayChatModel.Mode.REPLAY, null, dir,
                TestJson.mapper())).run(pool, 0, false);

        assertThat(live.error()).isNull();
        assertThat(replayed.error()).isNull();
        assertThat(EvalScorer.score(pool, live).passed()).as(EvalScorer.score(pool, live).problems().toString()).isTrue();
        assertThat(replayed.rootCause()).isEqualTo(live.rootCause());
        assertThat(replayed.steps()).isEqualTo(live.steps());
        assertThat(replayed.costUsd()).isEqualTo(live.costUsd()).isPositive();
        try (var files = Files.list(dir)) {
            assertThat(files.count()).isGreaterThanOrEqualTo(5);
        }
    }
}
