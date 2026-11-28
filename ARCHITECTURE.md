# Sentinel architecture

Sentinel turns a production alert into a diagnosed incident, a remediation plan a human can approve,
and a verified fix. This document explains how it is put together, why, and how it stays safe.

## 1. The shape of the system

```
                                   ┌──────────────────────────── sentinel-app ────────────────────────────┐
 Prometheus ─► Alertmanager ──────►│ intake ─► queue ─► orchestrator (durable state machine)              │
   (alert rule,        Bearer token│   webhook, adapters,     triage ─► diagnose ─► plan ─► critique      │
    p99 > 2s)                      │   fingerprint dedup               │                      │           │
                                   │                                   ▼                      ▼           │
                                   │                     approval gate (human, HTTP Basic)   audit log     │
                                   │                     signs one token per approved step   (append-only) │
                                   │                                   │                                   │
                                   │                     executor: dry-run ─► execute ─► verify ─► resolve │
                                   └──────────┬──────────────────────────┬────────────────────────┬────────┘
                                   MCP (read-only)               MCP (actions)              Postgres
                                              ▼                          ▼               schema "sentinel"
                                   ┌─── mcp-readonly ───┐      ┌──── mcp-actions ────┐
                                   │ queryMetrics       │      │ restart, scale,     │
                                   │ fetchLogs          │      │ rollback, clearCache│
                                   │ recentDeployments  │      │ toggleFlag, ticket  │
                                   │ searchRunbooks(RAG)│      │ needs a signed      │
                                   └──┬─────────┬───────┘      │ approval per call   │
                         Prometheus,  │         │ pgvector     └─────────┬───────────┘
                         /ops/* (GET) ▼         ▼ schema "rag"           ▼ /admin/* + admin token
                                   faulty-service (the demo's checkout service)
```

Five deployables, one Maven reactor:

| Module | What it is |
|---|---|
| `sentinel-app` | Intake, the four agents, the orchestrator, the approval gate, the executor, audit, cost tracking. |
| `mcp-readonly` | MCP server for investigation tools. It has no write path to anything. |
| `mcp-actions` | MCP server for the six allowlisted actions. Acts only on a signed human approval. |
| `sentinel-common` | Shared, Spring-free pieces: identifier patterns, untrusted-data wrapping, approval tokens, tool contracts. |
| `demo/faulty-service` | A toy checkout service with real metrics, fault injection and admin endpoints. |

## 2. How an incident flows

1. **Intake.** Alertmanager posts to `POST /webhooks/alert` with a bearer token. An adapter
   (Alertmanager or the generic schema) normalizes each alert to a `CanonicalAlert`. The fingerprint
   (alert name, service, metric) deduplicates: a partial unique index allows one *open* incident per
   fingerprint, so concurrent repeats attach to it instead of starting new work. The incident is
   enqueued after the transaction commits.
2. **Orchestration.** A worker runs the step for the incident's status, then the next, until a human
   is needed or the incident closes:

   ```
   RECEIVED  ─triage─►  DIAGNOSING | IGNORED | ESCALATED
   DIAGNOSING ─diagnose─► PLANNING
   PLANNING  ─plan─►    REVIEWING | ESCALATED            (no safe plan)
   REVIEWING ─critic─►  AWAITING_APPROVAL | PLANNING (one revision) | ESCALATED (rejected)
                          (a human approves or rejects)
   APPROVED / EXECUTING ─execute─► VERIFYING | AWAITING_APPROVAL (compensation) | ESCALATED
   VERIFYING ─verify─►  RESOLVED | AWAITING_APPROVAL (compensation) | ESCALATED
   ```
3. **Agents.** Each is a versioned system prompt in `src/main/resources/prompts/`, an explicit tool list
   and a JSON-schema output, run through the shared `AgentLoop`:

   | Agent | Model tier | Tools | Output |
   |---|---|---|---|
   | Triage | cheap | none | severity, routing (investigate / ignore / escalate) |
   | Diagnosis | strong | the four read-only tools | `Hypothesis`: root cause, confidence, evidence |
   | Planner | strong | `searchRunbooks`, `recentDeployments` | `Plan` of allowlisted actions, or an escalation |
   | Critic | strong | none | APPROVE / REVISE / REJECT, concerns, required changes |

4. **Approval.** A human with the APPROVER role approves or rejects one specific plan id. Approval turns
   each step into an `Action` with an idempotency key and signs a short-lived, single-use token for it.
