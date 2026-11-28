# Rolling back a bad deployment

## When to use
Errors or latency started within about 30 minutes after a deployment, and the change summary
plausibly touches the failing path.

## Procedure
1. Identify the deployed version and its `previousVersion` with `recentDeployments`.
2. `rollbackDeployment(service, version)` where `version` is the previous known-good version.
3. Roll back one service at a time. Never roll back services that were not deployed recently.

## Risks
- Database migrations in the bad version may not be backward compatible; check the change summary.
- Rollback restarts every instance of the service; expect a brief capacity dip.

## Verification
The alerting metric returns to its pre-deploy baseline within 10 minutes.
