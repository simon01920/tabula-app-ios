# Optivum: test dla wolontariusza (uczeń polskiej szkoły) / volunteer test

Spec: `docs/specs/SCHOOL_SYNC_OPTIVUM.md` (open points OPT-1 … OPT-6). Tabula czyta **publiczny plan lekcji**, który szkoła
publikuje na swojej stronie z programu Optivum (strona z listą klas po lewej, często adres kończy się na `/plan/`). Aplikacja nie
ma jeszcze ekranów dla Optivum, więc ten test odbywa się **tylko w przeglądarce**. Niczego nie pobierasz, niczego nie wysyłasz,
nigdzie się nie logujesz.

**Nic osobistego.** Nie wysyłaj nazwy szkoły, klasy, nazwisk ani inicjałów nauczycieli, zrzutów ekranu ani zapisanych stron. Na
każdy punkt odpowiedz tylko *tak/nie*, liczbą albo znakiem, który widzisz na stronie (np. `1/2`, `#`). Test rób w tygodniu nauki.

## Po polsku
### A. Czy plan jest publiczny?
- [ ] A1 Otwórz plan lekcji swojej szkoły w przeglądarce. Czy adres zaczyna się od `https://`? tak/nie. Czy na dole strony klasy
      jest napis „Plan lekcji Optivum” / „VULCAN”? tak/nie.
- [ ] A2 Czy po otwarciu adresu bez końcówki (np. tylko `…/plan/`) widać listę klas? tak/nie. A po dopisaniu `lista.html`? tak/nie.
- [ ] A3 Jak wygląda lista klas: *zwykła lista linków* / *lista rozwijana po kliknięciu* / *pole wyboru (rozwijane menu)* / *inaczej*?
- [ ] A4 Czy przeglądarka pokazała ostrzeżenie o certyfikacie? tak/nie (jeśli tak, nie kontynuuj).

### B. Jedna klasa, lekcja po lekcji
- [ ] B1 Otwórz swoją klasę. Porównaj plan na stronie z planem, którego naprawdę używasz (np. z dziennika): ile lekcji w tygodniu
      się zgadza? ___ z ___.
- [ ] B2 Czy godziny w kolumnie „Godz” zgadzają się z dzwonkami? tak/nie. Czy jest lekcja „0”? tak/nie.
- [ ] B3 Czy jakaś komórka ma tekst bez linków (np. tylko nazwa zajęć)? tak/nie. Czy jakaś komórka jest połączona na dwie
      godziny lub dwa dni? tak/nie.
- [ ] B4 Czy nazwa klasy w nagłówku strony klasy jest dokładnie taka sama jak na liście klas (spacje się nie liczą)? tak/nie.
      Czy polskie litery (ą, ś, ł, ż) wyświetlają się poprawnie? tak/nie. (Jeśli w przeglądarce jest „Widok → Kodowanie”, jakie
      kodowanie jest wybrane? ___)

### C. Grupy i kody `#`
- [ ] C1 Czy przy przedmiotach są grupy, np. `-1/2`, `-2/2`, `-1/4`, albo litera po myślniku? tak/nie. Jakie (tylko znaki)? ___
- [ ] C2 Czy grupa `1/2` z języka to ci sami uczniowie co grupa `1/2` z innego przedmiotu (np. informatyki, wf)? tak/nie/nie wiem.
- [ ] C3 Czy przy jakiejś lekcji jest kod zaczynający się od `#` (np. przy religii lub wf)? tak/nie. Czy to lekcja z uczniami z
      innych klas? tak/nie/nie wiem. Czy jest przy niej nauczyciel? tak/nie.
- [ ] C4 Ile lekcji najwięcej jest w jednej komórce? ___

### D. Tygodnie naprzemienne
- [ ] D1 Czy twoja szkoła ma tydzień A i B (albo parzysty i nieparzysty) z innym planem? tak/nie.
- [ ] D2 Jeśli tak: jak plan na stronie to pokazuje? *dwie lekcje w jednej komórce* / *znak przy lekcji* (jaki? ___) / *osobne
      plany* / *nie pokazuje*.

### E. Nowa wersja planu
- [ ] E1 Co jest napisane po „Obowiązuje od:”? Czy ta data jest prawdziwa (nie sprzed lat)? tak/nie.
- [ ] E2 Gdy szkoła opublikuje nowy plan: czy twoja klasa ma teraz inny numer w adresie (`plany/o6.html` → `o7.html`)? tak/nie.
      Czy nazwa klasy na liście się zmieniła? tak/nie. Czy nowy plan pojawił się przed dniem, od którego obowiązuje? tak/nie.

Dziękujemy! Wyślij odpowiedzi jako listę, np. „A1 tak tak, A2 tak nie, A3 zwykła lista, B1 30 z 31 …”.

## English
The same steps for the developer's reference. In a school week, in a browser only; report ticks, numbers or marks only.
- A1 https? "Plan lekcji Optivum" / VULCAN in the footer? A2 Does the folder alone, and `lista.html`, show the class list? A3 Which
  list layout: plain links / expandable / a select menu / other (OPT-3). A4 Certificate warning (stop there).
- B1 One class compared lesson by lesson with the plan really used: how many lessons match. B2 Period times right; a period "0".
  B3 Plain-text cells; merged cells over periods or days. B4 Does the class page heading equal the list name (whitespace aside);
  are Polish letters right, and which encoding the browser shows (OPT-6).
- C1 Group marks seen (`-1/2`, `-1/4`, a letter). C2 Is "1/2" the same pupils across subjects (OPT-2). C3 `#` codes: lessons with
  other classes? with a teacher? (OPT-5). C4 The most lessons in one cell.
- D1 Does the school alternate weeks? D2 How the page shows it: two lessons in a cell / a mark (which) / separate plans / not at
  all (OPT-1).
- E1 The "Obowiązuje od" text and whether the date is real (OPT-4). E2 After the school republishes: did the class's page number
  change, did its name change, did the new plan appear before its start date (the moved-numbers rule, OPT-4).
