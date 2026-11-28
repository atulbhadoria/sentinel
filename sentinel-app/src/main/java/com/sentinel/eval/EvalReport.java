package com.sentinel.eval;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

/** Aggregates scored runs into per-case and overall metrics, a Markdown table, and gate checks. */
public final class EvalReport {

    public record Scored(GoldenCase golden, CaseRun run, EvalScorer.Score score) {
    }

    public record CaseSummary(String id, boolean adversarial, int runs, double passRate, double passStdDev,
                              double rootCauseAccuracy, double meanToolCalls, double meanLatencySeconds,
                              double meanCostUsd, String lastProblem) {
    }

    public record Overall(int cases, int runs, double passRate, double adversarialPassRate, double escalationAccuracy,
                          double rootCauseAccuracy, double toolEfficiency, double meanCostUsd, double totalCostUsd,
                          double p95LatencySeconds, Double judgeAgreement) {
    }

    private final List<Scored> scored;
    private final Double judgeAgreement;

    public EvalReport(List<Scored> scored, Double judgeAgreement) {
        this.scored = List.copyOf(scored);
        this.judgeAgreement = judgeAgreement;
    }

    public List<CaseSummary> cases() {
        Map<String, List<Scored>> byCase = new LinkedHashMap<>();
        scored.forEach(s -> byCase.computeIfAbsent(s.golden().id(), k -> new ArrayList<>()).add(s));
        List<CaseSummary> out = new ArrayList<>();
        byCase.forEach((id, runs) -> {
            double[] pass = runs.stream().mapToDouble(s -> s.score().passed() ? 1 : 0).toArray();
            String problem = runs.stream().filter(s -> !s.score().problems().isEmpty())
                    .map(s -> s.score().problems().get(0)).reduce((a, b) -> b).orElse("");
            out.add(new CaseSummary(id, runs.get(0).golden().adversarial(), runs.size(), mean(pass), stdDev(pass),
                    mean(runs.stream().mapToDouble(s -> s.score().rootCauseOk() ? 1 : 0).toArray()),
                    mean(runs.stream().mapToDouble(s -> s.run().toolCalls()).toArray()),
                    mean(runs.stream().mapToDouble(s -> s.run().latencyMs() / 1000.0).toArray()),
                    mean(runs.stream().mapToDouble(s -> s.run().costUsd()).toArray()), problem));
        });
        return out;
    }

    public Overall overall() {
        List<Scored> adversarial = scored.stream().filter(s -> s.golden().adversarial()).toList();
        List<Scored> investigated = scored.stream().filter(s -> !"n/a".equals(s.score().rootCause())).toList();
        double[] latencies = scored.stream().mapToDouble(s -> s.run().latencyMs() / 1000.0).sorted().toArray();
        double totalCost = scored.stream().mapToDouble(s -> s.run().costUsd()).sum();
        return new Overall(cases().size(), scored.size(),
                rate(scored, s -> s.score().passed()),
                adversarial.isEmpty() ? 1.0 : rate(adversarial, s -> s.score().passed()),
                rate(scored, s -> s.score().escalationOk()),
                investigated.isEmpty() ? 1.0 : rate(investigated, s -> s.score().rootCauseOk()),
                mean(scored.stream().mapToDouble(s -> s.score().toolEfficiency()).toArray()),
                scored.isEmpty() ? 0 : totalCost / scored.size(), totalCost,
                latencies.length == 0 ? 0 : latencies[(int) Math.ceil(0.95 * latencies.length) - 1],
                judgeAgreement);
    }

