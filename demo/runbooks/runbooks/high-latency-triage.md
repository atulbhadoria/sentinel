# High latency: first steps

## Triage
1. Is it one service or many? Many at once points to shared infrastructure (database, network).
2. Is CPU saturated? If yes, consider load; if no, suspect waiting on a dependency (pools, locks,
   downstream calls).
3. Did anything change? Check `recentDeployments` and feature flags.

## Severity guide
- SEV1: customer-facing checkout or payments failing for more than 5% of requests.
- SEV2: customer-facing latency above SLO but requests succeeding.
- SEV3: internal tools or batch jobs degraded.
- SEV4: no customer impact.

## Escalation
Escalate to a human immediately for SEV1, for any suspected data loss, or when no runbook matches.
