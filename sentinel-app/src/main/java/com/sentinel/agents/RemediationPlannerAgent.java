package com.sentinel.agents;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Plan;
import com.sentinel.guardrails.ActionCatalog;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.memory.IncidentContext;
import com.sentinel.tools.readonly.ReadOnlyToolSource;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.ai.tool.ToolCallback;

/**
 * Turns a hypothesis into a {@link Plan} of allowlisted actions. Every plan is checked against the
 * {@link ActionCatalog}; a plan that fails gets one repair attempt with the exact violations, then
 * is rejected. The planner can read runbooks and deployment history but has no action tools.
 */
public class RemediationPlannerAgent {

    public static final String NAME = "RemediationPlannerAgent";
    static final String PROMPT = "planner-agent.v2.md";
    /** Read-only lookups the planner needs: runbooks for what works, deployments for exact versions. */
    static final java.util.Set<String> TOOLS = java.util.Set.of("searchRunbooks", "recentDeployments");

    private final AgentLoop loop;
    private final ReadOnlyToolSource toolSource;
    private final ActionCatalog catalog;
    private final AgentSettings settings;
    private final ObjectMapper mapper;
    private final AgentInputs inputs;
    private final StructuredOutput<PlanOutput> output;
    private final String systemPrompt = Prompts.load(PROMPT).replace("{{ACTIONS}}", ActionCatalog.reference());

    public RemediationPlannerAgent(AgentLoop loop, ReadOnlyToolSource toolSource, ActionCatalog catalog,
                                   StructuredOutputValidator validator, AgentSettings settings, ObjectMapper mapper) {
        this.loop = loop;
        this.toolSource = toolSource;
        this.catalog = catalog;
        this.settings = settings;
        this.mapper = mapper;
        this.inputs = new AgentInputs(mapper);
        this.output = new StructuredOutput<>(PlanOutput.class, mapper, validator);
    }

    /**
     * @param context  the incident so far; when it holds a plan and a critique, this is a revision
     * @param revision 0 for the first plan, 1 for a revision after critique
     */
    public Plan plan(IncidentContext context, int revision) {
        StringBuilder user = new StringBuilder("Plan the remediation for this incident. Its service is \"")
                .append(context.incident().canonical().service()).append("\".\n\n")
                .append(inputs.alert(context.incident())).append("\n\n")
                .append(inputs.hypothesis(context.hypothesis()));
        if (context.triage() != null) {
            user.append("\n\n").append(inputs.section("triage", context.triage()));
        }
        if (revision > 0 && context.plan() != null && context.critique() != null) {
            user.append("\n\nYour previous plan and the critic's review. Revise the plan to address every required change.\n")
                    .append(inputs.section("previous_plan", context.plan())).append("\n\n")
                    .append(inputs.section("critique", context.critique()));
        }
        user.append("\n\n").append(output.format());

        List<ToolCallback> tools = toolSource.tools().stream()
                .filter(t -> TOOLS.contains(t.getToolDefinition().name())).toList();
        List<String> messages = new ArrayList<>(List.of(user.toString()));
        String service = context.incident().canonical().service();

        Plan plan = toPlan(output.parse(loop.run(NAME, systemPrompt, messages, tools, settings).text()), revision);
        List<String> violations = catalog.violations(plan, service);
        if (violations.isEmpty()) {
            return plan;
        }
        messages.add("Your previous answer was:\n" + json(plan) + "\n\nSentinel rejected it:\n- "
                + String.join("\n- ", violations) + "\n\nReturn a corrected plan in the same JSON format.");
        Plan repaired = toPlan(output.parse(loop.run(NAME, systemPrompt, messages, tools, settings).text()), revision);
        List<String> stillWrong = catalog.violations(repaired, service);
        if (!stillWrong.isEmpty()) {
            throw new InvalidAgentOutputException("plan failed the action catalog after one repair: " + stillWrong);
        }
        return repaired;
    }

    private static Plan toPlan(PlanOutput out, int revision) {
        return new Plan(UUID.randomUUID(), revision, out.summary(), out.steps(), out.escalate(), out.escalationReason());
    }

    private String json(Object value) {
        try {
            return mapper.writeValueAsString(value);
        } catch (JsonProcessingException e) {
            throw new IllegalStateException(e);
        }
    }
}
