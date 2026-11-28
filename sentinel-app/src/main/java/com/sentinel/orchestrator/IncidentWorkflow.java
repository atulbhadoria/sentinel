package com.sentinel.orchestrator;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.agents.CriticAgent;
import com.sentinel.agents.DiagnosisAgent;
import com.sentinel.agents.RemediationPlannerAgent;
import com.sentinel.agents.TriageAgent;
import com.sentinel.domain.AuditEntry;
import com.sentinel.domain.Critique;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Plan;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.domain.Triage;
import com.sentinel.domain.Verdict;
import com.sentinel.executor.ExecutorProperties;
import com.sentinel.executor.PlanExecutor;
import com.sentinel.intake.IncidentQueue;
import com.sentinel.llm.UsageRecorder;
import io.micrometer.observation.Observation;
import io.micrometer.observation.ObservationRegistry;
import com.sentinel.memory.IncidentContext;
import com.sentinel.memory.IncidentHistory;
import com.sentinel.memory.PastIncident;
import com.sentinel.observability.AuditLog;
import jakarta.annotation.PreDestroy;
import java.time.Clock;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import org.slf4j.Logger;
import org.springframework.ai.retry.NonTransientAiException;
import org.slf4j.LoggerFactory;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionTemplate;

/**
 * The durable state machine that drives an incident through the four agents:
 *
 * <pre>
 * RECEIVED   --triage-->   DIAGNOSING | IGNORED | ESCALATED
 * DIAGNOSING --diagnose--> PLANNING
 * PLANNING   --plan-->     REVIEWING | ESCALATED (no safe plan)
 * REVIEWING  --critic-->   AWAITING_APPROVAL | PLANNING (revise, bounded) | ESCALATED (rejected)
 *   (a human approves or rejects)
 * APPROVED / EXECUTING --execute--> VERIFYING | AWAITING_APPROVAL (compensation) | ESCALATED
 * VERIFYING  --verify-->   RESOLVED | AWAITING_APPROVAL (compensation) | ESCALATED
 * </pre>
 *
 * Each agent runs outside any transaction; its output is then saved together with the status
 * change, timeline entry and audit row in one transaction, with a compare-and-set on the status.
 * A restart therefore resumes at the first step whose output was not saved. Failed steps are
 * retried with backoff and, after {@code maxAttempts}, escalated to a human instead of looping.
 */
@Service
public class IncidentWorkflow {

    private static final Logger log = LoggerFactory.getLogger(IncidentWorkflow.class);

    private final IncidentRepository incidents;
    private final IncidentHistory history;
    private final TriageAgent triageAgent;
    private final DiagnosisAgent diagnosisAgent;
    private final RemediationPlannerAgent plannerAgent;
    private final CriticAgent criticAgent;
    private final PlanExecutor executor;
    private final UsageRecorder usage;
    private final ObservationRegistry observations;
    private final ExecutorProperties executorProperties;
    private final AuditLog audit;
    private final TransactionTemplate tx;
    private final IncidentQueue queue;
    private final OrchestratorProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final Set<UUID> inFlight = ConcurrentHashMap.newKeySet();
    private final ScheduledExecutorService retries = Executors.newSingleThreadScheduledExecutor(r -> {
        Thread t = new Thread(r, "incident-retry");
        t.setDaemon(true);
        return t;
    });

