package com.sentinel.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Incident;
import com.sentinel.domain.Triage;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.memory.PastIncident;
import java.util.List;

/** Classifies severity and decides routing. No tools: it runs on a cheap model, fast. */
public class TriageAgent {

    public static final String NAME = "TriageAgent";
    static final String PROMPT = "triage-agent.v1.md";

    private final AgentLoop loop;
    private final AgentSettings settings;
    private final AgentInputs inputs;
    private final StructuredOutput<Triage> output;
    private final String systemPrompt = Prompts.load(PROMPT);

    public TriageAgent(AgentLoop loop, StructuredOutputValidator validator, AgentSettings settings, ObjectMapper mapper) {
        this.loop = loop;
        this.settings = settings;
        this.inputs = new AgentInputs(mapper);
        this.output = new StructuredOutput<>(Triage.class, mapper, validator);
    }

    public Triage triage(Incident incident, List<PastIncident> history) {
        String user = "Classify this alert.\n\n" + inputs.alert(incident) + "\n\n"
                + (history.isEmpty() ? "No earlier incidents on this service in the last 90 days."
                        : "Earlier incidents on this service:\n" + inputs.section("history", history))
                + "\n\n" + output.format();
        return output.parse(loop.run(NAME, systemPrompt, List.of(user), List.of(), settings).text());
    }
}
