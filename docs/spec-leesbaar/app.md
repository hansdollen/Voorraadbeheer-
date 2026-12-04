# Voorraadbeheer mondzorgpraktijk — leesbare spec (G1)

Status: **draft, wacht op G1** · spec: `spec/spec.yaml` · skill_version 9
Handmatig geschreven: `tools/spec_leesbaar.py` is in deze omgeving niet aanwezig, dus de referenties zijn met de hand gezet (niveau: statisch).

## Wat het doet, in één alinea
Je uploadt een factuur (PDF of foto). De AI leest elke regel uit: product, aantal, prijs. Een assistente controleert die regels naast het origineel en boekt ze. Daarmee gaat de voorraad omhoog. Op basis van hoe vaak en hoeveel je bestelt schat het systeem het dagverbruik. Het dashboard laat de verwachte voorraad zien en je kunt die bijstellen met een telling, een correctie of je eigen verbruikscijfer. Elke ochtend om 07:00 krijg je een mail met wat besteld moet worden, en de bestellijst geeft per leverancier een voorgesteld aantal.

---

## Workflows

### W1 — Factuur uploaden en boeken (assistente)
De assistente sleept een PDF in de app of maakt een foto met de telefoon. Binnen ongeveer anderhalve minuut staan de regels klaar, naast de factuur. Ze controleert de regels, koppelt waar nodig een product en klikt op Boeken.

- **Gegeven** een factuur met 10 doos nitril M à € 6,95, 2 flacon desinfectie à € 12,50 en € 7,50 verzendkosten, met een totaal excl. btw van € 101,00
- **Als** de AI € 102,00 optelt (de korting van € 1,00 gemist)
- **Dan** toont het scherm "verschil 100 cent". De assistente voegt de kortingsregel toe, de controle wordt groen en ze boekt. Resultaat: +10 doos nitril en +2 flacon desinfectie. De verzendkosten tellen niet mee in de voorraad.

Ref: A1, J2, A3–A5, DR4, S2, S3

### W2 — Nieuw product herkennen
- **Gegeven** een onbekende regel "Filtek Supreme XTE A2 4g spuit", artikelnummer 6033A2
- **Als** de AI de categorie *composiet* voorstelt maar geen bestaand product met ≥ 60% zekerheid vindt
- **Dan** kiest de assistente "nieuw product", met eenheid *spuit*. Bij de volgende factuur met 6033A2 koppelt het systeem automatisch.

Ref: DR6, E7

### W10 — Ander merk, zelfde product (bij controleren) · *nieuw, PA2*
Producten worden bijgehouden per **product**, niet per merk. Elk merk of elke verpakking is een "artikel" dat aan een product hangt en dat zegt hoeveel voorraadeenheden er in één verpakking zitten.
- **Gegeven** het product "Handschoenen nitril M" met voorraadeenheid *doos à 100 st*. Merk P (doos 100) is al gekoppeld.
- **Als** er een factuur binnenkomt met "Nitril handschoen M doos 200 st, merk C", 5 doos
- **Dan** stelt de AI het bestaande product voor, met "1 verpakking = 2 doos à 100". De assistente bevestigt en de voorraad gaat **+10** omhoog. De volgende factuur van merk C koppelt automatisch.

Ref: DR8, A4, A25

### W9 — Samenvoegen achteraf (praktijkhouder) · *nieuw, PA2*
- **Gegeven** er staan per ongeluk twee producten op het dashboard: "Handschoenen nitril M" (verwacht 3 doos à 100) en "Handschoenen C M" (verwacht 250 stuks)
- **Als** de praktijkhouder kiest voor B samenvoegen in A, met factor "1 stuk = 0,01 doos"
- **Dan** toont een preview eerst wat er gaat gebeuren: verwacht 3 wordt 5,5, er verhuist 1 artikel en er sluit 1 melding. Na bevestiging staat er nog één product. Het verbruik rekent met de bestelhistorie van beide merken, en nieuwe facturen van beide merken boeken op A.
- Samenvoegen is **niet terug te draaien**. Daarom komt er eerst een preview, en alleen de praktijkhouder kan het.

Ref: DR9, A24, A10

