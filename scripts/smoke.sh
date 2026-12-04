#!/usr/bin/env bash
# implements: [AC59, testing.smoke, T25] — smoke tegen een draaiende omgeving: readiness, statics, login (R2 zonder MFA), upload voorbeeld-PDF -> needs_review binnen 120 s
# Gebruik: scripts/smoke.sh [BASE_URL]   Omgeving: SMOKE_EMAIL, SMOKE_PASSWORD (standaard: het lokale seed-account), SMOKE_TIMEOUT (s)
set -euo pipefail
BASE="${1:-http://localhost:8080}"
EMAIL="${SMOKE_EMAIL:-smoke@voorraad.test}"
PASSWORD="${SMOKE_PASSWORD:-Correct-Paard-Batterij-42}"
TIMEOUT="${SMOKE_TIMEOUT:-120}"
HERE="$(cd "$(dirname "$0")" && pwd)"
JAR="$(mktemp)"; PDF="$(mktemp --suffix=.pdf)"
JUNIT="${SMOKE_JUNIT:-}"   # optioneel: schrijf een JUnit-XML (voor de trace, AC59)
START_ALL=$(date +%s); FAILMSG=""
write_junit() {
  [ -n "$JUNIT" ] || return 0
  mkdir -p "$(dirname "$JUNIT")"
  local t=$(( $(date +%s) - START_ALL )) msg
  msg=$(printf '%s' "$FAILMSG" | sed 's/&/\&amp;/g; s/</\&lt;/g; s/"/\&quot;/g')
  {
    echo '<?xml version="1.0" encoding="UTF-8"?>'
    echo "<testsuite name=\"smoke.sh\" tests=\"1\" failures=\"$([ -n "$FAILMSG" ] && echo 1 || echo 0)\" errors=\"0\" time=\"$t\">"
    echo "  <testcase classname=\"scripts.smoke\" name=\"AC59: smoke tegen draaiende omgeving: readiness, SPA, login, upload -> needs_review\" time=\"$t\">"
    [ -n "$FAILMSG" ] && echo "    <failure message=\"$msg\"/>"
    echo '  </testcase>'
    echo '</testsuite>'
  } > "$JUNIT"
}
trap 'rm -f "$JAR" "$PDF"; write_junit' EXIT
fail() { FAILMSG="$*"; echo "SMOKE MISLUKT: $*" >&2; exit 1; }
step() { echo "• $*"; }

step "readiness (max 120 s)"
for i in $(seq 1 60); do
  [ "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/actuator/health/readiness")" = "200" ] && break
  [ "$i" = 60 ] && fail "readiness bleef niet 200"
  sleep 2
done

step "SPA (dashboard-placeholder) geeft 200 met de applicatie"
curl -sf "$BASE/" | grep -q "<app-root" || fail "/ geeft de SPA niet"
[ "$(curl -s -o /dev/null -w '%{http_code}' "$BASE/facturen")" = "200" ] || fail "client-route /facturen geeft geen 200"
curl -sI "$BASE/" | tr -d '\r' | grep -qi '^content-security-policy:' || fail "CSP-header ontbreekt"

xsrf() { awk '$6=="XSRF-TOKEN"{print $7}' "$JAR" | tail -1; }
curl -sf -c "$JAR" -b "$JAR" "$BASE/api/auth/csrf" >/dev/null || fail "csrf ophalen"

step "login als $EMAIL"
code=$(curl -s -o /tmp/smoke-login.json -w '%{http_code}' -c "$JAR" -b "$JAR" -X POST "$BASE/api/auth/login" \
  -H 'Content-Type: application/json' -H "X-XSRF-TOKEN: $(xsrf)" \
  -d "{\"email\":\"$EMAIL\",\"password\":\"$PASSWORD\"}")
[ "$code" = "200" ] || fail "login gaf $code"
grep -q '"mfaRequired":false' /tmp/smoke-login.json || fail "smoke-account moet zonder MFA kunnen (R2)"
curl -sf -c "$JAR" -b "$JAR" "$BASE/api/auth/csrf" >/dev/null

step "upload voorbeeld-PDF"
{ cat "$HERE/fixtures/voorbeeld.pdf"; printf '%% run %s\n' "$(date +%s%N)"; } > "$PDF"   # unieke bytes: dubbele upload wordt geweigerd (sha256)
resp=$(curl -s -w '\n%{http_code}' -c "$JAR" -b "$JAR" -X POST "$BASE/api/invoices" -H "X-XSRF-TOKEN: $(xsrf)" -F "file=@$PDF;type=application/pdf;filename=smoke.pdf")
[ "$(echo "$resp" | tail -1)" = "202" ] || fail "upload gaf $(echo "$resp" | tail -1): $(echo "$resp" | head -1)"
id=$(echo "$resp" | head -1 | sed -n 's/.*"id":"\([^"]*\)".*/\1/p')
[ -n "$id" ] || fail "geen factuur-id in het antwoord"

step "factuur $id wordt gelezen (max ${TIMEOUT} s)"
start=$(date +%s)
while :; do
  body=$(curl -sf -c "$JAR" -b "$JAR" "$BASE/api/invoices/$id") || fail "factuur ophalen"
  status=$(echo "$body" | sed -n 's/.*"status":"\([a-z_]*\)".*/\1/p' | head -1)
  case "$status" in
    needs_review) echo "  needs_review na $(( $(date +%s) - start )) s"; break ;;
    extraction_failed) fail "extractie mislukt: $body" ;;
  esac
  [ $(( $(date +%s) - start )) -ge "$TIMEOUT" ] && fail "geen needs_review binnen ${TIMEOUT} s (status: $status)"
  sleep 2
done
echo "SMOKE OK"
