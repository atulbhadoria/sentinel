# Postmortem PM-2025-014: checkout outage from connection pool exhaustion

## Summary
Checkout p99 latency rose to 4s and 9% of orders failed for 38 minutes. The database connection
pool was exhausted by an unindexed query added in release v2.9.0 for an internal export endpoint.

## Timeline
- 14:02 v2.9.0 deployed.
- 14:20 Export job started calling the new endpoint; pool saturated within 2 minutes.
- 14:31 On-call restarted all instances; pool refilled within 4 minutes (no improvement).
- 14:47 Rolled back to v2.8.3; latency recovered within 3 minutes.

## What went well
Rollback was quick once the deploy was identified.

## What went wrong
- Restarting all instances at once removed capacity and did not address the cause.
- Scaling up was considered and would have made it worse: the database was the bottleneck.

## Action items
- Add an index on orders.customer_email (done).
- Prefer rollback over restart when a recent deploy correlates with pool saturation.
