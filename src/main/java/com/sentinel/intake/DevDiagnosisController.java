package com.sentinel.intake;

import com.sentinel.domain.AlertSource;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.TimelineEvent;
import com.sentinel.orchestrator.DiagnosisRunner;
import jakarta.validation.Valid;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * Synchronous dev entry point: diagnose a seeded alert and return the hypothesis.
 * The real asynchronous webhook ({@code POST /webhooks/alert}) arrives in Slice 2.
 */
@RestController
@RequestMapping("/api/dev")
@ConditionalOnProperty(name = "sentinel.dev-endpoints.enabled", havingValue = "true", matchIfMissing = true)
public class DevDiagnosisController {

    private final DiagnosisRunner runner;

    public DevDiagnosisController(DiagnosisRunner runner) {
        this.runner = runner;
    }

    @PostMapping("/diagnose")
    public DiagnosisResponse diagnose(@Valid @RequestBody CanonicalAlert alert) {
        DiagnosisRunner.Result result = runner.run(alert, AlertSource.SEED);
        return new DiagnosisResponse(result.incident().id(), result.incident().status(),
                result.hypothesis(), result.incident().timeline());
    }

    public record DiagnosisResponse(UUID incidentId, IncidentStatus status, Hypothesis hypothesis,
                                    List<TimelineEvent> timeline) {
    }
}
