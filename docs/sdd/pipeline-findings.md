
## 2026-12-05 (B3, T41-T42)
- Breukrun met rode nulmeting telt elke breuk als gevangen. tools/break_run.py doet nu eerst een nulmeting en stopt als die niet groen is.
- Een breukrun afbreken (SIGTERM) slaat de herstel-finally over: de breuk blijft in de bron staan. Nooit afbreken; na een crash alle ankers controleren.
- Een BOM als letterlijk teken in de bron maakt een anker met ﻿ onvindbaar; schrijf de escape in de bron.
