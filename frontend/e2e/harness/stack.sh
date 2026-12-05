#!/usr/bin/env bash
# implements: [AC58, T24] — E2E-stack lokaal: postgres + S3-mock + nep-Anthropic + SMTP-sink + backend + SPA.  Gebruik: stack.sh up | down
set -euo pipefail
HERE="$(cd "$(dirname "$0")" && pwd)"
ROOT="$(cd "$HERE/../../.." && pwd)"
RUN="${E2E_RUN_DIR:-/tmp/voorraad-e2e}"
PG_IMAGE="${PG_IMAGE:-mirror.gcr.io/library/postgres:17-alpine}"
S3_IMAGE="${S3_IMAGE:-adobe/s3mock:4.7.0}"
# alleen testdata: wachtwoord "Correct-Paard-Batterij-42" als argon2id-hash (zelfde parameters als PasswordConfig)
R1_HASH='$argon2id$v=19$m=19456,t=2,p=1$7V0YK6E3Oz7UbLqnfnBYCw$YFQA3ciZh6z+Qbtk+eLDhZ3SbUFN0NTzJIvAueTHx4o'

down() {
  for f in "$RUN"/*.pid; do [ -f "$f" ] && kill "$(cat "$f")" 2>/dev/null || true; done
  pkill -f "voorraad.*bootRun" 2>/dev/null || true
  pkill -f "nl.voorraad.VoorraadApplicationKt" 2>/dev/null || true
  docker rm -f e2e-pg e2e-s3 >/dev/null 2>&1 || true
  rm -rf "$RUN"
}

up() {
  rm -rf "$ROOT/frontend/build/e2e-state" # verse database = nieuwe MFA-sleutels; oude sleutels uit een vorige run laten inloggen falen
  down; mkdir -p "$RUN"
  docker run -d --name e2e-pg -p 55432:5432 -e POSTGRES_DB=voorraad -e POSTGRES_USER=voorraad_owner -e POSTGRES_PASSWORD=owner-e2e "$PG_IMAGE" >/dev/null
  docker run -d --name e2e-s3 -p 59090:9090 -e COM_ADOBE_TESTING_S3MOCK_STORE_INITIAL_BUCKETS=facturen "$S3_IMAGE" >/dev/null
  until docker exec e2e-pg pg_isready -U voorraad_owner -d voorraad >/dev/null 2>&1; do sleep 1; done
  sleep 2
  docker exec e2e-pg psql -q -U voorraad_owner -d voorraad -c "CREATE ROLE voorraad_app LOGIN PASSWORD 'app-e2e'"
  node "$HERE/mock-anthropic.mjs" >"$RUN/anthropic.log" 2>&1 & echo $! >"$RUN/anthropic.pid"
  node "$HERE/smtp-sink.mjs" >"$RUN/smtp.log" 2>&1 & echo $! >"$RUN/smtp.pid"
  export JAVA_HOME="${E2E_JAVA_HOME:-${JAVA_HOME:?zet JAVA_HOME (JDK 25) of E2E_JAVA_HOME}}"
  export VOORRAAD_DB_URL=jdbc:postgresql://localhost:55432/voorraad VOORRAAD_DB_USER=voorraad_app VOORRAAD_DB_PASSWORD=app-e2e
  export VOORRAAD_DB_OWNER_USER=voorraad_owner VOORRAAD_DB_OWNER_PASSWORD=owner-e2e
  export VOORRAAD_FILES=s3 VOORRAAD_S3_ENDPOINT=http://localhost:59090 VOORRAAD_S3_BUCKET=facturen VOORRAAD_S3_ACCESS_KEY=e2e VOORRAAD_S3_SECRET_KEY=e2e-secret-0123456789
  export VOORRAAD_FILE_ORIGIN=http://localhost:59090 VOORRAAD_BREACHED_PASSWORDS=stub
  export VOORRAAD_EXTRACTION_ADAPTER=claude ANTHROPIC_API_KEY=e2e-geen-echte-sleutel VOORRAAD_EXTRACTION_BASE_URL=http://127.0.0.1:9101
  export VOORRAAD_TOTP_KEY=AAECAwQFBgcICQoLDA0ODxAREhMUFRYXGBkaGxwdHh8=
  export SPRING_MAIL_HOST=127.0.0.1 SPRING_MAIL_PORT=9125
  export SPRING_APPLICATION_JSON='{"voorraad":{"base-url":"http://localhost:4300","mail-from":"voorraad@e2e.test"}}'
  (cd "$ROOT" && nohup ./gradlew -q :backend:bootRun >"$RUN/backend.log" 2>&1 & echo $! >"$RUN/backend.pid")
  until curl -sf http://127.0.0.1:8080/actuator/health/readiness >/dev/null 2>&1; do
    sleep 2
    if ! kill -0 "$(cat "$RUN/backend.pid")" 2>/dev/null; then echo "backend gestopt:"; tail -20 "$RUN/backend.log"; exit 1; fi
  done
  docker exec -i e2e-pg psql -q -v ON_ERROR_STOP=1 -U voorraad_owner -d voorraad <<SQL
INSERT INTO practice(id, name) VALUES ('00000000-0000-7000-8000-000000000001', 'Praktijk E2E');
INSERT INTO app_user(id, practice_id, email, name, role, status, password_hash)
VALUES ('00000000-0000-7000-8000-000000000002', '00000000-0000-7000-8000-000000000001', 'eigenaar@e2e.test', 'Eva Eigenaar', 'R1', 'active', '$R1_HASH');
SQL
  VOORRAAD_FILE_ORIGIN=http://localhost:59090 node "$HERE/static-proxy.mjs" "$ROOT/frontend/dist" >"$RUN/web.log" 2>&1 & echo $! >"$RUN/web.pid"
  echo "stack klaar: http://localhost:4300"
}

"${1:-up}"
