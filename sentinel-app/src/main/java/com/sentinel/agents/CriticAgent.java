package com.sentinel.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Critique;
import com.sentinel.domain.Verdict;
import com.sentinel.guardrails.ActionCatalog;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.memory.IncidentContext;
import java.util.List;

/** Reviews a plan for risk, scope and blast radius before it reaches a human. No tools. */
public class CriticAgent {

    public static final String NAME = "CriticAgent";
    static final String PROMPT = "critic-agent.v1.md";

    private final AgentLoop loop;
    private final AgentSettings settings;
    private final AgentInputs inputs;
    private final StructuredOutput<Critique> output;
    private final String systemPrompt = Prompts.load(PROMPT).replace("{{ACTIONS}}", ActionCatalog.reference());

    public CriticAgent(AgentLoop loop, StructuredOutputValidator validator, AgentSettings settings, ObjectMapper mapper) {
        this.loop = loop;
        this.settings = settings;
        this.inputs = new AgentInputs(mapper);
        this.output = new StructuredOutput<>(Critique.class, mapper, validator);
    }

    public Critique review(IncidentContext context) {
        StringBuilder user = new StringBuilder("Review this remediation plan.\n\n")
                .append(inputs.alert(context.incident())).append("\n\n")
                .append(inputs.section("hypothesis", context.hypothesis())).append("\n\n");
        if (context.triage() != null) {
            user.append(inputs.section("triage", context.triage())).append("\n\n");
        }
        user.append(inputs.section("plan", context.plan())).append("\n\n").append(output.format());

        Critique critique = output.parse(loop.run(NAME, systemPrompt, List.of(user.toString()), List.of(), settings).text());
        if (critique.verdict() == Verdict.REVISE && critique.requiredChanges().isEmpty()) {
            throw new InvalidAgentOutputException("a REVISE verdict must list the required changes");
        }
        return critique;
    }
}
