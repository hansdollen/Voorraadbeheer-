# Voorbeeldfacturen voor de extractietest

**Dit is niet de golden set van AC33/N7.** Die vraagt 10-20 echte inkoopfacturen van de praktijk (T19). Deze set is een
voorlopige oefenset om ClaudeExtractor, prompt-v1 en de somcontrole te kunnen meten zolang die facturen er niet zijn.
Er staan geen persoonsgegevens en geen echte facturen van de praktijk in.

## Herkomst en licentie

| Groep | Bron | Licentie |
|---|---|---|
| pub01-pub11 | [ZUGFeRD/corpus](https://github.com/ZUGFeRD/corpus), commit `02d4b5684738cb2d9faac2cec6599dc0e86c16d5` (2026-11-19), bestanden ongewijzigd gekopieerd | Repository: Apache-2.0. De FeRD-voorbeelden (pub01-pub05, pub10; "(c) FeRD 2022") dragen in hun ingebedde XML de FeRD-gebruikslicentie: kosteloos, onherroepelijk gebruiksrecht incl. verdere bewerking en gebruik in software. FNFE-MPE (pub09), Mustangproject (pub08) en Konik (pub11) zijn door de makers als voorbeeld gepubliceerd en via het corpus onder Apache-2.0 verspreid. |
| pub12 | Afgeleid van pub08: pagina 1 als nagebootste telefoonfoto (`tools/golden-samples/scanify.py`) | Als pub08 (Apache-2.0, afgeleid werk) |
| syn01-syn05 | Zelf gemaakt met `tools/golden-samples/gen_synthetic.py` | Eigen werk van dit project. Alle leveranciers, adressen, btw- en KvK-nummers zijn verzonnen (`.example`-domeinen, KvK 0000000x); het IBAN is het bekende voorbeeld-IBAN NL91 ABNA 0417 1643 00. |

Bewust niet opgenomen: `unstructured/` uit het corpus (echte Hetzner-factuur met naam en adres van een persoon) en
facturen van echte dentale leveranciers (Henry Schein, Dental Union e.d.): die staan niet met een bruikbare licentie online.

## Verwachte JSON (`<id>.expected.json`)

- pub01-pub10: automatisch uit de ingebedde ZUGFeRD/Factur-X-XML (`tools/golden-samples/cii2expected.py`) en gecontroleerd
  tegen de zichtbare tekst: factuurnummer, totalen en elk regeltotaal staan letterlijk in de PDF.
- pub11: handmatig uit de zichtbare PDF. Het ingebedde XML wijkt af (andere regels); de weergave telt.
- syn01-syn05: de generator schrijft data en PDF uit dezelfde bron.
- Velden zoals schema-v1, zonder `category_suggestion`/`product_match`/`warnings`. `_meta` bevat bron, pagina's en valkuilen.
- Conventie: kortingen/toeslagen op kopniveau zijn eigen regels (korting = negatief regeltotaal), zodat de somcontrole (DR4) sluit.

## Inhoud

| id | bestand | leverancier | valuta | soort | pagina's | regels | totaal excl. (ct) | bron |
|---|---|---|---|---|---|---|---|---|
| pub01 | `pub01.pdf` | Lieferant GmbH | EUR | factuur | 2 | 2 | 47300 | XML-Rechnung/FX/EN16931_Einfach.pdf |
| pub02 | `pub02.pdf` | Lieferant GmbH | EUR | factuur | 3 | 7 | 19377 | XML-Rechnung/FX/EN16931_Rabatte.pdf |
| pub03 | `pub03.pdf` | MUSTERLIEFERANT GMBH | EUR | correctie (384) | 4 | 6 | -767 | XML-Rechnung/FX/EN16931_Rechnungskorrektur.pdf |
| pub04 | `pub04.pdf` | Lieferant GmbH | EUR | Gutschrift (389) | 2 | 2 | 47300 | XML-Rechnung/FX/EN16931_Gutschrift.pdf |
| pub05 | `pub05.pdf` | MUSTERLIEFERANT GMBH | EUR | factuur | 3 | 11 | 44899 | ZUGFeRDv2/correct/intarsys/EXTENDED/zugferd_2p0_EXTENDED_Warenrechnung.pdf |
| pub06 | `pub06.pdf` | Rohstoff AG Salzgitter | GBP | factuur | 3 | 3 | 85875 | ZUGFeRDv2/correct/intarsys/EXTENDED/zugferd_2p0_EXTENDED_Fremdwaehrung.pdf |
| pub07 | `pub07.pdf` | Global Supplies Ltd. | EUR | factuur | 2 | 2 | 200000 | ZUGFeRDv2/correct/intarsys/EXTENDED/zugferd_2p0_EXTENDED_InnergemeinschLieferungMehrereBestellungen.pdf |
| pub08 | `pub08.pdf` | Bei Spiel GmbH | EUR | factuur | 1 | 3 | 49600 | ZUGFeRDv2/correct/Mustangproject/MustangGnuaccountingBeispielRE-20201121_508.pdf |
| pub09 | `pub09.pdf` | Au bon moulin | EUR | creditnota | 1 | 2 | 21848 | ZUGFeRDv2/correct/FNFE-factur-x-examples/Avoir_FR_type381_BASIC.pdf |
| pub10 | `pub10.pdf` | MUSTERLIEFERANT GMBH | EUR | factuur | 3 | 7 | 40355 | ZUGFeRDv2/correct/intarsys/EXTENDED/zugferd_2p0_EXTENDED_Kostenrechnung.pdf |
| pub11 | `pub11.pdf` | Acme GmbH | EUR | factuur | 1 | 3 | 142000 | ZUGFeRDv1/correct/Konik/acme_invoice-42_ZUGFeRD.pdf |
| pub12 | `pub12.jpg` | Bei Spiel GmbH | EUR | factuur | 1 | 3 | 49600 | afgeleid van pub08 (tools/golden-samples/scanify.py) |
| syn01 | `syn01.pdf` | Dentaal Depot Noord B.V. | EUR | factuur | 1 | 8 | 36760 | fictief, tools/golden-samples/gen_synthetic.py |
| syn02 | `syn02.pdf` | Dentaal Depot Noord B.V. | EUR | creditnota | 1 | 2 | 3625 | fictief, tools/golden-samples/gen_synthetic.py |
| syn03 | `syn03.pdf` | MondZorg Groothandel Zuid B.V. | EUR | factuur | 3 | 42 | 222343 | fictief, tools/golden-samples/gen_synthetic.py |
| syn04 | `syn04.jpg` | MondZorg Groothandel Zuid B.V. | EUR | factuur | 1 | 5 | 26070 | fictief, tools/golden-samples/gen_synthetic.py |
| syn05 | `syn05.pdf` | Dentaal Depot Noord B.V. | EUR | factuur | 1 | 3 | 12390 | fictief, tools/golden-samples/gen_synthetic.py |

Dekking: Duits (10), Frans (1), Engels/Duits (1), Nederlands (5); creditnota (syn02 NL met negatief gedrukte bedragen,
pub09 FR "Avoir"); valkuilen Gutschrift-389 (geen creditnota) en Rechnungskorrektur-384; scan/foto (pub12, syn04);
meerpagina (pub02, pub03, pub05, pub06, pub10, syn03 met "Transport"-subtotalen); vreemde valuta (pub06, GBP);
gemengd 9%/21% btw (syn01, syn03); prompt-injectie (syn05, TH3).

## Draaien

- Altijd (gratis): `GoldenSampleFixtureTest` controleert dat de verwachtingen op schema-v1 passen en de somcontrole sluiten.
- Echte extractie (kost API-tegoed, orde van grootte enkele euro's voor 17 facturen; AANNAME):

  ```
  export JAVA_HOME=/opt/jdk25 GOLDEN_SAMPLES_RUN=1 ANTHROPIC_API_KEY=...
  ./gradlew :backend:test --tests 'nl.voorraad.extraction.GoldenSampleRunTest'
  ```

  Rapport: `backend/build/reports/golden-samples/report.md` (+ ruwe modeluitvoer per factuur). Geen drempel: rapport,
  geen gate.