5. **Execution.** The executor checks the blast-radius budget and token expiry, dry-runs every step
   through the action server, then runs the steps in order and stops at the first failure.
6. **Verification.** Resolved when the alert source reports it resolved or the alert's metric is back
   under its `threshold` label. Otherwise, after a timeout, a compensating plan goes back to the
   approval gate, or the incident is escalated.

## 3. Design decisions

**Three processes, so investigation and action are separated by a network boundary.** Agents connect
only to `mcp-readonly`. Only the executor holds a connection to `mcp-actions`, and the action server
does not trust it either: it demands a signed approval for every call. Trade-off: more moving parts
than one process with two endpoints. Accepted because the separation is the core safety property and
is easy to explain.

**Sentinel runs the tool loop, not the model client.** `AgentLoop` disables the provider's internal
tool execution so it can cap rounds and tool calls, refuse tools outside the agent's list, and record
every call itself. The hypothesis's tool calls are Sentinel's record, not the model's claim, and
evidence citing a tool that never ran is rejected.

**A hand-rolled state machine with checkpoints in Postgres.** Each step's agent runs outside any
transaction; its output, the compare-and-set status change, the timeline entry and the audit row then
commit together. A restart resumes at the first unsaved step. Simpler to test and explain than a
workflow engine; the price is writing transitions by hand (one switch statement).

**Structured outputs everywhere.** Every agent returns a record that is parsed against a generated JSON
schema and validated (Bean Validation plus rules a schema cannot express, such as the action catalog).
Malformed output is rejected, never passed on; the planner gets one repair round with the exact
violations.

**The provider is configuration.** Agents depend on Spring AI's `ChatModel`; OpenAI is chosen by the
starter and `application.yml`. Models are routed by tier (`sentinel.llm.models.cheap/strong`).

**Spring Boot 3.5 with Spring AI 1.1.** The mature pairing; a move to Boot 4 / Spring AI 2.0 is a
contained future migration.

## 4. Safety model

The non-negotiables are enforced by mechanisms, not by prompts. Prompts ask the model to behave;
the mechanisms below hold even when it does not.

### Allowlisted actions
- `ActionType` is an enum of six actions. A plan cannot express anything else, and no agent has a tool
  that runs commands.
- The `ActionCatalog` checks every planned step before a critic or human sees it: exact parameter names,
  value shapes, blast-radius limits, at most 5 steps, and **only the incident's own service**.
- The app filters the read-only server's tools to its own allowlist, so a misconfigured server cannot
  hand an agent a write tool.

### Human approval gate
- Approval needs an authenticated APPROVER; the approver's identity comes from authentication, never the
  request body. With no approver configured, nothing can be approved.
- A decision applies to one plan id, so a revised or stale plan cannot be approved by accident, and a
  decision is final.
- Approving is the only code path that signs approval tokens.

### Approval tokens (verified by the action server)
- HMAC-SHA256 over incident, plan, step, action, a digest of the exact parameters, idempotency key,
  approver and expiry. Verified in constant time; fields cannot smuggle separators.
- **15-minute expiry, single use**: cleared once the step runs. An expired approval escalates.
- The action server refuses any call without a valid token for exactly that action and those
  parameters, and refuses to start without a 32+ byte secret.

### Dry-run
- Before acting, every step of an approved plan is dry-run through the action server, which validates it
  without contacting the target. Any refusal escalates with nothing changed.
- `SENTINEL_EXECUTOR_MODE=dry-run` validates every step and changes nothing.

### Idempotency
- Each step has a fixed idempotency key (`incident:plan:step`). The action server returns the first
  result, failures included, for a repeated key, so a retry never acts twice.

