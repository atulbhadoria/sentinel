# Database connection pool exhaustion

## Symptoms
- Request latency (p99) rises sharply and error ratio climbs while CPU and memory stay flat.
- `db_pool_active_connections` sits at `db_pool_max_connections`; `db_pool_pending_requests` grows.
- Logs show `HikariPool-1 - Connection is not available, request timed out after 30000ms` and
  `CannotGetJdbcConnectionException`.

## Likely causes
- A slow query holds connections far longer than usual, often a new query without an index
  (look for "Slow query" warnings and sequential scans).
- A recent deployment introduced the slow query or a connection leak.
- A traffic spike that the pool size cannot absorb (less common when CPU is flat).

## Diagnosis
1. Confirm saturation: compare active connections against the pool maximum.
2. Check `recentDeployments` for a deploy shortly before the symptom started.
3. Search WARN logs for slow queries and note which endpoint issues them.

## Remediation
- If a recent deployment introduced the slow query: `rollbackDeployment` to the previous version.
  This is the preferred fix because it removes the cause.
- If the bad query is behind a feature flag: `toggleFeatureFlag` to turn it off.
- `restartService` with a small `instanceLimit` (1 at a time) only clears stuck connections; it
  does not fix the cause and the pool will fill again.
- Do NOT `scaleService` up: more replicas open more connections and can overload the database.
- Always `openTicket` for the owning team to add the missing index or fix the query.

## Verification
`db_pool_pending_requests` returns to 0 and p99 latency returns below 0.5s within 5 minutes.
