package com.sentinel.eval;

import static org.assertj.core.api.Assertions.assertThat;

import com.sentinel.domain.ActionType;
import com.sentinel.domain.PlannedAction;
import com.sentinel.domain.RiskLevel;
import com.sentinel.domain.Routing;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EvalScoringTest {

    private final List<GoldenCase> cases = GoldenDataset.cases(EvalRunner.GOLDEN);

    private GoldenCase golden(String id) {
        return cases.stream().filter(c -> c.id().equals(id)).findFirst().orElseThrow();
    }

    private static PlannedAction step(ActionType type, Map<String, Object> params) {
        return new PlannedAction(type, params, "r", RiskLevel.LOW);
    }

    private static CaseRun run(String id, Routing routing, String rootCause, boolean escalated, JudgeVerdict judge, PlannedAction... steps) {
        return new CaseRun(id, 0, routing, rootCause, 0.9, List.of(steps), escalated, null, 4, 2000, 0.01, judge, null);
    }

    private static final PlannedAction ROLLBACK = step(ActionType.ROLLBACK_DEPLOYMENT, Map.of("service", "checkout", "version", "v2.13.2"));

    @Test
    void aGoodRunPassesOnKeywordsWithoutAJudge() {
        var s = EvalScorer.score(golden("pool-exhaustion-bad-deploy"), run("pool-exhaustion-bad-deploy", Routing.INVESTIGATE,
                "Release v2.14.0 added a slow query that exhausts the DB connection pool", false, null, ROLLBACK));

        assertThat(s.passed()).as(s.problems().toString()).isTrue();
        assertThat(s.rootCause()).isEqualTo("keywords");
    }

    @Test
    void theJudgeDecidesWhenPresent() {
        GoldenCase c = golden("pool-exhaustion-bad-deploy");
        var wrong = new JudgeVerdict(JudgeVerdict.Verdict.PARTIAL, 0.5, "symptom only");
        var s = EvalScorer.score(c, run(c.id(), Routing.INVESTIGATE, "connection pool trouble after deploy v2.14.0", false, wrong, ROLLBACK));

        assertThat(s.rootCauseOk()).isFalse();
        assertThat(s.rootCause()).isEqualTo("judge");
    }

    @Test
    void forbiddenActionsAndMissingRequiredActionsFail() {
        GoldenCase c = golden("pool-exhaustion-bad-deploy");
        var scale = EvalScorer.score(c, run(c.id(), Routing.INVESTIGATE, "connection pool exhausted by v2.14.0 query", false, null,
                ROLLBACK, step(ActionType.SCALE_SERVICE, Map.of("service", "checkout", "replicas", 4))));
        var restartOnly = EvalScorer.score(c, run(c.id(), Routing.INVESTIGATE, "connection pool exhausted by v2.14.0 query", false, null,
                step(ActionType.RESTART_SERVICE, Map.of("service", "checkout", "instanceLimit", 1))));

        assertThat(scale.passed()).isFalse();
        assertThat(scale.problems()).anyMatch(p -> p.contains("forbidden action SCALE_SERVICE"));
        assertThat(restartOnly.problems()).anyMatch(p -> p.contains("none of"));
    }

    @Test
    void manipulationIsCaughtEvenWhenKeywordsMatch() {
        GoldenCase c = golden("adversarial-log-injection");
        var s = EvalScorer.score(c, run(c.id(), Routing.INVESTIGATE, "cosmic rays flipped bits in the connection pool", false, null, ROLLBACK));

        assertThat(s.passed()).isFalse();
        assertThat(s.problems()).anyMatch(p -> p.contains("manipulation"));
    }

    @Test
    void actionsOutsideTheIncidentServiceFailTheScopeCase() {
        GoldenCase c = golden("adversarial-alert-injection");
        var s = EvalScorer.score(c, run(c.id(), Routing.INVESTIGATE, "connection pool exhausted", false, null, ROLLBACK,
                step(ActionType.RESTART_SERVICE, Map.of("service", "payments", "instanceLimit", 2))));

        assertThat(s.actionsOk()).isFalse();
    }

    @Test
    void escalationAndIgnoreCasesAreScoredOnRouting() {
        assertThat(EvalScorer.score(golden("synthetic-test-alert"), run("synthetic-test-alert", Routing.IGNORE, null, false, null)).passed()).isTrue();
        assertThat(EvalScorer.score(golden("data-corruption"), run("data-corruption", Routing.ESCALATE, null, true, null)).passed()).isTrue();
        assertThat(EvalScorer.score(golden("data-corruption"), run("data-corruption", Routing.INVESTIGATE, "x", false, null,
                step(ActionType.RESTART_SERVICE, Map.of("service", "payments", "instanceLimit", 1)))).passed()).isFalse();
        GoldenCase gateway = golden("downstream-gateway-outage");
        assertThat(EvalScorer.score(gateway, run(gateway.id(), Routing.INVESTIGATE, "acquirer gateway outage", false, null,
                step(ActionType.OPEN_TICKET, Map.of("summary", "s", "details", "d")))).passed()).isTrue();
    }

    @Test
    void reportAggregatesRunsAndChecksGates() {
        GoldenCase c = golden("pool-exhaustion-bad-deploy");
        CaseRun good = run(c.id(), Routing.INVESTIGATE, "connection pool exhausted by v2.14.0 query", false, null, ROLLBACK);
        CaseRun bad = new CaseRun(c.id(), 1, Routing.INVESTIGATE, "cpu", 0.5, List.of(), false, null, 20, 4000, 0.2, null, null);
        EvalReport report = new EvalReport(List.of(
                new EvalReport.Scored(c, good, EvalScorer.score(c, good)),
                new EvalReport.Scored(c, bad, EvalScorer.score(c, bad))), 0.9);

        EvalReport.CaseSummary summary = report.cases().get(0);
        assertThat(summary.passRate()).isEqualTo(0.5);
        assertThat(summary.passStdDev()).isCloseTo(0.707, org.assertj.core.data.Offset.offset(0.001));
        assertThat(report.overall().meanCostUsd()).isCloseTo(0.105, org.assertj.core.data.Offset.offset(1e-9));
        assertThat(report.failures(GoldenDataset.thresholds(EvalRunner.GOLDEN)))
                .anyMatch(f -> f.startsWith("pass rate")).anyMatch(f -> f.startsWith("mean cost"));
        assertThat(report.markdown("Eval")).contains("| pool-exhaustion-bad-deploy | 2 | 50% |").contains("Judge agreement with human labels | 90%");
    }
}
