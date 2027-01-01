# AIS na iPhone: test pre dobrovoľníka / AIS on the iPhone: volunteer test

Pre študenta univerzity s AiS2 alebo UIS (napr. „AIS“ na STU). Trvá asi 15 minút. Nič z vašich údajov nám neposielajte.

## Kroky (slovensky)
1. Nastavenia › Pripojenie školy › AIS › vyberte svoju univerzitu › **Prihlásiť sa**.
2. Prihláste sa na stránke univerzity (adresa hore musí byť adresa vašej univerzity). Ak sa zobrazí správa, že univerzita posiela
   prihlásenie na inú stránku, zapíšte si iba **názov tej stránky (doménu)**, napr. `idp.example.sk`, a test skončite.
3. „Je to vaše?“: posledné číslice študentského čísla sú vaše? Pri viacerých štúdiách vyberte jedno.
4. Vyberte, čo synchronizovať, a Pokračovať. Ak sa objaví otázka na nepárny týždeň, odpovedzte podľa rozvrhu univerzity.
5. Náhľad: sedí počet hodín, známok a termínov skúšok? Pridajte ako nový rozvrh a porovnajte s AIS (čas, miestnosť, párne/nepárne týždne).
6. Ak sa zobrazí „Tabula ešte nevie prečítať odpoveď vašej univerzity; nič sa nezmenilo“: ťuknite na **Nahlásiť (bez osobných
   údajov)**, prečítajte si celý text a až potom ho zdieľajte (obsahuje iba univerzitu a názvy polí).
7. Nechajte aplikáciu 1 a 24 hodín bez používania, potom Obnoviť: vyžiada si nové prihlásenie? (Stačí áno/nie a čas.)
8. Odhlásiť › Odhlásiť a vymazať: zmizli hodiny, známky a termíny skúšok z univerzity? Vaše vlastné predmety zostali?

## Čo nám poslať (nič osobné)
- Univerzita, AiS2 alebo UIS, verzia Tabuly (Nastavenia › O aplikácii).
- Pri kroku 2: iba doména stránky s prihlásením, ak nebola univerzitná.
- Pri kroku 6: text hlásenia (už neobsahuje nič osobné).
- Áno/nie pri krokoch 3, 5, 7, 8 a čo nesedelo (napr. „párne týždne zle“), **bez** mien, čísel, známok a snímok obrazovky s nimi.

## For the developer (English)
- Record per university: sign-in host (→ `AISUniversity.signInHosts` in the core), the page after sign-in (RISKS #159), second
  factor (UIS), session length with and without Stay Signed In, Report texts.
- S7 device checks: the host line always shows the real host; a link to another site is not opened; after the sheet closes a new
  sign-in starts signed out; the app switcher covers every page of the sheet (S21).
- S9: with Stay Signed In off, force-quit → Settings offers Sign In; with it on, the session survives a restart.
- Debug routes (no network): `ais.*` in `scripts/ui-screens-full.txt`.
