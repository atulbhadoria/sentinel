# Progress

| Slice | Scope | Status |
|---|---|---|
| 0 | Scaffold: building skeleton, SPEC, CLAUDE, PROGRESS, README stub, empty packages, CI | Done ([#1](https://github.com/atulbhadoria/sentinel/pull/1)) |
| 1 | Spine: DiagnosisAgent + stubbed metrics/logs tools -> structured Hypothesis | Done ([#2](https://github.com/atulbhadoria/sentinel/pull/2), fix [#3](https://github.com/atulbhadoria/sentinel/pull/3)) |
| 2 | Intelligence: intake, RAG, memory, four-agent pipeline, orchestrator, MCP servers, approval gate | Done ([#4](https://github.com/atulbhadoria/sentinel/pull/4)) |
| 3 | Hardening: executor, eval harness, tracing, cost routing, demo loop, adversarial tests | In review |

## Decisions
- Spring Boot 3.5 + Spring AI 1.1 (mature pairing). A move to Boot 4 / Spring AI 2.0 is a future migration.
- Default LLM provider: OpenAI (`OPENAI_API_KEY`). Swappable by starter + config.
- Alert intake (webhook, adapters, dedup, queue) landed in Slice 2.
- MCP servers run as separate processes (multi-module build); the action server only acts on signed human approval.
- Orchestrator: hand-rolled state machine with checkpoints in Postgres.
- Embeddings: OpenAI text-embedding-3-small; tests use a deterministic fake.
- Webhook: shared bearer token. Approvers: HTTP Basic users (Slack/SSO later). Approval tokens: signed
  at approval time, 15-minute expiry, single use.
- The full eval (about $0.30 a run) runs only when started: on demand or on `run-evals`. No schedule.

## Slice 3: production hardening
Acceptance: the full demo loop runs end to end (induce fault, real alert, diagnose, plan, approve,
execute, verify resolved), the eval table is generated, all tests pass, README and ARCHITECTURE.md complete.

Built:
- **Executor**: pre-flight (blast-radius budget, token expiry, dry-run of every step through the action
  server), execution in order with single-use tokens, stop at first failure, cross-incident circuit
  breaker, verification (resolved notice or metric under the alert's threshold), compensating plans
  sent back to the approval gate, dry-run-only mode. Every transition audited.
- **Demo loop**: `demo/faulty-service` (real metrics, a bad release that exhausts its DB pool,
  token-protected admin endpoints), Prometheus with the `CheckoutHighLatency` rule, Alertmanager posting
  with the webhook token, the read-only server in live telemetry mode, `scripts/demo.sh`.
- **Security**: webhook bearer token (fails closed), 15-minute single-use approval tokens, target admin token.
- **Cost and routing**: tokens and cost per model call, per incident and agent (V4 `llm_usage`, in the
  incident API, Prometheus counters); agents name a model tier.
- **Tracing**: a Micrometer observation per orchestrator step, with Spring AI's model and tool-call
  observations nested; trace ids in logs; `/actuator/prometheus`.
- **Eval harness**: 9 golden incidents (2 adversarial), scorer, LLM judge with 14 human labels,
  per-case pass rate and variance over 3 runs, regression gates, Markdown results table,
  record/replay so recorded evals run free in CI.
- **Adversarial tests**: `AdversarialIT` (hijacked planner acting out of scope or scaling wildly), plus
  the cases mapped in ARCHITECTURE.md.
- **Docs**: README and ARCHITECTURE.md with the safety model, and failure modes and trade-offs.
- **Tests**: 172 across modules (2 skipped without a key: the live eval and the replay of recordings).

### Verified here (no LLM reachable from this sandbox)
- Real fault, real Prometheus alert, Alertmanager delivery with the token, incident deduplicated.
- Real execution and verification: an approved rollback went through the action server's dry-run and
  token check to the faulty service, p99 dropped from 2.14s to 0.04s, and the incident was verified
  RESOLVED from Prometheus.

### Problems found by running the real stack
- Live-mode wiring: one object backed two bean types; the read-only server could not start.
- Spring AI returns MCP tool results as a JSON array of content blocks (without a type), so agents saw
  escaped text and verification could not read metrics. Unwrapped in the read-only tool source.
- Verification swallowed errors; it now reports why a check failed.
- Runbook ingestion retried embeddings for minutes on the startup thread; now background, 2 retries.
- Pricing keys with dots need bracket notation in YAML; dated model ids match the longest price prefix.
- Planner and critic received tool-call timings, which broke replay; they now get conclusion and evidence only.

### Live demo-loop findings
- First full run with the real model: triage, diagnosis (pool exhaustion from sequential scans), plan
  (rollback + ticket) and critique were all right, but the planner invented the rollback target
  (`v2.13.9`; the real previous version is `v2.13.2`). The target refused it, the executor stopped at
  that first failed step and nothing changed. Cause: the planner had no deployment data once raw tool
  records were removed from its input. It now has the read-only `recentDeployments` tool, and its
  prompt (v2) requires exact versions from it.

### Needs the LLM key
- The full demo loop with the real model: `demo-loop` job in the live-llm workflow (`run-live`).
- The eval and its results table: eval workflow (`run-evals`). Its recordings can be committed to
  `demo/datasets/golden/recordings` so `replayEval` runs on every push.

### Known limitations
- See ARCHITECTURE.md, section 7: single instance, tokens at rest for up to 15 minutes, metric-based
  verification, compensation only for undoable actions, shared database user, configured prices,
  cheap tier not yet on a cheaper model.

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

### Decisions taken after the Slice 2 PR
- Webhook bearer token; HTTP Basic approvers; short-lived single-use approval tokens (done in Slice 3).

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
