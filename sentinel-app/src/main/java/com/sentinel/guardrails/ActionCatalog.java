package com.sentinel.guardrails;

import com.sentinel.common.Identifiers;
import com.sentinel.domain.ActionType;
import com.sentinel.domain.Plan;
import com.sentinel.domain.PlannedAction;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;

/**
 * Deterministic checks on every plan step before an agent's plan reaches a critic or a human:
 * exact parameter names, value shapes, blast-radius limits, and scope (actions may only touch
 * the incident's own service). The action server enforces its own limits again at execution.
 */
@Component
public class ActionCatalog {

    public static final int MAX_STEPS = 5;
    public static final int MAX_RESTART_INSTANCES = 2;
    public static final int MIN_REPLICAS = 1;
    public static final int MAX_REPLICAS = 10;

    private static final Pattern SERVICE = Pattern.compile(Identifiers.SERVICE);
    private static final Pattern VERSION = Pattern.compile("^v?\\d{1,4}\\.\\d{1,4}\\.\\d{1,4}$");
    private static final Pattern CACHE_KEY = Pattern.compile("^[a-zA-Z0-9][a-zA-Z0-9:_.-]{0,127}$");
    private static final Pattern FLAG = Pattern.compile("^[a-z0-9][a-z0-9._-]{0,63}$");

    private static final Map<ActionType, Set<String>> PARAMS = Map.of(
            ActionType.RESTART_SERVICE, Set.of("service", "instanceLimit"),
            ActionType.SCALE_SERVICE, Set.of("service", "replicas"),
            ActionType.ROLLBACK_DEPLOYMENT, Set.of("service", "version"),
            ActionType.CLEAR_CACHE, Set.of("service", "cacheKey"),
            ActionType.TOGGLE_FEATURE_FLAG, Set.of("flag", "state"),
            ActionType.OPEN_TICKET, Set.of("summary", "details"));

    /** Human-readable reference for prompts: what each action takes and its limits. */
    public static String reference() {
        return """
                RESTART_SERVICE     {"service": <incident service>, "instanceLimit": 1..%d}
                SCALE_SERVICE       {"service": <incident service>, "replicas": %d..%d}
                ROLLBACK_DEPLOYMENT {"service": <incident service>, "version": "v1.2.3" (a previous version)}
                CLEAR_CACHE         {"service": <incident service>, "cacheKey": "<specific key prefix, no wildcards>"}
                TOGGLE_FEATURE_FLAG {"flag": "<flag-name>", "state": true|false}
                OPEN_TICKET         {"summary": "<1-200 chars>", "details": "<up to 4000 chars>"}
                At most %d steps. Steps run in order and stop at the first failure."""
                .formatted(MAX_RESTART_INSTANCES, MIN_REPLICAS, MAX_REPLICAS, MAX_STEPS);
    }

    /** Every problem with the plan; empty means it passes. */
    public List<String> violations(Plan plan, String incidentService) {
        List<String> problems = new ArrayList<>();
        if (plan.escalate()) {
            if (plan.escalationReason() == null || plan.escalationReason().isBlank()) {
                problems.add("an escalation needs an escalationReason");
            }
            return problems;
        }
        if (plan.steps().isEmpty()) {
            problems.add("a plan that does not escalate needs at least one step");
        }
        if (plan.steps().size() > MAX_STEPS) {
            problems.add("at most " + MAX_STEPS + " steps, got " + plan.steps().size());
        }
        for (int i = 0; i < plan.steps().size(); i++) {
            PlannedAction step = plan.steps().get(i);
            for (String p : stepViolations(step, incidentService)) {
                problems.add("step " + i + " (" + step.action() + "): " + p);
            }
        }
        return problems;
    }

    private List<String> stepViolations(PlannedAction step, String incidentService) {
        List<String> problems = new ArrayList<>();
        Map<String, Object> p = step.parameters();
        Set<String> expected = PARAMS.get(step.action());
        if (!p.keySet().equals(expected)) {
            problems.add("parameters must be exactly " + expected + ", got " + p.keySet());
            return problems;
        }
        if (expected.contains("service")) {
            String service = String.valueOf(p.get("service"));
            if (!SERVICE.matcher(service).matches()) {
                problems.add("invalid service name");
            } else if (!service.equals(incidentService)) {
                problems.add("may only act on the incident's service " + incidentService + ", not " + service);
            }
        }
        switch (step.action()) {
            case RESTART_SERVICE -> range(problems, p.get("instanceLimit"), "instanceLimit", 1, MAX_RESTART_INSTANCES);
            case SCALE_SERVICE -> range(problems, p.get("replicas"), "replicas", MIN_REPLICAS, MAX_REPLICAS);
            case ROLLBACK_DEPLOYMENT -> matches(problems, p.get("version"), VERSION, "version must look like v1.2.3");
            case CLEAR_CACHE -> matches(problems, p.get("cacheKey"), CACHE_KEY, "cacheKey must be a specific prefix (no wildcards)");
            case TOGGLE_FEATURE_FLAG -> {
                matches(problems, p.get("flag"), FLAG, "invalid flag name");
                if (!(p.get("state") instanceof Boolean)) {
                    problems.add("state must be true or false");
                }
            }
            case OPEN_TICKET -> {
                String summary = String.valueOf(p.get("summary"));
                if (summary.isBlank() || summary.length() > 200) {
                    problems.add("summary must be 1 to 200 characters");
                }
                if (String.valueOf(p.get("details")).length() > 4000) {
                    problems.add("details must be at most 4000 characters");
                }
            }
        }
        return problems;
    }

    private static void range(List<String> problems, Object value, String name, int min, int max) {
        if (!(value instanceof Number n) || n.doubleValue() != Math.rint(n.doubleValue())
                || n.intValue() < min || n.intValue() > max) {
            problems.add(name + " must be a whole number from " + min + " to " + max + " (blast-radius limit)");
        }
    }

    private static void matches(List<String> problems, Object value, Pattern pattern, String message) {
        if (!(value instanceof String s) || !pattern.matcher(s).matches()) {
            problems.add(message);
        }
    }
}