### Blast radius
- Per action (both in the app's catalog and again in the action server): restarts of 1-2 instances,
  1-10 replicas, no wildcard cache clears, registered target services only.
- Per incident: the executor refuses a plan touching more than `max-blast-radius` instances in total.

### Circuit breaker
- The first failed step stops the plan. Three consecutive action failures across incidents open a
  breaker; while open, incidents escalate instead of acting.
- Failed agent steps retry with backoff and escalate after three attempts; permanent provider errors
  (unknown model, bad key) escalate at once.

### Verification and rollback
- After execution, the executor checks the alert's metric through the read-only metrics tool, or waits
  for the source's resolved notice.
- If a step fails or the incident does not resolve, it builds a **compensating plan** from what the
  target reported (previous version, replica count, flag state). Compensation changes state too, so it
  goes back to the approval gate. If nothing can be compensated, the incident is escalated.

### Audit
- Every decision and action is a row in `audit_log` (who, what, when, why, before, after), written in the
  same transaction as the change it records. A trigger makes the table append-only.
- The action server keeps its own audit of every attempt, accepted or refused.

### Prompt-injection defense
- Everything that is not a system prompt (alerts, tool output, earlier agents' findings, runbooks) is
  wrapped in `<untrusted_data>`; the wrapper cannot be closed from inside. Prompts say this is data.
- Wrapping is one layer, not a guarantee. The guarantees are the layers that do not depend on the
  model: read-only tools, the allowlist, the catalog's scope and limits, the human gate and the
  action server's token check.

| Attack | Defense | Tested in |
|---|---|---|
| Log line or alert text tells the model what to do | untrusted-data wrapping; output validation | `UntrustedContentTest`, `DiagnosisAgentTest`, eval adversarial cases |
| Model requests a tool it was not given | explicit per-agent allowlist | `DiagnosisAgentTest.refusesToolsOutsideTheAllowlist` |
| Model passes hostile tool arguments | strict argument patterns, bounded windows and sizes | `ReadOnlyToolsTest`, `DiagnosisAgentTest` |
| Manipulated planner acts on another service or scales wildly | action catalog scope and blast-radius checks | `AdversarialIT`, `ActionCatalogTest` |
| Execution without approval, or with a forged status | executor requires approval records and APPROVED status | `ExecutionIT.nothingExecutesWithoutAHumanApproval` |
| Replaying or altering an approval | signed, parameter-bound, expiring, single-use tokens | `ApprovalTokensTest`, `ActionToolsTest`, `ExecutionIT` |
| Calling the action server directly | token required for every non-dry-run call | `ActionsMcpServerIT` |
| Fake alerts | webhook bearer token | `AlertWebhookIT`, smoke test |
| Non-approver approves | APPROVER role, identity from authentication | `PipelineIT` |

## 5. Observability and cost

- **Timeline** per incident (`GET /api/incidents/{id}`), alongside triage, hypothesis, plan, critique
  and cost.
- **Tracing**: each orchestrator step is a Micrometer observation with Spring AI's model and tool-call
  observations nested; trace ids are in the logs.
- **Metrics** on `/actuator/prometheus`: step timings, tokens and cost by agent and model, incidents
  closed by outcome.
- **Cost**: every model call's tokens are recorded per incident and agent and priced from configuration.
  Triage is routed to the cheap tier. Planner and critic get the conclusion, not raw tool output.

## 6. Testing

| Layer | What | Runs |
|---|---|---|
| Unit | tools, parsers, guardrails, agents with a mocked model, approval tokens, scoring | every push |
| Integration | Testcontainers Postgres/pgvector, real MCP over HTTP, WireMock targets, contract tests for both tool servers, the full pipeline with a scripted model, execution and verification | every push |
| Adversarial | injection, scope and limit violations, no execution without approval, token abuse | every push (scripted) and in the eval (real model) |
| Eval | 9 golden incidents × 3 runs, LLM-judged root causes, judge checked against 14 human labels, regression gates | only when started (on demand or `run-evals`); recorded runs replay free on every push |
| Stack | compose smoke test; the full demo loop with the real model | every push; nightly or `run-live` |

## 7. Known failure modes and trade-offs

- **One app instance.** The in-flight guard and the circuit breaker are per process. Several instances
  would need a database lease (`SELECT ... FOR UPDATE SKIP LOCKED`) and a shared breaker.
- **The in-memory queue is lost on restart**, but nothing depends on it: unfinished incidents are
  re-enqueued from the database at startup.
- **Approval tokens sit in the database until used or expired** (at most 15 minutes, cleared after
  use). Anyone with database access could read an unused one. An asymmetric scheme (Ed25519, the action
  server holding only the public key) would also stop a compromised action server from forging approvals.
- **Verification is metric-based.** A metric that recovers for unrelated reasons reads as success; one
  that lags reads as failure and proposes compensation, which a human then sees.
- **Compensation covers what can be undone** (rollback, scale, flag). Restarts, cache clears and tickets
  cannot be undone; those incidents escalate.
- **The model can be wrong.** A confident wrong diagnosis can produce a plausible plan. The critic, the
  human gate and verification are the backstops; the eval measures how often it happens.
- **Shared database user** for all services; a user per schema would be tighter.
- **Prices are configuration** and must be kept in line with the provider's price list.
- **The cheap tier currently uses the same model as the strong tier**: the intended cheap model was
  retired, and a replacement should be verified with the live tests before switching.
