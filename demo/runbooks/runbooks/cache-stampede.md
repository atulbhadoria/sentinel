# Cache stampede or poisoned cache

## Symptoms
- Sudden spike in database read load and latency right after a cache flush or a cache-key change.
- Or: wrong data served consistently for one key family (poisoned entries).

## Remediation
- Poisoned entries: `clearCache(service, cacheKey)` for the specific key prefix only. Never clear
  the whole cache during peak traffic: it causes a stampede.
- Stampede caused by a new code path: `toggleFeatureFlag` to disable it.

## Verification
Cache hit ratio recovers above 90% and database read latency returns to baseline.
