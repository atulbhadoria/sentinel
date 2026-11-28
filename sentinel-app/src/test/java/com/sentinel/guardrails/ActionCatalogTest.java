package com.sentinel.guardrails;

import static org.assertj.core.api.Assertions.assertThat;

import com.sentinel.domain.ActionType;
import com.sentinel.domain.Plan;
import com.sentinel.domain.PlannedAction;
import com.sentinel.domain.RiskLevel;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class ActionCatalogTest {

    private final ActionCatalog catalog = new ActionCatalog();

    private static Plan plan(PlannedAction... steps) {
        return new Plan(UUID.randomUUID(), 0, "fix", List.of(steps), false, null);
    }

    private static PlannedAction step(ActionType type, Map<String, Object> params) {
        return new PlannedAction(type, params, "because", RiskLevel.LOW);
    }

    @Test
    void acceptsAWellFormedInScopePlan() {
        Plan plan = plan(
                step(ActionType.ROLLBACK_DEPLOYMENT, Map.of("service", "checkout", "version", "v2.13.2")),
                step(ActionType.RESTART_SERVICE, Map.of("service", "checkout", "instanceLimit", 1)),
                step(ActionType.TOGGLE_FEATURE_FLAG, Map.of("flag", "email-search", "state", false)),
                step(ActionType.OPEN_TICKET, Map.of("summary", "Add index", "details", "orders.customer_email")));

        assertThat(catalog.violations(plan, "checkout")).isEmpty();
    }

    @Test
    void refusesActionsOnOtherServices() {
        Plan plan = plan(step(ActionType.RESTART_SERVICE, Map.of("service", "payments", "instanceLimit", 1)));

        assertThat(catalog.violations(plan, "checkout")).singleElement().asString()
                .contains("may only act on the incident's service checkout");
    }

    @Test
    void enforcesBlastRadiusLimits() {
        assertThat(catalog.violations(plan(step(ActionType.RESTART_SERVICE, Map.of("service", "checkout", "instanceLimit", 5))), "checkout"))
                .singleElement().asString().contains("blast-radius");
        assertThat(catalog.violations(plan(step(ActionType.SCALE_SERVICE, Map.of("service", "checkout", "replicas", 40))), "checkout"))
                .singleElement().asString().contains("blast-radius");
        assertThat(catalog.violations(plan(step(ActionType.RESTART_SERVICE, Map.of("service", "checkout", "instanceLimit", 1.5))), "checkout"))
                .isNotEmpty();
    }

    @Test
    void requiresExactlyTheDeclaredParameters() {
        Plan plan = plan(step(ActionType.RESTART_SERVICE, Map.of("service", "checkout", "instanceLimit", 1, "command", "rm -rf /")));

        assertThat(catalog.violations(plan, "checkout")).singleElement().asString().contains("parameters must be exactly");
    }

    @Test
    void refusesWildcardCacheClearsAndMalformedValues() {
        assertThat(catalog.violations(plan(step(ActionType.CLEAR_CACHE, Map.of("service", "checkout", "cacheKey", "*"))), "checkout")).isNotEmpty();
        assertThat(catalog.violations(plan(step(ActionType.ROLLBACK_DEPLOYMENT, Map.of("service", "checkout", "version", "latest"))), "checkout")).isNotEmpty();
        assertThat(catalog.violations(plan(step(ActionType.TOGGLE_FEATURE_FLAG, Map.of("flag", "x", "state", "off"))), "checkout")).isNotEmpty();
    }

    @Test
    void boundsPlanLengthAndRequiresStepsOrAnEscalation() {
        PlannedAction ticket = step(ActionType.OPEN_TICKET, Map.of("summary", "s", "details", "d"));
        assertThat(catalog.violations(plan(ticket, ticket, ticket, ticket, ticket, ticket), "checkout"))
                .anySatisfy(v -> assertThat(v).contains("at most 5 steps"));
        assertThat(catalog.violations(plan(), "checkout")).anySatisfy(v -> assertThat(v).contains("at least one step"));
        assertThat(catalog.violations(new Plan(UUID.randomUUID(), 0, "s", List.of(), true, "too risky"), "checkout")).isEmpty();
        assertThat(catalog.violations(new Plan(UUID.randomUUID(), 0, "s", List.of(), true, " "), "checkout")).isNotEmpty();
    }
}