### W3 — Voorraad bijstellen vanaf het dashboard
- **Gegeven** het dashboard toont handschoenen M "verwacht 4,4 doos"
- **Als** de assistente telt en 8 invoert
- **Dan** wordt er een correctie van +3,6 geboekt en is 8 het nieuwe startpunt. Een factuur met dezelfde datum als de telling zit al in die 8. Een factuur van de dag erna telt erbij op. Na een tweede telling (bijvoorbeeld een maand later) rekent het verbruik met tellingen in plaats van met bestellingen.

Het dashboard laat per product ook zien **hoe vaak het besteld wordt**, bijvoorbeeld "besteld elke ~30 dagen". Andere vormen van bijstellen: een correctie met verplichte reden (bijvoorbeeld "breuk") of het verbruik per week zelf invullen. Ref: A11–A13, A9, DR1, DR2

### W4 — Dagelijkse controle en mail (systeem)
- **Gegeven** desinfectie: verwacht 1,2 flacon, verbruik 0,2 per dag, levertijd 3 + marge 7 dagen, dus bestelpunt 2,0
- **Als** de controle om 06:30 draait
- **Dan** komt er om 07:00 een mail: "Desinfectie 1L: nog ~6 dagen, bestel nu". De mail noemt **elke dag alle open meldingen**. Staat er niets open, dan komt er geen mail.

Ref: J1, DR3

### W5 — Melding afhandelen
- **Gegeven** een open melding voor desinfectie
- **Als** de assistente bestelt en op "besteld" klikt
- **Dan** komt er geen nieuwe mail voor dat product. Zodra de factuur met 5 flacons geboekt is, sluit de melding vanzelf.

Komt de levering niet, dan gaat de melding na levertijd + 3 dagen weer open met de vraag "levering uitgebleven?". Snoozen kan voor 1 tot 30 dagen; 0 of 31 dagen wordt geweigerd. Ref: A15, A16

### W6 — Medewerker uitnodigen (praktijkhouder)
- **Gegeven** de praktijkhouder nodigt assistent@praktijk.nl uit als assistent
- **Dan** krijgt die een link die 72 uur geldig is, zet een wachtwoord en kan inloggen. Voor de praktijkhouder is MFA verplicht.

Ref: A20, A22

### W7 — Foute boeking terugdraaien (alleen praktijkhouder)
- **Gegeven** dezelfde factuur is twee keer geboekt, via een foto en via een PDF
- **Als** de praktijkhouder de foto-versie terugdraait
- **Dan** worden er tegenboekingen gemaakt (−10 doos) en blijft het origineel zichtbaar. Een assistente die dit probeert krijgt "Alleen de praktijkhouder kan dit".

Ref: A7

### W8 — Starten (begintelling)
- **Gegeven** een nieuwe praktijk
- **Als** de praktijkhouder eerst 6 maanden oude facturen uploadt en daarna 20 kernproducten telt
- **Dan** is het verbruik vanaf dag 1 geschat en klopt de verwachte voorraad. Zonder telling start de voorraad op 0 en staat het product als **ongeteld** op het dashboard. Meldingen staan dan wel aan.

Ref: AS9, A12

---

## Rekenregels met grensgevallen

| Regel | Voorbeeld |
|---|---|
| Verbruik uit bestellingen (DR2) | 10 doos op 1 jan, 1 feb en 3 mrt geeft (10+10)/61 = 0,33/dag. **1 bestelling** geeft "te weinig data" en geen melding. **2 bestellingen op dezelfde dag** geven ook "te weinig data". Een bestelling van precies 365 dagen oud telt mee, een van 366 dagen niet. |
| Bestelpunt (DR3) | Verbruik 0,5, levertijd 3 + marge 7 geeft een bestelpunt van 5,0. Bij **verwacht 5,0** is de status *nu bestellen*, bij 5,01 *binnenkort*. Een verwachte voorraad van 0 wordt getoond als *op*, nooit negatief. |
| Bestelvoorstel (DR7) | Verbruik 0,5, punt 5, verwacht 4 geeft 5 + 7 − 4 = **8**. Verbruik 0,1, punt 1, verwacht 0,95 geeft **2** (naar boven afgerond). |
| Totaalcontrole (DR4) | Toegestaan verschil is 1 cent per regel, maximaal 5 cent. Bij 10 regels is 5 cent ok en 6 cent een waarschuwing. Bij 3 regels is 4 cent een waarschuwing. Je kunt dan alleen boeken met een expliciete bevestiging. |
| Verpakking omrekenen (DR8) | Merk P doos 100 = 1, merk C doos 200 = 2. 10 doos P + 5 doos C geven allebei +10. Het verbruik telt de merken samen. Een aantal per verpakking van **0 of leeg** maakt boeken onmogelijk. **0,5** mag (flacon 500 ml bij een eenheid van 1 L), **10.001** wordt geweigerd. Wijzig je het aantal per verpakking, dan geldt dat alleen voor nieuwe facturen. Een creditnota van 1 doos C geeft −2. |
| Samenvoegen (DR9) | 3 + 250 × 0,01 = **5,5**. Samenvoegen met zichzelf, met een al samengevoegd product of met een gearchiveerd doel wordt geweigerd. Een factor van 0 of lager wordt geweigerd. Factuurregels die nog in controle staan verhuizen mee. |
| Bestelvoorstel per merk (DR7) | Er is 8,5 doos à 100 nodig en het laatste artikel is merk C (doos 200). Dan is het voorstel **5 doos C**. |
| AI-koppeling (DR6) | Onder 60% zekerheid wordt de AI-suggestie niet voorgeselecteerd. |

