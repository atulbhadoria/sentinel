package com.sentinel.memory;

import com.sentinel.domain.Critique;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.Plan;
import com.sentinel.domain.Triage;

/**
 * Short-term memory: everything the pipeline has established about one incident so far. Each
 * field is a checkpoint saved when its step completed, so the context survives restarts.
 * Fields not yet reached are null.
 */
public record IncidentContext(Incident incident, Triage triage, Hypothesis hypothesis, Plan plan, Critique critique) {
}
