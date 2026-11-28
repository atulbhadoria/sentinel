package com.sentinel.approval;

import com.sentinel.domain.Critique;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Plan;
import com.sentinel.domain.Severity;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.domain.Triage;
import com.sentinel.llm.IncidentCost;
import com.sentinel.orchestrator.Checkpoint;
import com.sentinel.orchestrator.IncidentRepository;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.security.Principal;
import java.time.Instant;
import java.util.List;
import java.util.NoSuchElementException;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ProblemDetail;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.web.bind.annotation.ExceptionHandler;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** Read incidents, and the approval gate: {@code POST /api/incidents/{id}/approval}. */
@RestController
@RequestMapping("/api/incidents")
public class IncidentController {

    public record IncidentView(UUID id, IncidentStatus status, Severity severity, String fingerprint, String alertName,
                               String service, Triage triage, Hypothesis hypothesis, Plan plan, Critique critique,
                               IncidentCost.Summary cost, List<TimelineEvent> timeline) {
    }

    public record IncidentSummary(UUID id, IncidentStatus status, String severity, String alertName, String service,
                                  Instant createdAt) {
    }

    public record ApprovalRequest(@NotNull UUID planId, @NotNull ApprovalService.Decision decision,
                                  @Size(max = 2000) String comment) {
    }

    private final IncidentRepository incidents;
    private final ApprovalService approvals;
    private final JdbcClient jdbc;
    private final IncidentCost cost;

    public IncidentController(IncidentRepository incidents, ApprovalService approvals, JdbcClient jdbc, IncidentCost cost) {
        this.cost = cost;
        this.incidents = incidents;
        this.approvals = approvals;
        this.jdbc = jdbc;
    }

    @GetMapping
    public List<IncidentSummary> list(@RequestParam(required = false) IncidentStatus status,
                                      @RequestParam(defaultValue = "50") int limit) {
        return jdbc.sql("""
                        select id, status, severity, canonical->>'alertName' as alert, canonical->>'service' as service, created_at
                        from incidents where (cast(:status as text) is null or status = :status)
                        order by created_at desc limit :limit""")
                .param("status", status == null ? null : status.name()).param("limit", Math.min(Math.max(limit, 1), 200))
                .query((rs, n) -> new IncidentSummary(rs.getObject("id", UUID.class), IncidentStatus.valueOf(rs.getString("status")),
                        rs.getString("severity"), rs.getString("alert"), rs.getString("service"), rs.getTimestamp("created_at").toInstant()))
                .list();
    }

    @GetMapping("/{id}")
    public IncidentView get(@PathVariable UUID id) {
        Incident i = incidents.find(id).orElseThrow(() -> new NoSuchElementException("no incident " + id));
        return new IncidentView(i.id(), i.status(), i.severity(), i.fingerprint(), i.canonical().alertName(),
                i.canonical().service(),
                incidents.checkpoint(id, Checkpoint.TRIAGE, Triage.class).orElse(null),
                incidents.checkpoint(id, Checkpoint.HYPOTHESIS, Hypothesis.class).orElse(null),
                incidents.checkpoint(id, Checkpoint.PLAN, Plan.class).orElse(null),
                incidents.checkpoint(id, Checkpoint.CRITIQUE, Critique.class).orElse(null),
                cost.of(id), i.timeline());
    }

    @PostMapping("/{id}/approval")
    public IncidentView decide(@PathVariable UUID id, @Valid @RequestBody ApprovalRequest request, Principal approver) {
        approvals.decide(id, request.planId(), request.decision(), approver.getName(), request.comment());
        return get(id);
    }

    @ExceptionHandler(NoSuchElementException.class)
    ProblemDetail notFound(NoSuchElementException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.NOT_FOUND, e.getMessage());
    }

    @ExceptionHandler(ApprovalConflictException.class)
    ProblemDetail conflict(ApprovalConflictException e) {
        return ProblemDetail.forStatusAndDetail(HttpStatus.CONFLICT, e.getMessage());
    }
}
