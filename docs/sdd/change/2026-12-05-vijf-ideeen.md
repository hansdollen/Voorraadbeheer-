# CHANGE fase 1 — vijf ideeën van Hans (2026-12-05)

Stage: **CHANGE** op `spec/spec.yaml` (skill_version 9, G1 2026-12-04). Geen bouw, geen spec-wijziging op disk tot GO.
Lane-prognose per idee hieronder; de definitieve lane zet `risk_lane.py` op de gewijzigde bestanden.

## Kernbesluit vooraf: SaaS of lokale installatie?

Idee 2, 3 en 4 samen veranderen het product van **SaaS** (spec AS20/AS23: EU-hosting, managed PostgreSQL, object storage, één container) naar **software die bij de praktijk draait**. Dat is een doelwijziging, geen feature. GEVERIFIEERD (spec r.44-46, 587-599).

| | SaaS (huidig) | Lokaal (exe + licentiefile) |
|---|---|---|
| Licentie | abonnement = account aan/uit op de server, niet te omzeilen | licentiefile, te omzeilen door wie de jar patcht |
| Updates, back-ups | jij doet het centraal | per praktijk; back-up is hun risico |
| Telefoon (foto factuur, tellen S5) | werkt overal | alleen op het praktijk-wifi, TLS op LAN regelen |
| AI | Claude, ~€0,10/factuur (AANNAME, spec-kosten) | klein lokaal model op praktijk-pc, zwakker (zie idee 2) |
| Privacy-argument | geen patiëntdata (AS6), dus klein | "data blijft in de praktijk" als verkoopargument |

**Aanbeveling: SaaS houden.** Idee 1 en 5 nu; idee 2 alleen als meetbare proef; 3 en 4 naar `deferred` tenzij jij kiest voor lokaal. Reden: tandartspraktijken hebben geen IT, telefoon-workflows zijn kern, en licentiebeheer is bij SaaS gratis en sluitend.

---

## Idee 1 — Actuele voorraad invullen of wijzigen

**Wat er al is (GEVERIFIEERD in spec + code):**
- Tellen per product via bijstellen-paneel op dashboard (S1, tab Telling → A12) en tab Correctie ± met reden (A13). Gebouwd in T34.
- Telscherm S5 `/tellen`: lijst per categorie, alles in één keer opslaan (batch A12). Gebouwd in T35.
- Telling zet het nieuwe ankerpunt (DR1); de laatste telling wint.

**Wat ontbreekt (mijn lezing van "invullen of wijzigen"):**
1. **Een foute telling terugdraaien.** Een telling is onveranderbaar (grootboek append-only). Een nieuwe telling herstelt het ankerpunt, maar de foute blijft meetellen in de verbruiksberekening (DR2 methode "counts") en verstoort die. GEVERIFIEERD (DR2 r.218, E10, E9 geen UPDATE/DELETE).
2. **Beginvoorraad in één keer invoeren** (onboarding W8): nu product voor product. Een CSV/Excel-import (product, aantal, datum) met voorbeeldweergave scheelt uren bij 100+ producten. AANNAME dat dit de pijn is.
3. **Tellen vanaf de productpagina (S4)**: paneel zit nu alleen op het dashboard. Klein.

Lane-prognose: **zwaar** (raakt DR1/DR2 en het grootboek = G3 domeinregel/datamodel). Schatting: 2-3 dev-dagen (GOK).

## Idee 2 — Pdf-scanning lokaal via een klein LLM

**Wat er is:** poort `InvoiceExtractor` met `ClaudeExtractor` en `StubExtractor` (GEVERIFIEERD, `extraction/`). Een derde adapter inpluggen is architectonisch goedkoop.

**Kwaliteit (GEVERIFIEERD, arXiv 2509.04469, veldnauwkeurigheid op afbeeldingen):** gemma-3-12b 82-85 % op facturen tegen gemini-2.5-pro 93-97 %; gemma-3-4b 46-76 %. Dat is kop-velden; regelniveau (aantal, eenheid, korting per regel) is wat wij nodig hebben en is moeilijker. Een klein model zal dus vaker verkeerd lezen → meer handwerk in S3. Nieuwere modellen (Qwen3-VL e.d.) zijn mogelijk beter: AANNAME, niet gemeten.

