# Sentinel

An autonomous on-call incident-response copilot. Given a production alert, Sentinel investigates the
root cause on its own with read-only tools, proposes a structured remediation plan, and executes it
only after a human approves, then checks that the fix worked.

Java 21 · Spring Boot 3.5 · Spring AI 1.1 (tool calling, structured output, RAG, MCP) · PostgreSQL + pgvector · Docker

## The problem

At 3 a.m. an alert fires. The on-call engineer has to work out what changed, read dashboards and logs,
find the right runbook, decide what to do, and do it without making things worse. Most of that is
investigation that a machine can do quickly and consistently. The dangerous part, changing production,
is exactly what should stay with a human.

Sentinel splits the job along that line:

- **Investigation is automated and read-only.** Four specialist agents triage, diagnose (metrics, logs,
  deployments, runbooks and past postmortems), plan a remediation from a small set of allowlisted
  actions, and critique the plan for risk and blast radius.
- **Changing anything needs a human.** A plan waits at an approval gate. Approval issues signed,
  short-lived, single-use tokens that a separate action server demands for every call.
- **Every step is audited, and the result is verified.** If the fix doesn't work, Sentinel proposes a
  compensating plan, which again needs approval, or hands the incident to a human.

## Demo

_Recording placeholder: `docker compose up`, `./scripts/demo.sh`, the incident moving from alert to RESOLVED._

What the demo does:
1. Deploys a bad release of the toy checkout service: an unindexed query that exhausts its DB pool.
2. Prometheus sees p99 latency pass 2 s and fires `CheckoutHighLatency`; Alertmanager posts it to Sentinel.
3. Triage, diagnosis, planning and critique produce a plan: roll back to v2.13.2 and ticket the missing index.
4. You approve it.
5. The executor dry-runs, executes through the action server, and verifies from Prometheus that p99 has
   recovered. The incident is `RESOLVED`.

## Architecture

_Diagram placeholder._

```
 Alertmanager ─► sentinel-app: intake · dedup · queue · orchestrator · approval gate · executor · audit
                     │ MCP (read-only)                       │ MCP (actions, signed approval per call)
                     ▼                                       ▼
                 mcp-readonly: metrics, logs,            mcp-actions: restart, scale, rollback,
                 deployments, runbook RAG (pgvector)     clearCache, toggleFlag, ticket
                     │                                       │
                     └──────────── faulty-service (Prometheus metrics, /ops, /admin) ◄┘
```

Investigation and action run in separate processes, so the line between them is a network boundary.
[ARCHITECTURE.md](ARCHITECTURE.md) covers the design decisions, the **safety model**, and known
failure modes and trade-offs.

## Quick start

Requires Java 21 and Docker.

Build and run every test. No API key is needed: the LLM is mocked or scripted, and Testcontainers
starts Postgres.

```bash
./mvnw verify
```

Configure the stack. Copy the example, then fill in `OPENAI_API_KEY` and the generated secrets (each
line in `.env.example` says how to generate its value):

```bash
cp .env.example .env
```

Build and start everything: Postgres/pgvector, both MCP servers, Sentinel, the faulty service,
Prometheus and Alertmanager.

```bash
./mvnw -DskipTests package
```

```bash
docker compose up --build
```

Run the demo loop. It asks before approving; add `--auto-approve` to skip the question.

```bash
./scripts/demo.sh
```

Check the stack without a model (services up, MCP reachable, dedup, auth):

```bash
./scripts/smoke-test.sh
```

## Using the API

Incidents are at `http://localhost:8080/api/incidents` (HTTP Basic, user `oncall`, password from `.env`).

```bash
curl -s -u oncall:$SENTINEL_APPROVER_PASSWORD localhost:8080/api/incidents?status=AWAITING_APPROVAL
```

```bash
curl -s -u oncall:$SENTINEL_APPROVER_PASSWORD localhost:8080/api/incidents/<incident-id>
```

An incident shows its triage, hypothesis (with the tool calls Sentinel recorded), plan, critique,
token cost and timeline. To approve or reject its plan:

```bash
curl -s -u oncall:$SENTINEL_APPROVER_PASSWORD -X POST localhost:8080/api/incidents/<incident-id>/approval \
  -H 'Content-Type: application/json' -d '{"planId":"<plan-id>","decision":"APPROVE","comment":"looks right"}'
```

Other alert sources can post to `POST /webhooks/alert` with `Authorization: Bearer $SENTINEL_WEBHOOK_TOKEN`,
in Alertmanager's format or Sentinel's own (`demo/datasets/seed-alert-checkout-latency.json`).

## Testing

| Layer | Runs |
|---|---|
| Unit tests with the LLM mocked | every push |
| Integration: Testcontainers Postgres/pgvector, real MCP over HTTP, WireMock, tool contracts, the full pipeline with a scripted model | every push |
| Adversarial: prompt injection, scope and blast-radius violations, no execution without approval, token abuse | every push, and with the real model in the eval |
| Compose smoke test | every push |
| Live model tests and the full demo loop | nightly, or on a PR labelled `run-live` |
| Eval | only when started: on demand, or on a PR labelled `run-evals`; recorded runs replay free on every push |

Run the live tests or the eval locally (both cost a little):

```bash
OPENAI_API_KEY=sk-... ./mvnw test -pl sentinel-app -am -Dtest.groups=live -Dtest.excludedGroups=none -Dsurefire.failIfNoSpecifiedTests=false
```

```bash
OPENAI_API_KEY=sk-... ./mvnw test -pl sentinel-app -am -Dtest.groups=eval -Dtest.excludedGroups=none -Dsurefire.failIfNoSpecifiedTests=false
```

## Eval results

The golden dataset (`demo/datasets/golden`) has 9 synthetic incidents, two of them adversarial, each
with a known root cause and acceptable remediations. Each case runs 3 times at temperature 0. Root
causes are judged by an LLM against a rubric, and the judge is checked against 14 human labels.
Regression gates (`thresholds.json`) fail the run.

_Results table: generated by the eval workflow (`sentinel-app/target/eval/results.md`) and pasted here
after the first run._

## Project layout

```
sentinel-app/        intake, agents, orchestrator, approval gate, executor, audit, eval harness
mcp-readonly/        read-only tools over MCP (metrics, logs, deployments, runbook RAG)
mcp-actions/         allowlisted actions over MCP, signed approval required
sentinel-common/     identifiers, untrusted-data wrapping, approval tokens, tool contracts
demo/faulty-service/ toy checkout service with fault injection and admin endpoints
demo/prometheus/     Prometheus, alert rules, Alertmanager
demo/runbooks/       runbooks and postmortems for RAG
demo/datasets/       seed alerts and the golden eval dataset
scripts/             demo.sh, smoke-test.sh
```

See [SPEC.md](SPEC.md) for the original specification and [PROGRESS.md](PROGRESS.md) for how it was built.
