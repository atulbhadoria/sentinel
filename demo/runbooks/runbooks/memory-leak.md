# Memory leak / heap exhaustion

## Symptoms
- `memory_usage_ratio` climbs steadily over hours; garbage-collection pauses grow.
- Latency degrades gradually, then instances crash with OutOfMemoryError and restart.

## Remediation
- Short term: `restartService` with `instanceLimit` 1 to recycle the worst instances one at a time.
- If capacity is short while instances recycle: `scaleService` by at most 2 extra replicas.
- If the leak started after a deployment: `rollbackDeployment`.
- `openTicket` with a heap dump request for the owning team.

## Verification
Memory usage drops after restart and its growth rate is flat for 30 minutes.
