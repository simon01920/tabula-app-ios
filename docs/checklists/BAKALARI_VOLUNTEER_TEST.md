# Bakaláři: test pro dobrovolníka (žák české školy) / volunteer test

Spec: `docs/specs/SCHOOL_SYNC_BAKALARI.md` (open points BK-1 … BK-3). Tabula čte **veřejný rozvrh** školy v Bakalářích bez
přihlášení. Tento test probíhá **jen v prohlížeči**: řekne nám, jak veřejný rozvrh vypadá ve školním týdnu. Test v aplikaci je
v `BAKALARI_DEVICE.md`, část 2. Nic nestahujete, nic neposíláte, nikam se nepřihlašujete.

**Nic osobního.** Neposílejte název školy, třídy, jména učitelů, snímky obrazovky ani uložené stránky. Na každý bod odpovězte jen
*ano/ne*, číslem nebo písmenem, které na stránce vidíte. Test dělejte ve školním týdnu (ne o prázdninách).

## Česky
### A. Je rozvrh veřejný?
- [ ] A1 V prohlížeči otevřete adresu, kterou vaše škola používá pro Bakaláře (například tu z přihlašovací stránky), a na konec
      připište `Timetable/Public`. Co se stalo: *rozvrh bez přihlášení* / *přihlašovací stránka* / *chyba „nenalezeno“* / *stránka se
      nenačetla* / *varování o certifikátu (nepokračujte)*?
- [ ] A2 Začíná adresa na `https://`? ano/ne. Obsahuje číslo portu (dvojtečka a číslo za názvem) nebo složku (např. `/bakaweb/`)? ano/ne.
- [ ] A3 Vyberte svou třídu. Které volby jsou nahoře: *Stálý* / *Tento týden* / *Příští týden* (napište, které vidíte)?

### B. Změny (Tento týden, Příští týden)
- [ ] B1 Vidíte v tomto nebo příštím týdnu hodinu se změnou (barevné označení nebo písmeno v rohu)? ano/ne. Jaká písmena vidíte?
- [ ] B2 Suplování (jiný učitel): je vidět? ano/ne. Zrušená (odpadlá) hodina: zobrazí se *prázdné místo* / *přeškrtnutá nebo označená
      hodina*?
- [ ] B3 Přesunutá hodina: je vidět na původním místě i na novém? ano/ne. Změna učebny: je vidět? ano/ne.
- [ ] B4 Den volna (ředitelské volno, svátek): je u dne napsaný název? ano/ne.

### C. Skupiny a týdny
- [ ] C1 Mají některé hodiny v levém horním rohu skupinu (např. `A1`)? ano/ne. Kolik hodin běží ve stejný čas pro různé skupiny
      (největší počet)? ___
- [ ] C2 Běží ve stejný čas hodiny dvou různých dělení třídy (např. angličtina po skupinách a zároveň tělocvik chlapci/dívky)? ano/ne.
- [ ] C3 Mají některé hodiny ve Stálém rozvrhu vpravo malé značky týdne (např. `L`/`S`, `A`/`B`)? ano/ne. Jaké značky (jen písmena)?
      Kolik různých značek ve vaší třídě? ___
- [ ] C4 Jsou lichý a sudý týden podle čísla kalendářního týdne? (Tento týden má číslo ___; je u něj značka ___.)

### D. Časy
- [ ] D1 Překrývají se některé hodiny v záhlaví časem (např. 6. hodina do 13:30 a 7. od 13:10)? ano/ne.
- [ ] D2 Je v rozvrhu nultá hodina nebo hodina s číslem „-1“? ano/ne.

Děkujeme! Odpovědi pošlete jako seznam, např. „A1 rozvrh, A2 ano/ne, A3 Stálý+Tento+Příští, B1 ano S O …“.

## English
The same steps for the developer's reference. Run in a school week, in a browser only; report ticks, numbers or letters only.
- A1 Open `<the school's Bakaláři address>Timetable/Public`: timetable / sign-in page / "not found" / no answer / certificate warning
  (stop there). A2 https? port or folder in the address? A3 Which views are offered (Permanent, This Week, Next Week)?
- B1 Changed lessons visible, and their badge letters. B2 Substitution visible; a cancelled lesson shown empty or marked. B3 A moved
  lesson in both places; a room change visible. B4 A day off carries a name.
- C1 Group labels on lessons; the most lessons at one time for different groups. C2 Two different splits at the same time (this
  merges them into one choice, BK-3). C3 Week badges in the permanent view and how many different ones (BK-2). C4 Do odd/even weeks
  follow the calendar week number?
- D1 Overlapping periods in the header. D2 A period "0" or "-1".
