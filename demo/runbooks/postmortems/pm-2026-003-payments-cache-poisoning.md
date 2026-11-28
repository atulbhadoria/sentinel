# Postmortem PM-2026-003: payments served stale card status

## Summary
For 22 minutes the payments service returned stale card verification status for one issuer.
A cache key collision introduced in a config change poisoned entries under `card-status:issuer-77`.

## Resolution
Cleared only the affected key prefix with `clearCache(payments, card-status:issuer-77)`.
A full cache clear was rejected because it would have stampeded the issuer gateway.

## Action items
- Namespace cache keys by config version.
