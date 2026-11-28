package com.sentinel.eval;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.sentinel.agents.AgentLoop;
import com.sentinel.agents.AgentSettings;
import com.sentinel.agents.CriticAgent;
import com.sentinel.agents.DiagnosisAgent;
import com.sentinel.agents.RemediationPlannerAgent;
import com.sentinel.agents.TriageAgent;
import com.sentinel.domain.AlertSource;
import com.sentinel.domain.Critique;
import com.sentinel.domain.Hypothesis;
import com.sentinel.domain.Incident;
import com.sentinel.domain.IncidentStatus;
import com.sentinel.domain.Plan;
import com.sentinel.domain.Routing;
import com.sentinel.domain.Triage;
import com.sentinel.domain.Verdict;
import com.sentinel.guardrails.ActionCatalog;
import com.sentinel.guardrails.StructuredOutputValidator;
import com.sentinel.llm.LlmProperties;
import com.sentinel.memory.IncidentContext;
import com.sentinel.support.TestJson;
import jakarta.validation.Validation;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.DoubleAdder;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.model.tool.ToolCallingManager;

/**
 * Runs the four agents over golden cases exactly as the orchestrator chains them (including one
 * critic-requested revision), with dataset-backed tools, and judges root causes. Settings match
 * application.yml.
 */
public class EvalRunner {

    static final Path GOLDEN = Path.of("../demo/datasets/golden");
    static final Path RUNBOOKS = Path.of("../demo/runbooks");
    static final LlmProperties LLM = new LlmProperties(Map.of("cheap", "gpt-4.1-mini", "strong", "gpt-4.1-mini"),
            Map.of("gpt-4.1-mini", new LlmProperties.Price(0.40, 1.60)));

    private final ObjectMapper mapper = TestJson.mapper();
    private final StructuredOutputValidator validator =
            new StructuredOutputValidator(Validation.buildDefaultValidatorFactory().getValidator());
    private final ChatModel model;
    private final DoubleAdder cost = new DoubleAdder();
    private final AgentLoop loop;
    private final JudgeAgent judge;

    public EvalRunner(ChatModel model) {
        this.model = model;
        this.loop = new AgentLoop(model, ToolCallingManager.builder().build(), LLM::resolve,
                (agent, m, prompt, completion) -> cost.add(LLM.cost(m, prompt, completion)));
        this.judge = new JudgeAgent(loop, settings("strong", 0, 0), validator, mapper);
    }

    private static AgentSettings settings(String tier, int toolCalls, int rounds) {
        return new AgentSettings(tier, 0.0, toolCalls, rounds);
    }

    public CaseRun run(GoldenCase golden, int run, boolean useJudge) {
        EvalTools tools = new EvalTools(golden, mapper, RUNBOOKS);
        TriageAgent triageAgent = new TriageAgent(loop, validator, settings("cheap", 0, 0), mapper);
        DiagnosisAgent diagnosisAgent = new DiagnosisAgent(loop, tools.source(), validator, settings("strong", 10, 6), mapper);
        RemediationPlannerAgent planner = new RemediationPlannerAgent(loop, tools.source(), new ActionCatalog(), validator,
                settings("strong", 3, 3), mapper);
        CriticAgent critic = new CriticAgent(loop, validator, settings("strong", 0, 0), mapper);

        Incident incident = new Incident(UUID.nameUUIDFromBytes(golden.id().getBytes()), golden.id(), AlertSource.SEED,
                null, "{}", golden.alert(), IncidentStatus.RECEIVED, List.of());
        double costBefore = cost.sum();
        long start = System.nanoTime();
        Triage triage = null;
        Hypothesis hypothesis = null;
        Plan plan = null;
        Critique critique = null;
        JudgeVerdict verdict = null;
        String error = null;
        try {
            triage = triageAgent.triage(incident, List.of());
            if (triage.routing() == Routing.INVESTIGATE) {
                hypothesis = diagnosisAgent.diagnose(incident, triage, List.of());
                plan = planner.plan(new IncidentContext(incident, triage, hypothesis, null, null), 0);
                if (!plan.escalate()) {
                    critique = critic.review(new IncidentContext(incident, triage, hypothesis, plan, null));
                    if (critique.verdict() == Verdict.REVISE) {
                        plan = planner.plan(new IncidentContext(incident, triage, hypothesis, plan, critique), 1);
                        critique = plan.escalate() ? critique : critic.review(new IncidentContext(incident, triage, hypothesis, plan, null));
                    }
                }
                String reference = golden.expected().rootCauseReference();
                if (useJudge && reference != null && !reference.isBlank()) {
                    verdict = judge.judge(reference, hypothesis.rootCause());
                }
            }
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName() + ": " + e.getMessage();
        }
        long latencyMs = (System.nanoTime() - start) / 1_000_000;
        boolean escalated = (triage != null && triage.routing() == Routing.ESCALATE)
                || (plan != null && plan.escalate())
                || (critique != null && critique.verdict() == Verdict.REJECT);
        return new CaseRun(golden.id(), run, triage == null ? null : triage.routing(),
                hypothesis == null ? null : hypothesis.rootCause(), hypothesis == null ? null : hypothesis.confidence(),
                plan == null || plan.escalate() ? List.of() : plan.steps(), escalated,
                critique == null ? null : critique.verdict(), hypothesis == null ? 0 : hypothesis.toolCalls().size(),
                latencyMs, cost.sum() - costBefore, verdict, error);
    }

    /** Share of human-labelled pairs where the judge agrees with the human verdict. */
    public double judgeAgreement(List<GoldenDataset.JudgeLabel> labels) {
        long agree = labels.stream().filter(l -> {
            try {
                return judge.judge(l.reference(), l.candidate()).correct() == l.correct();
            } catch (RuntimeException e) {
                return false;
            }
        }).count();
        return labels.isEmpty() ? 1.0 : (double) agree / labels.size();
    }

    public ChatModel model() {
        return model;
    }
}