## Foutscenario's

| # | Situatie | Wat er gebeurt |
|---|---|---|
| X1 | Zelfde bestand nog eens geüpload | Geweigerd, met een link naar de bestaande factuur |
| X2 | Foto onleesbaar | De status wordt "mislukt" en er komt een melding. De factuur kan handmatig worden ingevoerd of afgewezen. |
| X3 | Factuurnummer van deze leverancier al geboekt | Boeken wordt geweigerd |
| X4 | Totaal klopt niet | Waarschuwing; boeken kan alleen met bevestiging, en dat wordt gelogd |
| X5 | Creditnota | Wordt geboekt met negatieve aantallen; de voorraad wordt nooit onder 0 getoond |
| X6 | Regel zonder product bij boeken | Geweigerd: elke regel moet een product hebben of genegeerd zijn |
| X7 | AI-dienst plat | Er volgen 3 pogingen (na 1, 5 en 15 min), daarna "mislukt". Het bestand blijft bewaard. |

---

## De 5 aannames met de meeste impact (✓ = default)

1. **Verbruik**: ✓ geschat uit bestellingen en gecorrigeerd met tellingen · of verbruik registreren/scannen · of alleen tellingen
2. **Eenheid**: ✓ per product één voorraadeenheid, standaard de doos van het eerste artikel. Andere merken en verpakkingen rekenen om *(PA2)* · of alles in stuks
3. **AI boekt nooit zelf**: ✓ altijd controle door een mens · of automatisch boeken als alles bekend is en de totalen kloppen
4. **Eén praktijk**: ✓ eerst één praktijk, met een datamodel dat klaar is voor meer · of meteen SaaS met self-signup · of zonder tenant-model
5. **Factuur mailen**: ✓ later (deferred) · of in sprint 2 via een eigen mailadres per praktijk (+2-3 dagen)

Toegevoegd na de controle: levertijd telt in kalenderdagen, "binnenkort" betekent binnen 7 dagen van het bestelpunt, en het bestelvoorstel rekent 14 dagen vooruit.

Overige keuzes die je al hebt goedgekeurd of die nog openstaan: assistentes zien prijzen (✓ akkoord), alles draait in de EU, facturen worden 7 jaar bewaard, MFA is verplicht voor de praktijkhouder, en de AI is Claude Opus 5.5 (Sonnet 5.5 is ongeveer de helft goedkoper, als jij daarvoor kiest).

## Planning
- **Sprint 1 (21 dev-dagen, +2 voor merken en samenvoegen):** factuur erin, voorraad geboekt. Login/MFA, upload, AI-uitlezing, controleren/boeken, producten leren.
- **Sprint 2 (18 dev-dagen):** samen 39 van de 40 dagen, dus **zeer krap**. Uitwijkmogelijkheid: de export van de bestellijst naar later. weten wat op raakt. Verbruik, dashboard en bijstellen, tellen, dagmail, bestellijst, tests en livegang (G4).
- **Wat jij moet aanleveren:** 10-20 echte facturen vóór dag 3 van sprint 1, en 6-12 maanden aan historische facturen vóór sprint 2.