    public IncidentWorkflow(IncidentRepository incidents, IncidentHistory history, TriageAgent triageAgent,
                            DiagnosisAgent diagnosisAgent, RemediationPlannerAgent plannerAgent, CriticAgent criticAgent,
                            PlanExecutor executor, ExecutorProperties executorProperties, UsageRecorder usage,
                            ObservationRegistry observations, AuditLog audit, TransactionTemplate tx, IncidentQueue queue,
                            OrchestratorProperties properties, ObjectMapper mapper, Clock clock) {
        this.incidents = incidents;
        this.history = history;
        this.triageAgent = triageAgent;
        this.diagnosisAgent = diagnosisAgent;
        this.plannerAgent = plannerAgent;
        this.criticAgent = criticAgent;
        this.executor = executor;
        this.usage = usage;
        this.observations = observations;
        this.executorProperties = executorProperties;
        this.audit = audit;
        this.tx = tx;
        this.queue = queue;
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    /** Runs steps until the incident waits for a human, finishes, or a step fails. */
    public void process(UUID id) {
        if (!inFlight.add(id)) {
            return; // already being worked on in this process
        }
        try {
            while (true) {
                Incident incident = incidents.find(id).orElse(null);
                if (incident == null || !runStep(incident)) {
                    return;
                }
            }
        } finally {
            inFlight.remove(id);
        }
    }

    /** Runs the step for the incident's status. Returns true if the incident advanced. */
    boolean runStep(Incident incident) {
        // One observation (trace span and timer) per step; model and tool calls nest inside it.
        return Observation.createNotStarted("sentinel.incident.step", observations)
                .lowCardinalityKeyValue("step", incident.status().name().toLowerCase(java.util.Locale.ROOT))
                .highCardinalityKeyValue("incident.id", incident.id().toString())
                .observe(() -> usage.forIncident(incident.id(), () -> runStepUnobserved(incident)));
    }

    private boolean runStepUnobserved(Incident incident) {
        try {
            return switch (incident.status()) {
                case RECEIVED -> triage(incident);
                case DIAGNOSING -> diagnose(incident);
                case PLANNING -> plan(incident);
                case REVIEWING -> review(incident);
                case APPROVED, EXECUTING -> afterExecutor(incident, executor.execute(incident));
                case VERIFYING -> afterExecutor(incident, executor.verify(incident));
                default -> false;
            };
        } catch (RuntimeException e) {
            fail(incident, e);
            return false;
        }
    }

    /** WAIT means check again later (verification in progress); the worker is not held meanwhile. */
    private boolean afterExecutor(Incident incident, PlanExecutor.Outcome outcome) {
        if (outcome == PlanExecutor.Outcome.WAIT) {
            retries.schedule(() -> queue.enqueue(incident.id()), executorProperties.verifyInterval().toMillis(),
                    TimeUnit.MILLISECONDS);
            return false;
        }
        return true;
    }

    private boolean triage(Incident incident) {
        Triage triage = triageAgent.triage(incident, pastIncidents(incident));
        IncidentStatus next = switch (triage.routing()) {
            case INVESTIGATE -> IncidentStatus.DIAGNOSING;
            case IGNORE -> IncidentStatus.IGNORED;
            case ESCALATE -> IncidentStatus.ESCALATED;
        };
        return commit(incident, next, Checkpoint.TRIAGE, triage, TriageAgent.NAME, "triage.completed",
                triage.severity() + ", " + triage.routing() + ": " + triage.rationale(),
                () -> incidents.setSeverity(incident.id(), triage.severity()));
    }

    private boolean diagnose(Incident incident) {
        IncidentContext context = context(incident);
        Hypothesis hypothesis = diagnosisAgent.diagnose(incident, context.triage(), pastIncidents(incident));
        return commit(incident, IncidentStatus.PLANNING, Checkpoint.HYPOTHESIS, hypothesis, DiagnosisAgent.NAME,
                "diagnosis.completed", hypothesis.rootCause() + " (confidence " + hypothesis.confidence() + ")", null);
    }

    private boolean plan(Incident incident) {
        IncidentContext context = context(incident);
        boolean revising = context.plan() != null && context.critique() != null
                && context.critique().verdict() == Verdict.REVISE;
        int revision = revising ? context.plan().revision() + 1 : 0;
        Plan plan = plannerAgent.plan(context, revision);
        if (plan.escalate()) {
            return commit(incident, IncidentStatus.ESCALATED, Checkpoint.PLAN, plan, RemediationPlannerAgent.NAME,
                    "plan.escalated", plan.escalationReason(), null);
        }
        return commit(incident, IncidentStatus.REVIEWING, Checkpoint.PLAN, plan, RemediationPlannerAgent.NAME,
                revision == 0 ? "plan.proposed" : "plan.revised",
                plan.summary() + " (" + plan.steps().size() + " steps, plan " + plan.id() + ")", null);
    }

    private boolean review(Incident incident) {
        IncidentContext context = context(incident);
        Critique critique = criticAgent.review(context);
        IncidentStatus next = switch (critique.verdict()) {
            case APPROVE -> IncidentStatus.AWAITING_APPROVAL;
            case REJECT -> IncidentStatus.ESCALATED;
            // Revise a bounded number of times; after that a human sees the plan with the open concerns.
            case REVISE -> context.plan().revision() < properties.maxRevisions()
                    ? IncidentStatus.PLANNING : IncidentStatus.AWAITING_APPROVAL;
        };
        return commit(incident, next, Checkpoint.CRITIQUE, critique, CriticAgent.NAME,
                "critique." + critique.verdict().name().toLowerCase(java.util.Locale.ROOT), critique.summary(), null);
    }

    /** Saves a step's output and the status change atomically. False if another worker got there first. */
    private boolean commit(Incident incident, IncidentStatus next, Checkpoint checkpoint, Object output, String actor,
                           String what, String why, Runnable alsoInTransaction) {
        Boolean advanced = tx.execute(status -> {
            if (!incidents.advance(incident.id(), incident.status(), next, checkpoint, output)) {
                return false;
            }
            if (alsoInTransaction != null) {
                alsoInTransaction.run();
            }
            incidents.appendTimeline(incident.id(), new TimelineEvent(clock.instant(), what, why));
            audit.record(new AuditEntry(UUID.randomUUID(), incident.id(), actor, what, clock.instant(), why,
                    incident.status().name(), next.name() + " " + json(output)));
            return true;
        });
        if (Boolean.TRUE.equals(advanced)) {
            log.info("incident {} {} -> {} ({})", incident.id(), incident.status(), next, what);
            return true;
        }
        return false;
    }

    private void fail(Incident incident, RuntimeException e) {
        String step = incident.status().name().toLowerCase(java.util.Locale.ROOT);
        String reason = e.getClass().getSimpleName() + ": " + e.getMessage();
        log.warn("incident {} step {} failed: {}", incident.id(), step, reason);
        int attempts = tx.execute(status -> {
            int n = incidents.recordFailure(incident.id(), reason);
            incidents.appendTimeline(incident.id(), new TimelineEvent(clock.instant(), "step.failed",
                    step + " attempt " + n + ": " + reason));
            audit.record(new AuditEntry(UUID.randomUUID(), incident.id(), "orchestrator", "step.failed", clock.instant(),
                    reason, incident.status().name(), "attempt " + n));
            return n;
        });
        if (e instanceof NonTransientAiException) {
            // The provider refused for a reason a retry cannot fix (unknown model, bad key): stop now.
            commit(incident, IncidentStatus.ESCALATED, null, null, "orchestrator", "escalated",
                    step + " failed with a permanent provider error: " + reason, null);
            return;
        }
        if (attempts >= properties.maxAttempts()) {
            // Circuit breaker: stop retrying and hand the incident to a human.
            commit(incident, IncidentStatus.ESCALATED, null, null, "orchestrator", "escalated",
                    step + " failed " + attempts + " times; last error: " + reason, null);
            return;
        }
        long delay = properties.retryDelay().toMillis() * attempts;
        retries.schedule(() -> queue.enqueue(incident.id()), delay, TimeUnit.MILLISECONDS);
    }

    IncidentContext context(Incident incident) {
        UUID id = incident.id();
        return new IncidentContext(incident,
                incidents.checkpoint(id, Checkpoint.TRIAGE, Triage.class).orElse(null),
                incidents.checkpoint(id, Checkpoint.HYPOTHESIS, Hypothesis.class).orElse(null),
                incidents.checkpoint(id, Checkpoint.PLAN, Plan.class).orElse(null),
                incidents.checkpoint(id, Checkpoint.CRITIQUE, Critique.class).orElse(null));
    }

    private List<PastIncident> pastIncidents(Incident incident) {
        return history.recent(incident.canonical().service(), incident.id());
    }

    private String json(Object value) {
        if (value == null) {
            return "";
        }
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }

    @PreDestroy
    void stop() {
        retries.shutdownNow();
    }
}
