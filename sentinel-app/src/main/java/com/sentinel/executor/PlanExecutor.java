package com.sentinel.executor;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.ActionResult;
import com.sentinel.domain.ActionType;
import com.sentinel.domain.AuditEntry;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Plan;
import com.sentinel.domain.PlannedAction;
import com.sentinel.domain.RiskLevel;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.guardrails.ActionCatalog;
import com.sentinel.observability.AuditLog;
import com.sentinel.orchestrator.Checkpoint;
import com.sentinel.orchestrator.IncidentRepository;
import com.sentinel.tools.action.ActionClient;
import java.time.Clock;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * Executes an approved plan and verifies the result.
 *
 * <ol>
 *   <li>Pre-flight: checks the blast-radius budget and token expiry, and dry-runs every step
 *       through the action server, which validates parameters and limits without changing anything.</li>
 *   <li>Execute steps in order, each with its single-use approval token. The first failure stops
 *       the plan (circuit breaker); repeated failures across incidents open a global breaker.</li>
 *   <li>Verify: wait, then check that the alert resolved or its metric is back under threshold.</li>
 *   <li>On failure or no resolution: build a compensating plan from what the target reported
 *       (previous version, replicas, flag state) and send it back to the approval gate. A human
 *       approves compensation too. Without a possible compensation, escalate.</li>
 * </ol>
 * Every step is audited. Only incidents in APPROVED, EXECUTING or VERIFYING are ever touched.
 */
@Component
public class PlanExecutor {

    public enum Outcome { ADVANCED, WAIT }

    public static final String ACTOR = "executor";
    private static final Logger log = LoggerFactory.getLogger(PlanExecutor.class);

    private final IncidentRepository incidents;
    private final ApprovedStepRepository steps;
    private final ActionClient actions;
    private final Verification verification;
    private final CircuitBreaker breaker;
    private final ActionCatalog catalog;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final ExecutorProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;

