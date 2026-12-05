
## 2026-12-05 (B3, T41-T42)
- Breukrun met rode nulmeting telt elke breuk als gevangen. tools/break_run.py doet nu eerst een nulmeting en stopt als die niet groen is.
- Een breukrun afbreken (SIGTERM) slaat de herstel-finally over: de breuk blijft in de bron staan. Nooit afbreken; na een crash alle ankers controleren.
- Een BOM als letterlijk teken in de bron maakt een anker met ﻿ onvindbaar; schrijf de escape in de bron.

## 2026-12-05 review B3 (DV56)
- De onafhankelijke review vond 3 majors die geen enkele test of breuk had gevangen: exponent-bom in XML-getallen, XML inline geserveerd, S3-adapter brak het "ontbreekt"-contract. Les: bij een nieuwe invoerroute (XML) ook de getalgrammatica en de download-kant (signed URL) als dreiging behandelen; een port-contract (FileStore.get ontbreekt) testen tegen elke adapter, niet alleen in-memory.
- SeaweedFS (test-S3) negeert response-content-type/-disposition op signed URL's: veilige headers dus ook bij het opslaan zetten.
- break_run.py in een achtergrondshell zonder JAVA_HOME=/opt/jdk25 geeft 'nulmeting niet groen'; een time-out halverwege laat een breuk staan (zo gebeurd: StockController regel 166, met de hand hersteld). Lange breukruns altijd met run_in_background en daarna git diff op breukteksten.
- e2e: stack.sh up liet build/e2e-state (MFA-sleutels) van een vorige run staan, waardoor een tweede lokale run 7/11 rood gaf. Nu verwijderd bij up.
