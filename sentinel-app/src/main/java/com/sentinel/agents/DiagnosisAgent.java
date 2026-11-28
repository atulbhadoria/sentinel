package com.sentinel.agents;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.domain.Evidence;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.ToolCallRecord;
import com.sentinel.domain.Triage;
import com.sentinel.guardrails.InvalidAgentOutputException;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.memory.PastIncident;
import com.sentinel.tools.readonly.ReadOnlyToolSource;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;

/**
 * Investigates one incident with the read-only tools and returns a validated {@link Hypothesis}.
 * Its evidence must cite tools that actually ran; Sentinel, not the model, records the calls.
 */
public class DiagnosisAgent {

    public static final String NAME = "DiagnosisAgent";
    static final String PROMPT = "diagnosis-agent.v2.md";
    private static final Logger log = LoggerFactory.getLogger(DiagnosisAgent.class);

    private final AgentLoop loop;
    private final ReadOnlyToolSource toolSource;
    private final AgentSettings settings;
    private final AgentInputs inputs;
    private final StructuredOutput<DiagnosisOutput> output;
    private final StructuredOutputValidator validator;
    private final String systemPrompt = Prompts.load(PROMPT);

    public DiagnosisAgent(AgentLoop loop, ReadOnlyToolSource toolSource, StructuredOutputValidator validator,
                          AgentSettings settings, ObjectMapper mapper) {
        this.loop = loop;
        this.toolSource = toolSource;
        this.settings = settings;
        this.validator = validator;
        this.inputs = new AgentInputs(mapper);
        this.output = new StructuredOutput<>(DiagnosisOutput.class, mapper, validator);
    }

    public Hypothesis diagnose(Incident incident) {
        return diagnose(incident, null, List.of());
    }

    public Hypothesis diagnose(Incident incident, Triage triage, List<PastIncident> history) {
        StringBuilder user = new StringBuilder("Investigate the root cause of this alert.\n\n").append(inputs.alert(incident));
        if (triage != null) {
            user.append("\n\n").append(inputs.section("triage", triage));
        }
        if (!history.isEmpty()) {
            user.append("\n\nEarlier incidents on this service:\n").append(inputs.section("history", history));
        }
        user.append("\n\n").append(output.format());

        AgentLoop.Result result = loop.run(NAME, systemPrompt, List.of(user.toString()), toolSource.tools(), settings);
        Hypothesis hypothesis = toHypothesis(output.parse(result.text()), result.toolCalls());
        log.info("incident {} diagnosed in {} rounds, {} tool calls, confidence {}",
                incident.id(), result.rounds(), hypothesis.toolCalls().size(), hypothesis.confidence());
        return hypothesis;
    }

    /** Applies schema constraints plus the rule that evidence must cite tools that actually ran. */
    private Hypothesis toHypothesis(DiagnosisOutput out, List<ToolCallRecord> calls) {
        Hypothesis hypothesis = validator.requireValid(new Hypothesis(out.rootCause(), out.confidence(), out.evidence(), calls));
        Set<String> succeeded = calls.stream().filter(ToolCallRecord::succeeded).map(ToolCallRecord::tool)
                .collect(Collectors.toSet());
        if (succeeded.isEmpty()) {
            throw new InvalidAgentOutputException("diagnosis gathered no evidence: no tool call succeeded");
        }
        List<Evidence> evidence = hypothesis.evidence().stream()
                .map(e -> new Evidence(canonicalToolName(e.tool(), succeeded), e.observation(), e.reference()))
                .toList();
        List<String> unbacked = evidence.stream().map(Evidence::tool).filter(t -> !succeeded.contains(t)).distinct().toList();
        if (!unbacked.isEmpty()) {
            throw new InvalidAgentOutputException("evidence cites tools that were not successfully called: " + unbacked);
        }
        return new Hypothesis(hypothesis.rootCause(), hypothesis.confidence(), evidence, hypothesis.toolCalls());
    }

    /**
     * Strips a provider namespace such as OpenAI's {@code functions.} from a cited tool name, but
     * only when the remainder is a tool that actually ran. Anything else is returned unchanged and
     * then rejected, so this relaxes the format and never the rule.
     */
    static String canonicalToolName(String cited, Set<String> succeeded) {
        String name = cited.trim();
        int dot = name.lastIndexOf('.');
        if (!succeeded.contains(name) && dot >= 0 && succeeded.contains(name.substring(dot + 1))) {
            return name.substring(dot + 1);
        }
        return name;
    }
}