    public PlanExecutor(IncidentRepository incidents, ApprovedStepRepository steps, ActionClient actions,
                        Verification verification, CircuitBreaker breaker, ActionCatalog catalog, AuditLog audit,
                        TransactionTemplate tx, ExecutorProperties properties, ObjectMapper mapper, Clock clock) {
        this.incidents = incidents;
        this.steps = steps;
        this.actions = actions;
        this.verification = verification;
        this.breaker = breaker;
        this.catalog = catalog;
        this.audit = audit;
        this.tx = tx;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** Runs the approved plan of an APPROVED or EXECUTING incident. */
    public Outcome execute(Incident incident) {
        if (incident.status() != IncidentStatus.APPROVED && incident.status() != IncidentStatus.EXECUTING) {
            throw new IllegalStateException("refusing to execute an incident in " + incident.status());
        }
        Plan plan = incidents.checkpoint(incident.id(), Checkpoint.PLAN, Plan.class)
                .orElseThrow(() -> new IllegalStateException("approved incident has no plan"));
        List<ApprovedStep> approved = steps.forPlan(incident.id(), plan.id());
        if (approved.size() != plan.steps().size()) {
            return escalate(incident, incident.status(), "approved steps do not match the plan; refusing to act");
        }
        IncidentStatus status = incident.status();
        if (status == IncidentStatus.APPROVED) {
            if (!transition(incident.id(), status, IncidentStatus.EXECUTING, null, null, "execution.started",
                    "executing plan " + plan.id() + " (" + approved.size() + " steps)")) {
                return Outcome.ADVANCED;
            }
            status = IncidentStatus.EXECUTING;
        }

        if (breaker.isOpen()) {
            return escalate(incident, status, "circuit breaker open until " + breaker.openUntil()
                    + " after repeated action failures; not acting");
        }
        int blastRadius = approved.stream().mapToInt(ApprovedStep::blastRadius).sum();
        if (blastRadius > properties.maxBlastRadius()) {
            return escalate(incident, status, "plan touches " + blastRadius + " instances, over the incident limit of "
                    + properties.maxBlastRadius());
        }
        List<ApprovedStep> pending = approved.stream().filter(ApprovedStep::pending).toList();
        Instant now = clock.instant();
        if (pending.stream().anyMatch(s -> s.approvalToken() == null || !now.isBefore(s.expiresAt()))) {
            return escalate(incident, status, "approval expired before execution; approve the plan again");
        }

        // Pre-flight: the action server validates every remaining step without changing anything.
        for (ApprovedStep step : pending) {
            ActionResult dry = call(step, null, true);
            if (!dry.ok()) {
                return escalate(incident, status, "dry-run refused step " + step.step() + " (" + step.action() + "): "
                        + dry.output() + "; nothing was changed");
            }
        }
        if (properties.dryRunOnly()) {
            for (ApprovedStep step : pending) {
                steps.markSkipped(step, "dry-run mode", clock.instant());
            }
            return escalate(incident, status, "executor is in dry-run mode: every step was validated, nothing was changed");
        }

        for (ApprovedStep step : pending) {
            ActionResult result = call(step, step.approvalToken(), false);
            IncidentStatus from = status;
            if (result.status() == ActionResult.Status.EXECUTED) {
                breaker.success();
                tx.executeWithoutResult(t -> {
                    steps.markExecuted(step, result.output(), result.at());
                    record(incident.id(), "action.executed", "step " + step.step() + " " + step.action().toolName()
                            + " " + step.parameters(), from.name(), result.output());
                });
                continue;
            }
            breaker.failure();
            tx.executeWithoutResult(t -> {
                steps.markFailed(step, result.output(), result.at());
                record(incident.id(), "action.failed", "step " + step.step() + " " + step.action().toolName() + ": "
                        + result.status(), from.name(), result.output());
            });
            // Stop at the first failure; never push on with the rest of the plan.
            return compensateOrEscalate(incident.id(), status, plan,
                    "step " + step.step() + " (" + step.action() + ") " + result.status() + ": " + result.output());
        }

        if (plan.isCompensation()) {
            return escalate(incident, status, "compensating plan executed; the original problem needs a human");
        }
        transition(incident.id(), status, IncidentStatus.VERIFYING, null, null, "verification.started",
                "checking that the incident resolves");
        return Outcome.ADVANCED;
    }

    /** Checks a VERIFYING incident once: resolve it, keep waiting, or compensate/escalate after the timeout. */
    public Outcome verify(Incident incident) {
        if (incident.status() != IncidentStatus.VERIFYING) {
            throw new IllegalStateException("refusing to verify an incident in " + incident.status());
        }
        Plan plan = incidents.checkpoint(incident.id(), Checkpoint.PLAN, Plan.class).orElseThrow();
        Instant executedAt = steps.forPlan(incident.id(), plan.id()).stream().map(ApprovedStep::executedAt)
                .filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(clock.instant());
        Instant now = clock.instant();
        if (now.isBefore(executedAt.plus(properties.verifyDelay()))) {
            return Outcome.WAIT;
        }
        Verification.Check check = verification.check(incident, executedAt);
        if (check.resolved()) {
            transition(incident.id(), IncidentStatus.VERIFYING, IncidentStatus.RESOLVED, null, null, "verification.passed",
                    check.evidence());
            return Outcome.ADVANCED;
        }
        if (now.isBefore(executedAt.plus(properties.verifyTimeout()))) {
            log.info("incident {} not resolved yet: {}", incident.id(), check.evidence());
            return Outcome.WAIT;
        }
        return compensateOrEscalate(incident.id(), IncidentStatus.VERIFYING, plan,
                "not resolved " + properties.verifyTimeout() + " after execution: " + check.evidence());
    }

    private Outcome compensateOrEscalate(UUID incidentId, IncidentStatus from, Plan plan, String reason) {
        Incident incident = incidents.find(incidentId).orElseThrow();
        if (plan.isCompensation()) {
            return escalate(incident, from, reason + "; the compensating plan itself did not succeed");
        }
        List<PlannedAction> undo = new ArrayList<>();
        List<ApprovedStep> executed = steps.forPlan(incidentId, plan.id()).stream()
                .filter(s -> "EXECUTED".equals(s.status())).toList();
        for (int i = executed.size() - 1; i >= 0; i--) {
            inverse(executed.get(i)).ifPresent(undo::add);
        }
        if (undo.isEmpty()) {
            return escalate(incident, from, reason + "; no automatic compensation is possible");
        }
        Plan compensation = new Plan(UUID.randomUUID(), plan.revision() + 1,
                "Undo plan " + plan.id() + " because " + reason, undo, false, null, plan.id());
        if (!catalog.violations(compensation, incident.canonical().service()).isEmpty()) {
            return escalate(incident, from, reason + "; the compensating plan failed the action catalog");
        }
        // Compensation changes state too, so it goes back to a human for approval.
        transition(incidentId, from, IncidentStatus.AWAITING_APPROVAL, Checkpoint.PLAN, compensation,
                "compensation.proposed", reason + "; proposed " + undo.size() + " compensating step(s) for approval");
        return Outcome.ADVANCED;
    }

    private java.util.Optional<PlannedAction> inverse(ApprovedStep step) {
        JsonNode response = targetResponse(step.result());
        Map<String, Object> p = step.parameters();
        return switch (step.action()) {
            case ROLLBACK_DEPLOYMENT -> text(response, "previousVersion").map(v -> new PlannedAction(ActionType.ROLLBACK_DEPLOYMENT,
                    Map.of("service", p.get("service"), "version", v), "Return to the version before the rollback", RiskLevel.MEDIUM));
            case SCALE_SERVICE -> response.hasNonNull("previousReplicas")
                    ? java.util.Optional.of(new PlannedAction(ActionType.SCALE_SERVICE, Map.of("service", p.get("service"),
                    "replicas", response.get("previousReplicas").asInt()), "Return to the previous replica count", RiskLevel.LOW))
                    : java.util.Optional.empty();
            case TOGGLE_FEATURE_FLAG -> response.path("previous").isBoolean()
                    ? java.util.Optional.of(new PlannedAction(ActionType.TOGGLE_FEATURE_FLAG, Map.of("flag", p.get("flag"),
                    "state", response.get("previous").asBoolean()), "Restore the previous flag state", RiskLevel.LOW))
                    : java.util.Optional.empty();
            default -> java.util.Optional.empty(); // restarts, cache clears and tickets cannot be undone
        };
    }

    /** The action server's result wraps the target's own answer as a string in "response". */
    private JsonNode targetResponse(String result) {
        try {
            JsonNode outer = mapper.readTree(result == null ? "{}" : result);
            return mapper.readTree(outer.path("response").asText("{}"));
        } catch (Exception e) {
            return mapper.createObjectNode();
        }
    }

    private static java.util.Optional<String> text(JsonNode node, String field) {
        return node.hasNonNull(field) ? java.util.Optional.of(node.get(field).asText()) : java.util.Optional.empty();
    }

    private ActionResult call(ApprovedStep step, String token, boolean dryRun) {
        try {
            return actions.call(step.action().toolName(), step.parameters(), token, dryRun);
        } catch (RuntimeException e) {
            return new ActionResult(ActionResult.Status.FAILED, e.getClass().getSimpleName() + ": " + e.getMessage(), clock.instant());
        }
    }

    private Outcome escalate(Incident incident, IncidentStatus from, String reason) {
        transition(incident.id(), from, IncidentStatus.ESCALATED, null, null, "escalated", reason);
        return Outcome.ADVANCED;
    }

    private boolean transition(UUID id, IncidentStatus from, IncidentStatus to, Checkpoint checkpoint, Object value,
                               String what, String why) {
        Boolean done = tx.execute(t -> {
            if (!incidents.advance(id, from, to, checkpoint, value)) {
                return false;
            }
            record(id, what, why, from.name(), to.name());
            return true;
        });
        if (Boolean.TRUE.equals(done)) {
            log.info("incident {} {} -> {} ({})", id, from, to, what);
        }
        return Boolean.TRUE.equals(done);
    }

    private void record(UUID id, String what, String why, String before, String after) {
        incidents.appendTimeline(id, new TimelineEvent(clock.instant(), what, why));
        audit.record(new AuditEntry(UUID.randomUUID(), id, ACTOR, what, clock.instant(), why, before, after));
    }
}
