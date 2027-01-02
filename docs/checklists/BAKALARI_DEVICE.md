# Bakaláři on the iPhone (manual; nothing below has run on a device yet)

Spec: `docs/specs/SCHOOL_SYNC_BAKALARI.md` §4a. Part 1 is for the developer with the network-free debug routes; part 2 is for a
volunteer with a Czech school that publishes its timetable in Bakaláři (Czech, no personal data reported).

Debug routes (`-TabulaSeed secondary -TabulaScreen <route>`, invented school "Gymnázium Vzorové" of `BakalariFixtureWire`, they
never write live data): `bakalari.town`, `bakalari.school`, `bakalari.address`, `bakalari.class`, `bakalari.groups`, `bakalari.week`,
`bakalari.preview`, `bakalari.not-published`, `bakalari.connected`, `bakalari.problem`. In a seed run the real sheet also talks only
to the invented finder and school.

## Part 1: developer (debug routes and a seed run)
### Entries
1. Settings › School Connection: a "Bakaláři" section under EduPage with "Connect to Bakaláři" and its footer; with a connection,
   the school name and the class, opening the connection page.
2. Import Timetable › School System: "EduPage" and "Bakaláři"; the footer names both. With a Bakaláři connection, Bakaláři shows
   "Already Connected to Bakaláři" › Open Settings. In onboarding the section is absent.
3. Find Your University › country Czechia: "Connect Directly" with one row "Bakaláři" and "Public timetables of Czech schools, no
   sign-in"; searching "skola" or "bakalari" finds it; Slovakia has no Bakaláři row.

### Connect sheet, every page
4. Towns (`bakalari.town`): a spinner first, then the towns with "N schools" on the right; the nameless entry is absent; search
   "vzor" keeps Vzorov and Dolní Vzorovice; a search without match shows the system "No results". "Type the School's Address" and
   "How It Works" (what is read, privacy, "not connected with BAKALÁŘI software s.r.o.") below.
5. Flight mode, then open the sheet: an alert "did not answer", then "Try Again" in the middle of the page; the address row still works.
6. Schools (`bakalari.school`): three schools; the http one → alert "not secure", the list stays; the others open their class list.
7. Address (`bakalari.address`): keyboard without autocorrect or capitals, URL keyboard; Continue off while empty; the example in the
   placeholder and in the footer is not a link; `http://…` → "not secure"; `192.168.1.2` → "not a Bakaláři school address".
8. Classes (`bakalari.class`): 1.A, 2.A, 2.B, 10.A, searchable; a tap shows a spinner, then the groups.
9. Groups (`bakalari.groups`): one inline picker "Anglický jazyk" with None / A1 / A2; Continue at the bottom.
10. Week (`bakalari.week`): "This Week Is" with L and S (only when this and next week are not published).
11. Preview (`bakalari.preview`): class "2.A", From "Gymnázium Vzorové…", Groups A1, lessons count, "changes in the next two weeks",
    "Every Week" with Monday…Friday and their lesson counts, the subjects, the not-affiliated line; Add as New (blue); Replace "…"
    when another timetable is active, with its alert.
12. Not published (`bakalari.not-published`): heading "No Public Timetable", the message, "Import a Photo or Calendar File" → the
    sheet closes and the import opens (from Settings) or the import choices stay (from the import screen).
13. Cancel on each page closes the sheet at once, also while a spinner runs; swipe-down is blocked only while a step runs or Add applies.
14. Add as New: the sheet closes, the Timetable tab shows 2.A with Fyzika/Chemie alternating by week.

### Connection page
15. `bakalari.connected`: School, Class, Groups, Last Updated, Refresh Now (spinner while it runs), Choose Groups, Change Class,
    Remove Connection…; footer with the refresh sentence and the not-affiliated line. Pull to refresh works.
16a. `bakalari.class-changed`: the warning "The school's class list has changed…", a section "Which Class Are You In Now?" with
    3.A and 2.A and "Choose Another Class". Tapping 3.A (same class ID) opens the sheet at its groups; Add updates the SAME
    timetable (name now 3.A, notes kept, no second timetable). Tapping 2.A (another ID) makes a NEW timetable (or Replace with its
    backup) and leaves the first as it is. Cancel changes nothing (the question stays). Flight mode + Refresh Now: an alert says
    the school did not answer, and the question is still there.
