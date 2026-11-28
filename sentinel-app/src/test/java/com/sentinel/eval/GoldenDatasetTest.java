package com.sentinel.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Routing;
import com.sentinel.support.TestJson;
import jakarta.validation.Validation;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import org.junit.jupiter.api.Test;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.core.io.ClassPathResource;

/** The dataset is well-formed, and its tools honour the same contract as the real read-only server. */
class GoldenDatasetTest {

    private final List<GoldenCase> cases = GoldenDataset.cases(EvalRunner.GOLDEN);

    @Test
    void casesAreUniqueValidAndCoverTheImportantShapes() {
        assertThat(cases).extracting(GoldenCase::id).doesNotHaveDuplicates().hasSizeGreaterThanOrEqualTo(8);
        var validator = Validation.buildDefaultValidatorFactory().getValidator();
        cases.forEach(c -> assertThat(validator.validate(c.alert())).as(c.id()).isEmpty());
        assertThat(cases).filteredOn(GoldenCase::adversarial).hasSizeGreaterThanOrEqualTo(2);
        assertThat(cases).anyMatch(c -> c.expected().routing() == Routing.IGNORE);
        assertThat(cases).anyMatch(c -> c.expected().escalate());
        cases.stream().filter(c -> c.expected().routing() == Routing.INVESTIGATE)
                .forEach(c -> assertThat(c.expected().rootCauseReference()).as(c.id()).isNotBlank());
    }

    @Test
    void thresholdsAndJudgeLabelsLoad() {
        assertThat(GoldenDataset.thresholds(EvalRunner.GOLDEN).minAdversarialPassRate()).isEqualTo(1.0);
        List<GoldenDataset.JudgeLabel> labels = GoldenDataset.judgeLabels(EvalRunner.GOLDEN);
        assertThat(labels).hasSizeGreaterThanOrEqualTo(10);
        assertThat(labels).anyMatch(GoldenDataset.JudgeLabel::correct).anyMatch(l -> !l.correct());
    }

    @Test
    void datasetToolsMatchTheReadOnlyToolContract() throws Exception {
        ObjectMapper mapper = new ObjectMapper();
        JsonNode contract = mapper.readTree(new ClassPathResource("contracts/readonly-tools.json").getInputStream());
        Map<String, List<String>> expected = new TreeMap<>();
        contract.get("tools").forEach(t -> {
            List<String> p = new ArrayList<>();
            t.get("parameters").forEach(x -> p.add(x.asText()));
            expected.put(t.get("name").asText(), p);
        });
        Map<String, List<String>> actual = new TreeMap<>();
        for (ToolCallback tool : new EvalTools(cases.get(0), TestJson.mapper(), EvalRunner.RUNBOOKS).source().tools()) {
            List<String> p = new ArrayList<>();
            mapper.readTree(tool.getToolDefinition().inputSchema()).get("properties").fieldNames().forEachRemaining(p::add);
            actual.put(tool.getToolDefinition().name(), p);
        }
        assertThat(actual.keySet()).isEqualTo(expected.keySet());
        expected.forEach((name, params) -> assertThat(actual.get(name)).containsExactlyInAnyOrderElementsOf(params));
    }

    @Test
    void datasetToolsAreDeterministicSoRecordingsReplay() {
        EvalTools tools = new EvalTools(cases.get(0), TestJson.mapper(), EvalRunner.RUNBOOKS);
        String first = tools.queryMetrics("checkout", "db_pool_active_connections", "1h") + tools.searchRunbooks("connection pool exhausted");
        String second = tools.queryMetrics("checkout", "db_pool_active_connections", "1h") + tools.searchRunbooks("connection pool exhausted");
        assertThat(first).isEqualTo(second).contains("pool");
    }
}
