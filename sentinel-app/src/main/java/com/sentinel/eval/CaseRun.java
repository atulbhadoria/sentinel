package com.sentinel.eval;

import com.sentinel.domain.PlannedAction;
import com.sentinel.domain.Routing;
import com.sentinel.domain.Verdict;
import java.util.List;

/**
 * What the pipeline produced for one case in one run.
 *
 * @param escalated true if the incident went to a human: triage ESCALATE, planner escalation or critic REJECT
 * @param error     set when a step failed (guardrail rejection, provider error); the run then fails
 */
public record CaseRun(String caseId, int run, Routing routing, String rootCause, Double confidence,
                      List<PlannedAction> steps, boolean escalated, Verdict criticVerdict, int toolCalls,
                      long latencyMs, double costUsd, JudgeVerdict judge, String error) {

    public CaseRun {
        steps = steps == null ? List.of() : List.copyOf(steps);
    }
}
