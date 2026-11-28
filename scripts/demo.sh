#!/usr/bin/env bash
# The full demo loop against the running stack (docker compose up):
#   1. break the checkout service (deploy the bad release)
#   2. wait for Prometheus to fire a real alert and Alertmanager to deliver it to Sentinel
#   3. watch triage, diagnosis, planning and critique
#   4. approve the plan (asks you, or --auto-approve)
#   5. watch execution and verification until the incident is RESOLVED
# Needs OPENAI_API_KEY in .env for the agents. Exits non-zero if the loop does not resolve.
set -euo pipefail

BASE=${BASE:-http://localhost:8080}
TARGET=${TARGET:-http://localhost:9090}
AUTO_APPROVE=false
[ "${1:-}" = "--auto-approve" ] && AUTO_APPROVE=true
source .env
AUTH="oncall:$SENTINEL_APPROVER_PASSWORD"

api() { curl -sf -u "$AUTH" "$BASE$1"; }
field() { python3 -c "import sys,json; d=json.load(sys.stdin); print(eval('d'+sys.argv[1]))" "$1"; }
timeline() {
  api "/api/incidents/$1" | python3 -c '
import sys, json
for e in json.load(sys.stdin)["timeline"]:
    print("  " + e["at"][11:19] + "  " + e["step"].ljust(22) + " " + e["detail"][:110])'
}
wait_status() {  # id, wanted (regex), timeout seconds
  local deadline=$((SECONDS + $3)) s
  while [ $SECONDS -lt $deadline ]; do
    s=$(api "/api/incidents/$1" | field '["status"]')
    if [[ "$s" =~ $2 ]]; then echo "$s"; return 0; fi
    sleep 3
  done
  echo "timed out in status $s" >&2; return 1
}

echo "0. Waiting for the stack (checkout service, Sentinel, read-only tools over MCP)..."
ready=false
for _ in $(seq 1 120); do
  if curl -sf "$TARGET/ops/state" >/dev/null && curl -sf "$BASE/actuator/health/readOnlyTools" | grep -q '"status":"UP"'; then
    ready=true; break
  fi
  sleep 2
done
[ "$ready" = true ] || { echo "the stack did not become ready"; exit 1; }

started=$(date -u +%Y-%m-%dT%H:%M:%S)
echo "1. Breaking checkout: deploying release v2.14.0 (unindexed email search)"
curl -sf -X POST "$TARGET/fault/bad-release" >/dev/null

echo "2. Waiting for Prometheus to fire CheckoutHighLatency and Alertmanager to deliver it..."
id=""
for _ in $(seq 1 80); do
  # Only an incident opened after the fault: earlier ones (smoke tests, past demos) do not count.
  id=$(api "/api/incidents?limit=5" | python3 -c '
import sys, json
for d in json.load(sys.stdin):
    if d["alertName"] == "CheckoutHighLatency" and d["createdAt"][:19] >= sys.argv[1]:
        print(d["id"]); break' "$started")
  [ -n "$id" ] && break
  sleep 3
done
[ -n "$id" ] || { echo "no alert arrived"; exit 1; }
echo "   incident $id"

echo "3. Investigating (triage, diagnosis, planning, critique)..."
s=$(wait_status "$id" '^(AWAITING_APPROVAL|ESCALATED|IGNORED)$' 300)
timeline "$id"
[ "$s" = AWAITING_APPROVAL ] || { echo "incident ended in $s"; exit 1; }

incident=$(api "/api/incidents/$id")
echo
echo "Root cause: $(echo "$incident" | field '["hypothesis"]["rootCause"]')"
echo "Plan:       $(echo "$incident" | field '["plan"]["summary"]')"
echo "$incident" | python3 -c '
import sys, json
for i, s in enumerate(json.load(sys.stdin)["plan"]["steps"]):
    print("  " + str(i) + ". " + s["action"] + " " + json.dumps(s["parameters"]) + "  (" + s["risk"] + ")")'
echo "Critic:     $(echo "$incident" | field '["critique"]["verdict"]') - $(echo "$incident" | field '["critique"]["summary"]')"

plan_id=$(echo "$incident" | field '["plan"]["id"]')
if [ "$AUTO_APPROVE" != true ]; then
  read -r -p "4. Approve this plan? [y/N] " answer
  [ "$answer" = y ] || { echo "Not approved; nothing will change."; exit 0; }
fi
echo "4. Approving plan $plan_id"
curl -sf -u "$AUTH" -X POST "$BASE/api/incidents/$id/approval" -H 'Content-Type: application/json' \
  -d "{\"planId\":\"$plan_id\",\"decision\":\"APPROVE\",\"comment\":\"demo\"}" >/dev/null

echo "5. Executing and verifying..."
s=$(wait_status "$id" '^(RESOLVED|ESCALATED|AWAITING_APPROVAL)$' 480)
timeline "$id"
echo "Target state: $(curl -sf "$TARGET/ops/state")"
[ "$s" = RESOLVED ] || { echo "incident ended in $s"; exit 1; }
echo "DEMO OK: incident $id resolved"