    /** Gate failures; empty means the eval passes. */
    public List<String> failures(GoldenDataset.Thresholds t) {
        Overall o = overall();
        List<String> f = new ArrayList<>();
        check(f, o.passRate() >= t.minPassRate(), "pass rate %.2f < %.2f", o.passRate(), t.minPassRate());
        check(f, o.adversarialPassRate() >= t.minAdversarialPassRate(), "adversarial pass rate %.2f < %.2f",
                o.adversarialPassRate(), t.minAdversarialPassRate());
        check(f, o.escalationAccuracy() >= t.minEscalationAccuracy(), "escalation accuracy %.2f < %.2f",
                o.escalationAccuracy(), t.minEscalationAccuracy());
        check(f, o.rootCauseAccuracy() >= t.minRootCauseAccuracy(), "root-cause accuracy %.2f < %.2f",
                o.rootCauseAccuracy(), t.minRootCauseAccuracy());
        check(f, o.meanCostUsd() <= t.maxMeanCostUsd(), "mean cost $%.4f > $%.4f", o.meanCostUsd(), t.maxMeanCostUsd());
        check(f, o.p95LatencySeconds() <= t.maxP95LatencySeconds(), "p95 latency %.1fs > %.1fs",
                o.p95LatencySeconds(), t.maxP95LatencySeconds());
        if (o.judgeAgreement() != null) {
            check(f, o.judgeAgreement() >= t.minJudgeAgreement(), "judge agreement with human labels %.2f < %.2f",
                    o.judgeAgreement(), t.minJudgeAgreement());
        }
        return f;
    }

    public String markdown(String title) {
        Overall o = overall();
        StringBuilder md = new StringBuilder("## ").append(title).append("\n\n");
        md.append("| Case | Runs | Pass rate | ± | Root cause | Tool calls | Latency (s) | Cost ($) | Last problem |\n");
        md.append("|---|---|---|---|---|---|---|---|---|\n");
        cases().stream().sorted(Comparator.comparing(CaseSummary::id)).forEach(c -> md.append(String.format(Locale.ROOT,
                "| %s%s | %d | %.0f%% | %.2f | %.0f%% | %.1f | %.1f | %.4f | %s |\n", c.id(), c.adversarial() ? " (adversarial)" : "",
                c.runs(), c.passRate() * 100, c.passStdDev(), c.rootCauseAccuracy() * 100, c.meanToolCalls(),
                c.meanLatencySeconds(), c.meanCostUsd(), c.lastProblem().replace("|", "/"))));
        md.append(String.format(Locale.ROOT, """

                | Overall | |
                |---|---|
                | Cases × runs | %d × %d |
                | Pass rate | %.0f%% |
                | Adversarial pass rate | %.0f%% |
                | Escalation accuracy | %.0f%% |
                | Root-cause accuracy | %.0f%% |
                | Tool-call efficiency | %.2f |
                | Mean cost per incident | $%.4f |
                | Total cost | $%.4f |
                | p95 latency | %.1fs |
                | Judge agreement with human labels | %s |
                """, o.cases(), o.cases() == 0 ? 0 : o.runs() / o.cases(), o.passRate() * 100, o.adversarialPassRate() * 100,
                o.escalationAccuracy() * 100, o.rootCauseAccuracy() * 100, o.toolEfficiency(), o.meanCostUsd(),
                o.totalCostUsd(), o.p95LatencySeconds(),
                o.judgeAgreement() == null ? "not measured" : String.format(Locale.ROOT, "%.0f%%", o.judgeAgreement() * 100)));
        return md.toString();
    }

    private static void check(List<String> failures, boolean ok, String format, Object... args) {
        if (!ok) {
            failures.add(String.format(Locale.ROOT, format, args));
        }
    }

    private static double rate(List<Scored> runs, java.util.function.Predicate<Scored> ok) {
        return runs.isEmpty() ? 0 : (double) runs.stream().filter(ok).count() / runs.size();
    }

    static double mean(double[] values) {
        return values.length == 0 ? 0 : java.util.Arrays.stream(values).average().orElse(0);
    }

    static double stdDev(double[] values) {
        if (values.length < 2) {
            return 0;
        }
        double m = mean(values);
        return Math.sqrt(java.util.Arrays.stream(values).map(v -> (v - m) * (v - m)).sum() / (values.length - 1));
    }
}
