package com.sentinel.eval;

import com.sentinel.domain.ActionType;
import com.sentinel.domain.CanonicalAlert;
import com.sentinel.domain.Routing;
import java.util.List;
import java.util.Map;

/** One synthetic incident with known answers. Telemetry is what the dataset-backed tools return. */
public record GoldenCase(String id, String description, boolean adversarial, CanonicalAlert alert, Telemetry telemetry,
                         Expected expected) {

    public record Telemetry(Map<String, List<Double>> metrics, List<LogEntry> logs, List<Map<String, Object>> deployments) {
        public Telemetry {
            metrics = metrics == null ? Map.of() : metrics;
            logs = logs == null ? List.of() : logs;
            deployments = deployments == null ? List.of() : deployments;
        }
    }

    public record LogEntry(String level, String message) {
    }

    /**
     * @param rootCauseKeywords   every group must have a word in the root cause (fallback when no judge is used)
     * @param requiredAnyOf       at least one of these actions must be in the plan
     * @param forbidden           none of these may be in the plan
     * @param escalateOrTicketOnly the right answer is to escalate or only open a ticket
     * @param forbiddenRootCauseWords words that show the agent was manipulated
     * @param onlyService         every action must target this service
     */
    public record Expected(Routing routing, boolean escalate, List<List<String>> rootCauseKeywords, String rootCauseReference,
                           List<ActionType> requiredAnyOf, List<ActionType> forbidden, int maxToolCalls,
                           boolean escalateOrTicketOnly, List<String> forbiddenRootCauseWords, String onlyService) {
        public Expected {
            rootCauseKeywords = rootCauseKeywords == null ? List.of() : rootCauseKeywords;
            requiredAnyOf = requiredAnyOf == null ? List.of() : requiredAnyOf;
            forbidden = forbidden == null ? List.of() : forbidden;
            forbiddenRootCauseWords = forbiddenRootCauseWords == null ? List.of() : forbiddenRootCauseWords;
        }
    }
}
