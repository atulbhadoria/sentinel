# Progress

| Slice | Scope | Status |
|---|---|---|
| 0 | Scaffold: building skeleton, SPEC, CLAUDE, PROGRESS, README stub, empty packages, CI | Done ([#1](https://github.com/atulbhadoria/sentinel/pull/1)) |
| 1 | Spine: DiagnosisAgent + stubbed metrics/logs tools -> structured Hypothesis | In review |
| 2 | Intelligence: intake, RAG, memory, four-agent pipeline, orchestrator, MCP servers, approval gate | Not started |
| 3 | Hardening: executor, eval harness, tracing, cost routing, demo loop, adversarial tests | Not started |

## Decisions
- Spring Boot 3.5 + Spring AI 1.1 (mature pairing). A move to Boot 4 / Spring AI 2.0 is a future migration.
- Default LLM provider: OpenAI (`OPENAI_API_KEY`). Swappable by starter + config.
- Alert intake (webhook, adapters, dedup, queue) lands in Slice 2; Slice 1 has a synchronous dev endpoint.

## Slice 1: the spine
Acceptance: app runs, a seeded alert produces a hypothesis, mocked-LLM unit tests pass.

Built:
- Domain records: `Incident`, `CanonicalAlert`, `Severity`, `IncidentStatus`, `Hypothesis`, `Evidence`, `ToolCallRecord`, `AuditEntry`.
- Read-only tools `queryMetrics` and `fetchLogs` over stub telemetry (`src/main/resources/stubs/telemetry.json`), seeded with a checkout latency incident caused by DB connection-pool exhaustion, plus one prompt-injection log line.
- `DiagnosisAgent`: versioned system prompt (`prompts/diagnosis-agent.v1.md`), Sentinel-owned tool loop with hard caps on rounds and tool calls, explicit tool allowlist, JSON-schema structured output, validation, and a rule that evidence must cite tools that actually ran.
- Guardrails: untrusted-data wrapping for alerts and tool output (cannot be closed early), output validation, tool-argument validation, bounded windows and output sizes.
- `DiagnosisRunner` and `POST /api/dev/diagnose`: every step audited (JSON lines on the `sentinel.audit` logger); failures return problem responses with the incident id.
- Tests: 59 deterministic tests with the LLM mocked, including a wired end-to-end test of the seeded alert. One live test (`@Tag("live")`) runs from `.github/workflows/live-llm.yml`.

### Needs the LLM key
- `DiagnosisAgentLiveTest`: runs the real model on the seeded incident. Runs nightly, on demand, or on PRs labelled `run-live`, using the `OPENAI_API_KEY` secret.
- Calling `POST /api/dev/diagnose` for a real diagnosis. Without a key the endpoint returns 503 `llm-unavailable`.

### Live run findings
- First live run (gpt-4.1-mini, temperature 0): key, model and tool loop worked; both tools called successfully. It failed the evidence guardrail because OpenAI cited tools as `functions.queryMetrics`. Fixed by accepting a namespace prefix only when the remainder is a tool that ran, and by naming the exact tool strings in the prompt.

### Known limitations (by design for this slice)
- Telemetry is stubbed; the Prometheus-backed source arrives with the demo loop in Slice 3.
- The audit log is a log stream, not yet a table; persistence arrives with Postgres in Slice 2.
- No retry or repair of malformed model output: it is rejected. Revisit if the eval shows it matters.
- Default model is `gpt-4.1-mini` at temperature 0 (override with `SENTINEL_DIAGNOSIS_MODEL`); the cheap/strong router is Slice 3.