**Hardware (AANNAME/GOK):** 8-12B visiemodel gekwantiseerd ≈ 8-12 GB RAM; op een gewone praktijk-pc zonder GPU waarschijnlijk minuten per pagina. Met GPU (≥ 12 GB VRAM) seconden.

**Slimmer eerst (aanbeveling, 2a):** veel groothandels leveren **e-facturen** (UBL / ZUGFeRD / Factur-X, XML in of naast de pdf). Die zijn exact en gratis uit te lezen zonder AI. 12 van de 17 voorbeeldfacturen in de testset zijn ZUGFeRD (GEVERIFIEERD, memory/DV45). Eerst XML lezen, AI alleen als er geen XML is.

**Daarna (2b), alleen als proef:** `LocalLlmExtractor` via een OpenAI-compatibel endpoint (Ollama/llama.cpp), aan/uit per configuratie. Acceptatiepoort: op de golden set met **echte** facturen (T19 wacht daar nog op) moet lokaal ≥ 95 % van Claude's regelscore halen, anders niet aanzetten.

Lane: **zwaar** (AI-prompt/extractie = G3). Schatting: 2a 2-3 dagen; 2b 3-5 dagen + meetronde (GOK).

## Idee 3 — Licentie via een licentiefile met looptijd

Alleen nodig bij lokale installatie. Bij SaaS: veld `practice.subscription_until` + server-check, ~1 dag.

**Ontwerp bij lokaal (aanbeveling als je die kant op gaat):**
- Bestand `licentie.json` met `{licentiehouder, practice_id, max_gebruikers, features, uitgegeven, geldig_tot, grace_dagen}` + **Ed25519-handtekening**. Privésleutel alleen bij jou (los tooltje `licentie-maker`); publieke sleutel in de app. Verificatie volledig offline. Ed25519 zit in JDK 15+ en BouncyCastle (staat al in de stack, GEVERIFIEERD spec r.463).
- **Klokmanipulatie:** app bewaart "hoogst geziene tijd" in de database; staat de klok > 24 u daarvoor → waarschuwing en geen boekingen tot klok klopt. Eerlijk: wie de jar of database aanpast, omzeilt het. Licentie op lokale software houdt eerlijke klanten eerlijk, niet meer.
- **Bij verlopen:** 30 dagen vooraf melding (dashboard + digest), daarna 14 dagen grace, daarna **alleen-lezen**: kijken en exporteren mag, uploaden/boeken niet. Nooit data op slot (AVG-inzage, vertrouwen).
- Lane zwaar (security). Schatting 3-4 dagen (GOK).

## Idee 4 — Alles in één executable

**Huidig (GEVERIFIEERD):** één Docker-image (Spring Boot + Angular), managed PostgreSQL met RLS, bestanden in S3-object storage, mail via SMTP-poort.

