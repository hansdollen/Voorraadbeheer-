# Voorraad- en notificatiesysteem voor de mondzorgpraktijk

Factuur uploaden → AI leest de regels → controleren → boeken → voorraad en (straks) bestelmeldingen.
Spec en bouwplan: `spec/spec.yaml`, `docs/sdd/` (deviations, trace, metrics). Gebouwd met de sdd-pipeline.

## Lokaal draaien

Vereist: Docker met Compose, JDK 25, Node 22.

```bash
# alleen afhankelijkheden (postgres, S3-mock, nep-AI, mail-sink) voor ./gradlew :backend:bootRun en npm start
docker compose --profile dev up -d

# alles in containers (bouwt het image: Angular + Spring Boot, non-root)
docker compose --profile app up -d --build
docker compose exec -T postgres psql -U voorraad_owner -d voorraad < deploy/seed-smoke.sql   # smoke-account (R2)
scripts/smoke.sh http://localhost:8080
```

Het image komt uit `Dockerfile` (multi-stage; basisimages op digest). Achter een proxy zonder netwerk in de build:
bouw eerst `./gradlew :backend:bootJar` (na `npm run build` in `frontend/`) en gebruik `JAR_SOURCE=prebuilt`.
`REGISTRY=mirror.gcr.io/library` laat de basisimages via een mirror lopen.

## Tests

| Wat | Commando |
|---|---|
| Backend (Testcontainers PostgreSQL) | `./gradlew :backend:test` |
| Frontend | `cd frontend && npm test` |
| OpenAPI-client actueel? | `cd frontend && npm run api:check` (bijwerken: `./gradlew :backend:test -Dvoorraad.openapi.update=true`, dan `npm run api:gen`) |
| E2E (Playwright, echte stack) | `JAVA_HOME=<jdk25> bash frontend/e2e/harness/stack.sh up`, dan `cd frontend && npm run e2e` |
| Smoke tegen een draaiende omgeving | `scripts/smoke.sh <url>` |
| Traceability | `python3 tools/trace_build.py <junit-map>` en `python3 tools/trace_check.py --batch B1` |

De E2E-stack start een verse database; draai hem voor elke volledige E2E-run opnieuw (audit en gebruikers zijn append-only).

## Geheimen

Niets uit `.env` of de secret manager staat in git. De wachtwoorden in `compose.yaml` en `frontend/e2e/` zijn alleen voor lokaal gebruik.
`gitleaks` blokkeert elke melding (zie `.gitleaks.toml` voor de twee gecontroleerde uitzonderingen).

## CI

`.github/workflows/ci.yml`: backend (met rol-matrix, tenant en domeinregels als eigen stappen), frontend, E2E, gitleaks, SCA, Semgrep,
Trivy-image, smoke en trace-gate. Staging-deploy en productie (G4, goedkeuring Hans) volgen na de keuze van het EU-platform (AS23).
