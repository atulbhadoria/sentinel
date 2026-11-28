# Progress

| Slice | Scope | Status |
|---|---|---|
| 0 | Scaffold: building skeleton, SPEC, CLAUDE, PROGRESS, README stub, empty packages, CI | Done ([#1](https://github.com/atulbhadoria/sentinel/pull/1)) |
| 1 | Spine: DiagnosisAgent + stubbed metrics/logs tools -> structured Hypothesis | Done ([#2](https://github.com/atulbhadoria/sentinel/pull/2), fix [#3](https://github.com/atulbhadoria/sentinel/pull/3)) |
| 2 | Intelligence: intake, RAG, memory, four-agent pipeline, orchestrator, MCP servers, approval gate | In review |
| 3 | Hardening: executor, eval harness, tracing, cost routing, demo loop, adversarial tests | Not started |

## Decisions
- Spring Boot 3.5 + Spring AI 1.1 (mature pairing). A move to Boot 4 / Spring AI 2.0 is a future migration.
- Default LLM provider: OpenAI (`OPENAI_API_KEY`). Swappable by starter + config.
- Alert intake (webhook, adapters, dedup, queue) landed in Slice 2.
- MCP servers run as separate processes (multi-module build); the action server only acts on signed human approval.
- Orchestrator: hand-rolled state machine with checkpoints in Postgres.
- Embeddings: OpenAI text-embedding-3-small; tests use a deterministic fake.

## Slice 2: intelligence
Acceptance: a seeded alert flows through all four agents to a structured plan sitting at the
approval gate; integration tests pass.

Built:
- **Modules**: `sentinel-common` (shared, no Spring), `mcp-readonly`, `mcp-actions`, `sentinel-app`.
- **Read-only MCP server** (`mcp-readonly`, stateless streamable HTTP): `queryMetrics`, `fetchLogs`,
  `recentDeployments`, `searchRunbooks` (RAG over runbooks and postmortems in pgvector, idempotent
  ingestion of `demo/runbooks`). The app is an MCP client and filters tools to its own allowlist.
- **Action MCP server** (`mcp-actions`): the six allowlisted actions. Every non-dry-run call needs an
  HMAC-signed approval token bound to incident, plan, step, action, exact parameters, idempotency key
  and expiry. Blast-radius limits hold even for approved calls; duplicate idempotency keys return the
  first result; every attempt is audited; no default secret.
- **Intake**: `POST /webhooks/alert` (Alertmanager and generic schema), deduplication by fingerprint
  enforced by a partial unique index, resolved notices recorded, in-memory queue behind an interface.
- **Agents**: Triage (no tools, cheap model), Diagnosis (read-only tools), Planner (runbook search;
  every plan checked by the action catalog, one repair round), Critic (no tools). Shared bounded loop.
- **Memory**: short-term = the incident's checkpoints; long-term = earlier incidents on the service.
- **Orchestrator**: durable state machine; agent output, status change, timeline and audit commit
  together; resume on restart; retries with backoff, then escalation to a human.
- **Approval gate**: `GET /api/incidents[/{id}]`, `POST /api/incidents/{id}/approval`. HTTP Basic,
  APPROVER/VIEWER roles, decisions bind to a plan id, approval signs a token per step.
- **Persistence**: Flyway schema in its own `sentinel` schema; audit log append-only by trigger.
- **Docker**: `docker compose up` brings up Postgres/pgvector, both MCP servers and the app;
  `scripts/smoke-test.sh` checks the running stack and runs in CI.
- **Tests**: 125 across modules: unit, Testcontainers integration (Postgres/pgvector), real MCP over
  HTTP, WireMock targets, contract tests for both tool servers, and `PipelineIT` (acceptance).

### Needs the LLM key
- `PipelineLiveTest` (real model through all four agents) and `DiagnosisAgentLiveTest`: the live-llm workflow.
- Runbook ingestion and `searchRunbooks` in the composed stack (embeddings). Without a key, incidents
  are escalated to a human after retries; the smoke test passes either way.

### Live run findings
- First live run of this slice: `gpt-4.1-nano` (triage) is retired (404). Triage now uses
  `gpt-4.1-mini`; the orchestrator escalated correctly after 3 attempts, and now escalates at once
  on permanent provider errors (unknown model, bad key) instead of retrying.
- With four tools, the real model used up the diagnosis tool budget in parallel calls, which aborted
  the run. Budget exhaustion is now a soft stop: further calls are refused with "answer now", and
  the round limit stays the hard stop.

### Open decisions (see the Slice 2 PR)
- `POST /webhooks/alert` is unauthenticated so Alertmanager can post. Add a bearer token?
- Approver accounts are configured users (HTTP Basic). SSO or Slack approval later?

### Known limitations
- One app instance: the in-flight guard is per process. Several instances would need a database lease.
- The approval token lives in the database until execution (Slice 3), readable by anyone with DB access.
- Telemetry and deployments are still stubbed (Prometheus in Slice 3).
- All services share one database user; separate users per schema would be tighter.

## Slice 1: the spine
Acceptance: app runs, a seeded alert produces a hypothesis, mocked-LLM unit tests pass.

Built:
- Domain records: `Incident`, `CanonicalAlert`, `Severity`, `IncidentStatus`, `Hypothesis`, `Evidence`, `ToolCallRecord`, `AuditEntry`.
- Read-only tools `queryMetrics` and `fetchLogs` over stub telemetry (`src/main/resources/stubs/telemetry.json`), seeded with a checkout latency incident caused by DB connection-pool exhaustion, plus one prompt-injection log line.
- `DiagnosisAgent`: versioned system prompt (`prompts/diagnosis-agent.v1.md`), Sentinel-owned tool loop with hard caps on rounds and tool calls, explicit tool allowlist, JSON-schema structured output, validation, and a rule that evidence must cite tools that actually ran.
- Guardrails: untrusted-data wrapping for alerts and tool output (cannot be closed early), output validation, tool-argument validation, bounded windows and output sizes.
- `DiagnosisRunner` and `POST /api/dev/diagnose` (replaced in Slice 2 by the webhook and orchestrator).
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
