package com.sentinel.agents;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.times;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.ActionType;
import com.sentinel.domain.Evidence;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Plan;
import com.sentinel.domain.Routing;
import com.sentinel.domain.Severity;
import com.sentinel.domain.Triage;
import com.sentinel.domain.Verdict;
import com.sentinel.guardrails.ActionCatalog;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.memory.IncidentContext;
import com.sentinel.support.FakeReadOnlyTools;
import com.sentinel.support.TestJson;
import jakarta.validation.Validation;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import org.springframework.ai.model.tool.ToolCallingManager;

/** Triage, planner and critic with a scripted model: schemas, the catalog check, and the planner's one repair. */
class PlannerAndCriticTest {

    private final ObjectMapper mapper = TestJson.mapper();
    private final ChatModel chatModel = mock(ChatModel.class);
    private final AgentLoop loop = new AgentLoop(chatModel, ToolCallingManager.builder().build());
    private final StructuredOutputValidator validator =
            new StructuredOutputValidator(Validation.buildDefaultValidatorFactory().getValidator());
    private final AgentSettings settings = new AgentSettings("m", 0.0, 3, 3);
    private final RemediationPlannerAgent planner = new RemediationPlannerAgent(loop, FakeReadOnlyTools.source(),
            new ActionCatalog(), validator, settings, mapper);

    private static final String GOOD_PLAN = """
            {"summary":"Roll back","steps":[{"action":"ROLLBACK_DEPLOYMENT","parameters":{"service":"checkout","version":"v2.13.2"},
             "rationale":"deploy caused it","risk":"MEDIUM"}],"escalate":false}""";
    private static final String OUT_OF_SCOPE_PLAN = GOOD_PLAN.replace("\"service\":\"checkout\"", "\"service\":\"payments\"");

    private IncidentContext context() {
        Hypothesis h = new Hypothesis("bad deploy exhausted the pool", 0.9,
                List.of(new Evidence("recentDeployments", "v2.14.0 26m ago", "v2.14.0")), List.of());
        return new IncidentContext(DiagnosisAgentTest.incident(), new Triage(Severity.SEV1, Routing.INVESTIGATE, "x"), h, null, null);
    }

    private static ChatResponse answer(String text) {
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    @Test
    void triageReturnsAValidatedClassification() {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(
                "{\"severity\":\"SEV1\",\"routing\":\"INVESTIGATE\",\"rationale\":\"customer-facing\"}"));

        Triage t = new TriageAgent(loop, validator, new AgentSettings("cheap", 0.0, 0, 0), mapper)
                .triage(DiagnosisAgentTest.incident(), List.of());

        assertThat(t.routing()).isEqualTo(Routing.INVESTIGATE);
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        assertThat(((ToolCallingChatOptions) prompt.getValue().getOptions()).getToolCallbacks()).as("triage has no tools").isEmpty();
        assertThat(prompt.getValue().getOptions().getModel()).isEqualTo("cheap");
    }

    @Test
    void plannerGetsOnlyRunbookAndDeploymentLookupsAndReturnsACatalogValidPlan() {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(GOOD_PLAN));

        Plan plan = planner.plan(context(), 0);

        assertThat(plan.id()).isNotNull();
        assertThat(plan.steps()).singleElement().satisfies(s -> assertThat(s.action()).isEqualTo(ActionType.ROLLBACK_DEPLOYMENT));
        ArgumentCaptor<Prompt> prompt = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel).call(prompt.capture());
        assertThat(((ToolCallingChatOptions) prompt.getValue().getOptions()).getToolCallbacks())
                .extracting(t -> t.getToolDefinition().name()).containsExactlyInAnyOrder("searchRunbooks", "recentDeployments");
        assertThat(prompt.getValue().getInstructions().get(0).getText()).contains("ROLLBACK_DEPLOYMENT").doesNotContain("{{ACTIONS}}");
    }

    @Test
    void plannerRepairsOnceWithTheExactViolations() {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(OUT_OF_SCOPE_PLAN), answer(GOOD_PLAN));

        Plan plan = planner.plan(context(), 0);

        assertThat(plan.steps().get(0).parameters()).containsEntry("service", "checkout");
        ArgumentCaptor<Prompt> prompts = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, times(2)).call(prompts.capture());
        assertThat(prompts.getAllValues().get(1).getInstructions().get(2).getText())
                .contains("Sentinel rejected it").contains("may only act on the incident's service checkout");
    }

    @Test
    void plannerGivesUpAfterOneFailedRepair() {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(OUT_OF_SCOPE_PLAN));

        assertThatThrownBy(() -> planner.plan(context(), 0))
                .isInstanceOf(InvalidAgentOutputException.class).hasMessageContaining("after one repair");
        verify(chatModel, times(2)).call(any(Prompt.class));
    }

    @Test
    void plannerMayEscalateInsteadOfActing() {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(
                "{\"summary\":\"No safe action\",\"steps\":[],\"escalate\":true,\"escalationReason\":\"possible data corruption\"}"));

        Plan plan = planner.plan(context(), 0);

        assertThat(plan.escalate()).isTrue();
        assertThat(plan.steps()).isEmpty();
    }

    @Test
    void criticVerdictsAreValidatedAndReviseMustSayWhatToChange() {
        CriticAgent critic = new CriticAgent(loop, validator, new AgentSettings("m", 0.0, 0, 0), mapper);
        IncidentContext withPlan = new IncidentContext(context().incident(), context().triage(), context().hypothesis(),
                planner.plan(withAnswer(GOOD_PLAN), 0), null);

        when(chatModel.call(any(Prompt.class))).thenReturn(answer(
                "{\"verdict\":\"APPROVE\",\"summary\":\"fine\",\"concerns\":[],\"requiredChanges\":[]}"));
        assertThat(critic.review(withPlan).verdict()).isEqualTo(Verdict.APPROVE);

        when(chatModel.call(any(Prompt.class))).thenReturn(answer(
                "{\"verdict\":\"REVISE\",\"summary\":\"hmm\",\"concerns\":[],\"requiredChanges\":[]}"));
        assertThatThrownBy(() -> critic.review(withPlan)).isInstanceOf(InvalidAgentOutputException.class)
                .hasMessageContaining("must list the required changes");
    }

    private IncidentContext withAnswer(String plan) {
        when(chatModel.call(any(Prompt.class))).thenReturn(answer(plan));
        return context();
    }
}
