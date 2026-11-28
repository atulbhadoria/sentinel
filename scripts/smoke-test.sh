#!/usr/bin/env bash
# Smoke test of the composed stack, with or without an LLM key:
#   all services start, the app reaches the read-only tools over MCP, an Alertmanager alert is
#   recorded, a repeat is deduplicated, and both the webhook and the API require authentication.
# Usage: ./scripts/smoke-test.sh   (expects .env and built jars; see docker-compose.yml)
set -euo pipefail

BASE=${BASE:-http://localhost:8080}
ALERT=demo/datasets/alertmanager-checkout-latency.json
source .env
fail() { echo "SMOKE FAIL: $*" >&2; docker compose ps; docker compose logs --tail=50 sentinel mcp-readonly >&2; exit 1; }

echo "waiting for the app to see its read-only tools over MCP..."
for _ in $(seq 1 90); do
  if curl -sf "$BASE/actuator/health/readOnlyTools" | grep -q '"status":"UP"'; then break; fi
  sleep 2
done
curl -sf "$BASE/actuator/health/readOnlyTools" | grep -q '"status":"UP"' || fail "read-only tools not reachable"

code=$(curl -s -o /dev/null -w '%{http_code}' -X POST "$BASE/webhooks/alert" -H 'Content-Type: application/json' -d @"$ALERT")
[ "$code" = 401 ] || fail "webhook accepted an alert without the token ($code)"

AUTH="Authorization: Bearer $SENTINEL_WEBHOOK_TOKEN"
first=$(curl -sf -X POST "$BASE/webhooks/alert" -H "$AUTH" -H 'Content-Type: application/json' -d @"$ALERT") || fail "webhook rejected the alert"
id=$(echo "$first" | sed -E 's/.*"incidentId":"([^"]+)".*/\1/')
echo "$first" | grep -q '"deduplicated":false' || fail "first alert was not a new incident: $first"

repeat=$(curl -sf -X POST "$BASE/webhooks/alert" -H "$AUTH" -H 'Content-Type: application/json' -d @"$ALERT")
echo "$repeat" | grep -q "\"incidentId\":\"$id\",.*\"deduplicated\":true" || fail "repeat was not deduplicated: $repeat"

code=$(curl -s -o /dev/null -w '%{http_code}' "$BASE/api/incidents/$id")
[ "$code" = 401 ] || fail "incident API answered $code without credentials"

curl -sf -u "oncall:$SENTINEL_APPROVER_PASSWORD" "$BASE/api/incidents/$id" | grep -q "\"id\":\"$id\"" \
  || fail "incident not readable with credentials"

echo "SMOKE OK: incident $id recorded and deduplicated; tools reachable over MCP; API authenticated"
