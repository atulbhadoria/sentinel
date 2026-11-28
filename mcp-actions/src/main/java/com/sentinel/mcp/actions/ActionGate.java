package com.sentinel.mcp.actions;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.common.ApprovalTokens;
import java.time.Clock;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.function.Supplier;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * The single path every action takes: verify approval, deduplicate, run (or describe), audit.
 * Parameter and blast-radius validation happen before the gate, in {@link ActionTools}.
 */
public class ActionGate {

    private static final Logger AUDIT = LoggerFactory.getLogger("sentinel.actions.audit");
    static final int MAX_REMEMBERED = 10_000;

    /** What a call would do to the target, for dry-runs and the audit trail. */
    public record TargetCall(String method, String url, Map<String, Object> body) {
    }

    private final ApprovalTokens tokens;
    private final Clock clock;
    private final ObjectMapper mapper;
    // Idempotency: first result per key, failures included, so a retry never acts twice.
    private final Map<String, String> results = Collections.synchronizedMap(new LinkedHashMap<>(16, 0.75f, false) {
        @Override
        protected boolean removeEldestEntry(Map.Entry<String, String> eldest) {
            return size() > MAX_REMEMBERED;
        }
    });

    public ActionGate(ApprovalTokens tokens, Clock clock, ObjectMapper mapper) {
        this.tokens = tokens;
        this.clock = clock;
        this.mapper = mapper;
    }

    public String run(String action, Map<String, Object> params, String approvalToken, boolean dryRun,
                      TargetCall call, Supplier<TargetResponse> execute) {
        if (dryRun) {
            audit("DRY_RUN", action, params, null, "");
            return json(Map.of("status", "DRY_RUN", "action", action, "params", params, "wouldCall", call));
        }
        ApprovalTokens.Claims claims;
        try {
            claims = tokens.verify(approvalToken, clock.instant());
        } catch (ApprovalTokens.InvalidApprovalException e) {
            audit("REJECTED", action, params, null, e.getMessage());
            throw new ActionRejectedException("not approved: " + e.getMessage());
        }
        if (!claims.action().equals(action)) {
            audit("REJECTED", action, params, claims, "token approves " + claims.action());
            throw new ActionRejectedException("not approved: token is for " + claims.action() + ", not " + action);
        }
        if (!claims.paramsDigest().equals(ApprovalTokens.paramsDigest(params))) {
            audit("REJECTED", action, params, claims, "parameters differ from the approved ones");
            throw new ActionRejectedException("not approved: parameters differ from the approved ones");
        }
        String previous = results.get(claims.idempotencyKey());
        if (previous != null) {
            audit("DUPLICATE", action, params, claims, "returning the first result");
            return previous;
        }
        synchronized (this) {
            previous = results.get(claims.idempotencyKey());
            if (previous != null) {
                audit("DUPLICATE", action, params, claims, "returning the first result");
                return previous;
            }
            String result;
            String outcome;
            try {
                TargetResponse response = execute.get();
                outcome = response.success() ? "EXECUTED" : "FAILED";
                result = json(Map.of("status", outcome, "action", action, "params", params, "called", call,
                        "httpStatus", response.status(), "response", response.body()));
            } catch (RuntimeException e) {
                outcome = "FAILED";
                result = json(Map.of("status", outcome, "action", action, "params", params, "called", call,
                        "error", String.valueOf(e.getMessage())));
            }
            results.put(claims.idempotencyKey(), result);
            audit(outcome, action, params, claims, "");
            return result;
        }
    }

    private void audit(String outcome, String action, Map<String, Object> params, ApprovalTokens.Claims claims, String detail) {
        Map<String, Object> entry = new LinkedHashMap<>();
        entry.put("at", clock.instant().toString());
        entry.put("outcome", outcome);
        entry.put("action", action);
        entry.put("params", params);
        if (claims != null) {
            entry.put("incidentId", claims.incidentId());
            entry.put("planId", claims.planId());
            entry.put("step", claims.step());
            entry.put("approver", claims.approver());
            entry.put("idempotencyKey", claims.idempotencyKey());
        }
        entry.put("detail", detail);
        AUDIT.info(json(entry));
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