16. `bakalari.problem`: the warning "The school changed the groups of this class…" in the correction colour, readable.
17. Remove › Keep Lessons: the lessons stay, the section shows "Connect to Bakaláři". Remove › Delete Lessons from Bakaláři: the
    lessons go, what was added by hand stays.
18. Background: leave the app for 6 h+ (or change the device clock in a seed run): the connection refreshes on return.

### States matrix (each of towns, schools, classes, groups, preview, not-published, connection page)
- [ ] Empty: towns list empty (offline), search without result, connection page without connection (after Remove).
- [ ] Normal: as above.
- [ ] Long text: the long school name "Základní škola a Mateřská škola Vzorov-Ukázky" style wraps, never cut; long town names.
- [ ] Dynamic Type XXL and AX5: rows grow, the bottom button stays reachable, nothing overlaps the keyboard.
- [ ] Dark mode: the disabled main button keeps its grey outline readable; the warning icon is visible.
- [ ] German (`-AppleLanguages (de)`): "Adresse der Schule eingeben", "Kein öffentlicher Stundenplan" fit or wrap.
- [ ] Japanese and Chinese: headings and "%lld校" / "%lld 所学校" look right.
- [ ] Czech and Slovak: "Propojit s Bakaláři" / "Prepojiť s Bakaláři" read naturally; plural "2 školy", "5 škol" / "5 škôl".
- [ ] VoiceOver: each town row reads the name then the school count; the problem page heading is a header; buttons say what they do;
      the spinner page is not silent ("In progress").
- [ ] Reduce Motion: pushes are the system's; nothing else moves.
- [ ] Contrast: measure the secondary texts and the warning on a screenshot (not by eye).

## Part 2: dobrovolník s českou školou / volunteer with a Czech school
**Nic osobního.** Neposílejte název školy, třídy, jména ani snímky obrazovky. Odpovídejte jen *ano/ne* nebo číslem. Test dělejte ve
školním týdnu. Aplikace se do Bakalářů nepřihlašuje a nic o vás neposílá.

- [ ] V1 Nastavení › Propojení se školou › Propojit s Bakaláři: najdete svou obec? ano/ne. Je v ní vaše škola? ano/ne.
- [ ] V2 Pokud ne: „Zadat adresu školy“ s adresou, kterou škola používá pro Bakaláře. Otevřel se seznam tříd? ano/ne. Co se stalo
      jinak: *žádný veřejný rozvrh* / *je potřeba přihlášení* / *certifikát* / *nedostupné* / *jiné*?
- [ ] V3 Vaše třída je v seznamu? ano/ne. Nabídla aplikace skupiny? ano/ne. Odpovídají skupinám ve vašem rozvrhu? ano/ne.
- [ ] V4 Ptala se aplikace „Tento týden je“? ano/ne. Pokud ano, jaké značky nabídla (jen písmena)?
- [ ] V5 Náhled: sedí počet hodin v každém dni se Stálým rozvrhem? ano/ne (u kterého dne ne: číslo dne).
- [ ] V6 Po „Přidat jako nový“: sedí hodiny v aplikaci v tomto a příštím týdnu s Bakaláři (suplování, odpadlé hodiny)? ano/ne.
- [ ] V7 Druhý den otevřete aplikaci: Nastavení › Propojení se školou › Bakaláři ukazuje „Poslední aktualizace“ z dneška? ano/ne.
- [ ] V8 Je někde text useknutý nebo nečitelný? ano/ne (na které obrazovce).
- [ ] V9 Na začátku nového školního roku (nebo po přejmenování tříd): ptala se aplikace „Do které třídy teď chodíte?“ ano/ne. Nabídla
      vaši novou třídu? ano/ne. V prohlížeči: má vaše třída v adrese (`…/Class/XX`) stejný kód jako loni? *stejný* / *jiný* / *nevím*.
      Dostal váš loňský kód jinou třídu? *ano* / *ne* / *nevím*.

English for the developer: V1 town and school found in the finder; V2 the typed address and what happened; V3 class and groups
right; V4 the week question and its labels (BK-2); V5 lessons per day against the permanent view; V6 this and next week's changes
(BK-1); V7 the refresh the next day; V8 clipped text; V9 what a real school does with class IDs at a new school year (same code,
new code, or the old code given to another class) and whether the class question offered the right class.

## Only a phone can show
Layout at every size, Dynamic Type, VoiceOver order, dark mode, the real TLS and getaddrinfo behaviour (a local address is refused,
an expired certificate is "certificate"), a real school's answers, the background refresh, the Apply Anyway alert above a sheet.
