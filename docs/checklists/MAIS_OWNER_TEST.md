# Test MAIS na Trnavskej univerzite: známky a termíny skúšok

Na čo to je: Tabula vie čítať známky a termíny z MAIS až vtedy, keď raz uvidí skutočné stránky. Nikto z tímu ich ešte nevidel.
Tento postup ich získa z vášho účtu tak, aby sa vaše heslo nikde nezaznamenalo. Technický popis: `docs/specs/SCHOOL_SYNC_MAIS.md` §2.

Potrebujete: počítač s prehliadačom Chrome alebo Edge, svoje prihlásenie do MAIS, Python 3 (na vyčistenie súborov).

**Nikdy nestláčajte „Prihlás“ ani „Odhlás“** na stránkach s termínmi. Tieto tlačidlá vás naozaj prihlásia na termín skúšky
alebo z neho odhlásia. Nestláčajte ani „Uložiť“, „Zapísať“ ani nič, čo niečo ukladá. Pozerať, meniť filtre a otvárať stránky môžete.

## Časť A (povinná, najviac 15 minút): mobilná verzia, známky a termíny

1. Otvorte `https://student.truni.sk/student/login.mais?site_preference=mobile` a prihláste sa ako obvykle.
2. Až teraz stlačte F12 a otvorte kartu **Network** (Sieť). Zaškrtnite **Preserve log** (Zachovať záznam).
   (Ak sú vývojárske nástroje otvorené už pri prihlasovaní, heslo sa ocitne v zázname.)
3. **Známky:** otvorte stránku so známkami (v mobilnej verzii asi „Index“).
   - Zapíšte si adresu z riadku s adresou a názvy stĺpcov presne tak, ako sú napísané.
   - Zapíšte si, kde na stránke vidno vaše meno (horný pruh, nadpis). Tabula číta stránku, len keď je na nej meno.
   - V karte Network kliknite na horný riadok končiaci na `.mais` › **Response** (Odpoveď) › označte všetko › skopírujte
     do nového súboru `index.html`.
   - Zapíšte si, či išlo o GET alebo POST.
4. **Termíny skúšok:** otvorte **Termíny › Prihlásenie**, vyberte „Všetky“ a „Všetky termíny“, aby boli vidno všetky dátumy.
   **Nestláčajte Prihlás ani Odhlás.** Zapíšte si adresu a názvy stĺpcov a odpoveď uložte do `terminy.html` ako v kroku 3.
5. Zatvorte prehliadač.

## Vyčistenie súborov (pred odoslaním)

Najjednoduchšie skriptom, ktorý beží iba na vašom počítači a nikam nič neposiela:

1. Skopírujte `scripts/clean-mais-page.py` do priečinka so súbormi `index.html` a `terminy.html`.
2. Vo Windows 11 kliknite v Prieskumníkovi na ten priečinok pravým tlačidlom › **Otvoriť v termináli** (Open in Terminal).
3. Napíšte `py clean-mais-page.py index.html terminy.html` a stlačte Enter. (Ak `py` nepozná, nainštalujte Python z python.org.)
4. Skript sa opýta na vaše meno a priezvisko, login, iné mená na odstránenie (napr. vyučujúcich, oddelené čiarkou; môžete nechať
   prázdne) a študentské číslo (môžete nechať prázdne). Vytvorí `index.clean.html` a `terminy.clean.html`; pôvodné súbory nemení.
5. Pri každom súbore vypíše na konci jeden z dvoch riadkov:
   - `HOTOVO: index.clean.html` – nič osobné nenašiel. Súbor aj tak raz otvorte a pozrite.
   - `POZOR: skontrolujte index.clean.html, riadok 12 (meno): …` – na tom riadku ešte niečo zostalo. Otvorte vyčistený súbor
     v textovom editore, prejdite na ten riadok a prepíšte to ručne. Potom skript spustite znova na pôvodný súbor.

Ak skript použiť nemôžete, v textovom editore nahraďte všade:
- svoje meno, priezvisko a mená iných ľudí → `Meno Priezvisko`; login, e-mail, adresu, telefón → `x`;
- rodné číslo, študentské číslo, variabilné symboly, IBAN → `0000000000`;
- vyhľadajte `jsessionid` a dlhý kód hneď za ním nahraďte písmenom `X`;
- dlhé čísla v `value="…"` nahraďte `0`;
- riadky, ktoré začínajú `Cookie:` alebo `Set-Cookie:`, vymažte.
Značky, `id`, `name`, `class`, názvy stĺpcov a dátumy nechajte. Známky môžete zmeniť.

## Čo poslať a kedy

- Iba vyčistené súbory (`*.clean.html`) a svoje poznámky: adresy, názvy stĺpcov, GET alebo POST, kde je vidno meno.
- Pošlite ich až **na druhý deň** alebo až potom, čo sa po obnovení stránky objavila prihlasovacia stránka (relácia skončila).
  Tak už nič zo súborov nemôže otvoriť váš účet.
- Súbory nikdy nepatria do verejného repozitára v takom stave, v akom sú; tím z nich urobí skrátené vzorky bez osobných údajov.
- Súbor HAR neposielajte, kým o neho nepožiadame.

## Časť B (nepovinná)

1. **Normálna verzia:** prepnite na „Normálna verzia“ a zopakujte kroky 3 a 4 (`index-normal.html`, `terminy-normal.html`).
   Zapíšte si, čo ukazuje iba jedna z verzií.
2. **Zapísané predmety:** otvorte stránku so zoznamom predmetov („Zápis“ alebo „Štúdium“), nič neodosielajte, uložte `predmety.html`.
3. **Dĺžka relácie:** nechajte jednu stránku MAIS otvorenú a nič nerobte. Po 15, 30, 60 a 120 minútach ju raz obnovte (F5).
   Zapíšte si, kedy sa prvý raz objaví prihlasovacia stránka. Potom zatvorte prehliadač a znova ho otvorte: otvorí sa MAIS bez nového prihlásenia?
4. **Rozvrh:** ak je v menu „Rozvrh“, pozrite, či má „Export do iCal“ a či dáva súbor, alebo odkaz. Súbor zatiaľ neposielajte.
5. Pri rozvrhu z fakulty: ktorá strana v `4z.pdf` zodpovedá vášmu týždňu a čo v ňom meníte ručne.

## Výsledok (vyplní tím)
| Stránka | Adresa | Metóda | Stĺpce | Kde je meno | Čítačka hotová |
|---|---|---|---|---|---|
| Známky | | | | | nie |
| Termíny | | | | | nie |
| Predmety | | | | | nie |