**Haalbare route:**
- `jpackage` → Windows-installer (MSI) met eigen Java-runtime. Strikt genomen een installer + map, geen los .exe-bestand.
- **Embedded PostgreSQL** (zonky embedded-postgres; Windows-x64-binaries bestaan, GEVERIFIEERD via Maven Central). Behoudt RLS, Flyway en alle tests. **Niet** naar H2/SQLite: dan vervallen RLS en de numerieke garanties.
- Bestanden naar lokale schijf (nieuwe `FileStore`-adapter), automatische back-up naar een gekozen map/NAS.
- Draait als Windows-service; andere pc's en telefoons via `https://praktijk-pc:8443` → zelfondertekend certificaat = waarschuwingen op telefoons. Dat is de lastigste UX-kwestie.
- GraalVM native image: **afgeraden** (Spring + Kotlin + Anthropic SDK + BouncyCastle = veel reflectie-configuratie, winst alleen opstarttijd).
- Lokaal LLM niet in de exe stoppen (modelbestanden zijn GB's); apart Ollama naast installeren.

Lane zwaar (deployment, security, data). Schatting 8-12 dagen (GOK), plus doorlopende kosten aan support en updates per praktijk.

## Idee 5 — Exportmogelijkheid

**Wat er is (GEVERIFIEERD):** alleen CSV van de bestellijst (A23, S9).

**Voorstel:**
- `GET /api/exports/{voorraad|bewegingen|factuurregels}.csv?van&tot` (P1, P2): Excel-NL-formaat (puntkomma, decimale komma, UTF-8 met BOM).
- `GET /api/exports/volledig.zip` (alleen P1): alle tabellen als CSV + originele factuurbestanden. Dekt AVG-inzage, overstap en het alleen-lezen-scenario van idee 3. Audit `export.full`.
- Beveiliging: CSV-injectie (cellen die beginnen met `= + - @` worden geneutraliseerd), tenant-scope zoals alle endpoints.
- Lane-prognose normaal (alleen lezen) of zwaar als het script RBAC raakt. Schatting 2-3 dagen (GOK).

---

## Aanbevolen volgorde (bij keuze SaaS)

1. **Idee 5 export** (2-3 d) — snel, direct nut voor boekhouder en vertrouwen.
2. **Idee 1 telling intrekken + import beginvoorraad** (2-3 d) — maakt de verwachte voorraad betrouwbaar.
3. **Idee 2a e-factuur-XML lezen** (2-3 d) — exact, gratis, minder AI-kosten.
4. **Idee 2b lokaal LLM als proef** pas als de golden set echte facturen heeft.
5. Idee 3 + 4 → `deferred` ("lokale installatie met licentiefile"), heroverwegen bij een klant die eist dat alles lokaal draait.

Totaal stap 1-3: ~7-9 dev-dagen (GOK).

## Voorgestelde spec-patches (pas na GO in `meta.patches`)

```yaml
- {id: PA4, what: "Idee 1: A27 POST /api/stock-counts/{id}/void (P1,P2; reden verplicht; E9 type count_void keert count_correction om; DR1 anker = laatste niet-ingetrokken telling; DR2 slaat ingetrokken tellingen over); A28 POST /api/stock-counts/import (CSV product;aantal;datum, dry-run met voorbeeld, daarna alles-of-niets via A12); S4 knop Tellen; audit stock.count_void, stock.count_import", lane: zwaar}
- {id: PA5, what: "Idee 5: A29 GET /api/exports/{stock|movements|invoice-lines}.csv (P1,P2, van/tot); A30 GET /api/exports/full.zip (P1, audit export.full); CSV nl-NL + BOM; TH9 CSV-injectie -> cellen met = + - @ prefixen met '", lane: "normaal/zwaar via risk_lane"}
- {id: PA6, what: "Idee 2a: EInvoiceExtractor (UBL 2.1, ZUGFeRD/Factur-X) vóór ClaudeExtractor; bron = XML, ai_confidence 1.0, match op sku; golden set XML-facturen moeten 100% regels exact", lane: zwaar}
- {id: PA7, what: "Idee 2b: LocalLlmExtractor (OpenAI-compatibel endpoint, config extraction.provider=claude|local); alleen aan als golden-set-regelscore >= 95% van Claude; TH5 vervalt bij local", lane: zwaar}
deferred:
  - "Lokale installatie: jpackage + embedded PostgreSQL + lokale FileStore + Ed25519-licentiefile met alleen-lezen na verlopen (idee 3, 4)"
```

## Load-bearing aannames
- A1: jullie verkopen aan praktijken zonder eigen IT → SaaS wint. Fout als klanten "niets in de cloud" eisen.
- A2: "invullen/wijzigen" bedoelt corrigeren en bulk-invoer, niet een aparte bewerkbare voorraadkolom (die zou het grootboek omzeilen).
- A3: een flink deel van de leveranciers levert e-facturen (UBL/ZUGFeRD). Niet gecontroleerd voor Henry Schein / Dental Union / Minerva.
- A4: praktijk-pc's hebben geen GPU.

## LLM-risico's op deze beoordeling
- Kwaliteitscijfers lokale modellen komen uit één paper met oudere modellen (Gemma 3); nieuwere modellen kunnen het gat kleiner maken. Alleen een meting op jouw facturen beslist.
- Hardware- en snelheidsschattingen zijn patroon-gebaseerd, niet gemeten.
- Dagschattingen zijn GOK; eerdere taken in dit project liepen meestal uit door tests/trace-werk.
- Ik kan "actuele voorraad invullen" verkeerd lezen: als je iets anders mist, zeg wat.
