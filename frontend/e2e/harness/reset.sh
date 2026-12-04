#!/usr/bin/env bash
# implements: [AC58, T24] — zet de eigenaar terug naar "MFA nog niet ingesteld" en verwijdert uitgenodigde gebruikers; voor een volledig schone start: stack.sh up
set -euo pipefail
docker exec -i e2e-pg psql -q -v ON_ERROR_STOP=1 -U voorraad_owner -d voorraad <<'SQL'
UPDATE app_user SET totp_enabled = false, totp_secret_enc = NULL WHERE email = 'eigenaar@e2e.test';
DELETE FROM auth_token;
DELETE FROM app_user WHERE email <> 'eigenaar@e2e.test';
SQL
curl -s -X DELETE http://127.0.0.1:9126/ >/dev/null
rm -rf "$(dirname "$0")/../../build/e2e-state"
