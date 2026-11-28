package com.sentinel.intake;

import com.fasterxml.jackson.databind.JsonNode;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RestController;

/**
 * {@code POST /webhooks/alert}: records alerts and returns at once; investigation happens on the
 * queue. Accepts Alertmanager and Sentinel's generic schema. Invalid alerts in a batch are
 * reported and skipped without failing the others.
 */
@RestController
public class AlertWebhookController {

    public record Accepted(UUID incidentId, String fingerprint, boolean deduplicated) {
    }

    public record Rejected(int index, String reason) {
    }

    public record Response(List<Accepted> accepted, List<Rejected> rejected, int resolvedNotices) {
    }

    private final List<AlertAdapter> adapters;
    private final IntakeService intake;

    AlertWebhookController(List<AlertAdapter> adapters, IntakeService intake) {
        this.adapters = adapters;
        this.intake = intake;
    }

    @PostMapping("/webhooks/alert")
    public ResponseEntity<?> receive(@RequestBody JsonNode payload) {
        // Alertmanager first: its payload also has an "alerts" array.
        AlertAdapter adapter = adapters.stream()
                .sorted((a, b) -> a instanceof AlertmanagerAdapter ? -1 : b instanceof AlertmanagerAdapter ? 1 : 0)
                .filter(a -> a.supports(payload))
                .findFirst().orElse(null);
        if (adapter == null) {
            return ResponseEntity.status(HttpStatus.BAD_REQUEST)
                    .body(Map.of("error", "unrecognized alert payload: expected Alertmanager or Sentinel's alert schema"));
        }
        List<Accepted> accepted = new ArrayList<>();
        List<Rejected> rejected = new ArrayList<>();
        int resolved = 0;
        for (AlertAdapter.Parsed parsed : adapter.parse(payload)) {
            if (parsed.alert() == null) {
                rejected.add(new Rejected(parsed.index(), parsed.rejection()));
                continue;
            }
            var outcome = intake.accept(parsed.alert(), adapter.source());
            if (parsed.alert().resolved()) {
                resolved++;
            } else if (outcome.isPresent()) {
                accepted.add(new Accepted(outcome.get().incidentId(), outcome.get().fingerprint(), !outcome.get().created()));
            }
        }
        HttpStatus status = accepted.isEmpty() && resolved == 0 ? HttpStatus.BAD_REQUEST : HttpStatus.OK;
        return ResponseEntity.status(status).body(new Response(accepted, rejected, resolved));
    }
}
