package com.sentinel.domain;

import java.util.Map;
import java.util.UUID;

/**
 * An approved, executable action.
 *
 * @param idempotencyKey  identical for every retry of this step, so the action server never acts twice
 * @param blastRadiusLimit the most instances this action may affect
 */
public record Action(ActionType type, Map<String, Object> parameters, String idempotencyKey, int blastRadiusLimit) {

    public Action {
        parameters = Map.copyOf(parameters);
    }

    public static Action of(UUID incidentId, UUID planId, int step, PlannedAction planned) {
        Map<String, Object> p = planned.parameters();
        int blastRadius = switch (planned.action()) {
            case RESTART_SERVICE -> ((Number) p.get("instanceLimit")).intValue();
            case SCALE_SERVICE -> ((Number) p.get("replicas")).intValue();
            default -> 1;
        };
        return new Action(planned.action(), p, incidentId + ":" + planId + ":" + step, blastRadius);
    }

}
