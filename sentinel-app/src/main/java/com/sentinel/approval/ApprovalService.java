package com.sentinel.approval;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.ApprovalTokens;
import com.sentinel.domain.Action;
import com.sentinel.domain.AuditEntry;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Plan;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.intake.IncidentQueue;
import com.sentinel.observability.AuditLog;
import com.sentinel.orchestrator.Checkpoint;
import com.sentinel.orchestrator.IncidentRepository;
import java.sql.Timestamp;
import java.time.Clock;
import java.time.Instant;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;

/**
 * The human approval gate. A decision applies to one specific plan of an incident that is waiting
 * for approval. Approving turns each step into an {@link Action} with an idempotency key and a
 * signed approval token; this is the only code that signs tokens.
 */
@Service
public class ApprovalService {

    public enum Decision { APPROVE, REJECT }

    private final IncidentRepository incidents;
    private final JdbcClient jdbc;
    private final AuditLog audit;
    private final ApprovalTokens tokens;
    private final ApprovalProperties properties;
    private final ObjectMapper mapper;
    private final Clock clock;
    private final IncidentQueue queue;

    public ApprovalService(IncidentRepository incidents, JdbcClient jdbc, AuditLog audit, ApprovalProperties properties,
                           ObjectMapper mapper, Clock clock, IncidentQueue queue) {
        this.queue = queue;
        this.incidents = incidents;
        this.jdbc = jdbc;
        this.audit = audit;
        this.tokens = new ApprovalTokens(properties.secret()); // refuses a missing or short secret at startup
        this.properties = properties;
        this.mapper = mapper;
        this.clock = clock;
    }

    @Transactional
    public IncidentStatus decide(UUID incidentId, UUID planId, Decision decision, String approver, String comment) {
        Incident incident = incidents.find(incidentId).orElseThrow(() -> new NoSuchElementException("no incident " + incidentId));
        if (incident.status() != IncidentStatus.AWAITING_APPROVAL) {
            throw new ApprovalConflictException("incident is " + incident.status() + ", not AWAITING_APPROVAL");
        }
        Plan plan = incidents.checkpoint(incidentId, Checkpoint.PLAN, Plan.class)
                .orElseThrow(() -> new ApprovalConflictException("incident has no plan"));
        if (!plan.id().equals(planId)) {
            throw new ApprovalConflictException("plan " + planId + " is not the current plan " + plan.id());
        }
        Instant now = clock.instant();
        IncidentStatus next = decision == Decision.APPROVE ? IncidentStatus.APPROVED : IncidentStatus.REJECTED;
        if (!incidents.advance(incidentId, IncidentStatus.AWAITING_APPROVAL, next, null, null)) {
            throw new ApprovalConflictException("incident changed while deciding; reload and try again");
        }
        jdbc.sql("""
                        insert into approvals (id, incident_id, plan_id, decision, approver, comment, decided_at)
                        values (:id, :incident, :plan, :decision, :approver, :comment, :at)""")
                .param("id", UUID.randomUUID()).param("incident", incidentId).param("plan", planId)
                .param("decision", next.name()).param("approver", approver)
                .param("comment", comment == null ? "" : comment).param("at", Timestamp.from(now))
                .update();
        if (decision == Decision.APPROVE) {
            Instant expires = now.plus(properties.tokenTtl());
            for (int step = 0; step < plan.steps().size(); step++) {
                Action action = Action.of(incidentId, planId, step, plan.steps().get(step));
                String token = tokens.sign(new ApprovalTokens.Claims(incidentId.toString(), planId.toString(), step,
                        action.type().toolName(), ApprovalTokens.paramsDigest(action.parameters()),
                        action.idempotencyKey(), approver, expires));
                jdbc.sql("""
                                insert into approved_actions (incident_id, plan_id, step, action, parameters, idempotency_key,
                                                              blast_radius, approval_token, expires_at)
                                values (:incident, :plan, :step, :action, :params::jsonb, :key, :radius, :token, :expires)""")
                        .param("incident", incidentId).param("plan", planId).param("step", step)
                        .param("action", action.type().name()).param("params", json(action.parameters()))
                        .param("key", action.idempotencyKey()).param("radius", action.blastRadiusLimit())
                        .param("token", token).param("expires", Timestamp.from(expires))
                        .update();
            }
        }
        String what = decision == Decision.APPROVE ? "plan.approved" : "plan.rejected";
        String why = (comment == null || comment.isBlank() ? "" : comment + " ") + "(plan " + planId + ")";
        incidents.appendTimeline(incidentId, new TimelineEvent(now, what, approver + ": " + why));
        if (decision == Decision.APPROVE) {
            // Hand to the executor once the approval is committed.
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    queue.enqueue(incidentId);
                }
            });
        }
        audit.record(new AuditEntry(UUID.randomUUID(), incidentId, "human:" + approver, what, now, why,
                IncidentStatus.AWAITING_APPROVAL.name(), next.name()));
        return next;
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
