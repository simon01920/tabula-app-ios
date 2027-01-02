# Localization review log

Status of every shipped language. **All 12 launch languages are machine translations (Claude, Phase 2 stage C1). None has had a native-speaker review. Do not describe any of them as native quality.** Every non-English unit in `Resources/Localizable.xcstrings` carries `"state": "needs_review"`; a reviewer changes it to `translated` only after checking it (the completeness check accepts both states).

Source of truth: `Resources/Localizable.xcstrings` (797 keys after the follow-up pass: 420 from C1 plus the editor.*, timetable.* and today.* keys; the unused placeholder.* keys were deleted). Drafts/inputs of the first translation pass: `docs/localization/translations/<lang>.json` (the catalog is canonical; these files are the authored input and a record, `sr-Latn` has none because it is generated from `sr`).

## Language table

| Catalog id | Language | Status | Plural categories | Notes |
|---|---|---|---|---|
| `en` | English | source | one, other | development language |
| `sk` | Slovak | machine translation, needs native review | one, few, many, other | 8 Phase 0 probe strings were already `needs_review` |
| `cs` | Czech | machine translation, needs native review | one, few, many, other | |
| `pl` | Polish | machine translation, needs native review | one, few, many, other | integers use `many` for 0 and 5+; `other` (fractions) is filled with a genitive form |
| `hu` | Hungarian | machine translation, needs native review | one, other | counted nouns stay singular, so `one` and `other` text are identical except where the sentence differs |
| `ro` | Romanian | machine translation, needs native review | one, few, other | `other` (20+) uses the "de" form (`20 de ore`) |
| `de` | German | machine translation, needs native review | one, other | informal "du" throughout |
| `fr` | French | machine translation, needs native review | one, other | `one` covers 0 and 1 (CLDR); NBSP / narrow NBSP before `: ; ? !` |
| `uk` | Ukrainian | machine translation, needs native review | one, few, many, other | integers use `many` for 0 and 5+ |
| `sr` | Serbian, **Cyrillic** | machine translation, needs native review | one, few, other | CLDR has no `many` for Serbian |
| `sr-Latn` | Serbian, **Latin** | **generated** by 1:1 transliteration of `sr` (`scripts/lib/l10n_common.py: sr_to_latin`), needs native review | one, few, other | review `sr` and re-run the derivation; never edit `sr-Latn` by hand without editing `sr` |
| `ja` | Japanese | machine translation, needs native review | other | polite (です・ます) style |
| `zh-Hans` | Chinese, Simplified | machine translation, needs native review | other | Traditional Chinese is an open decision for the human (D10); not shipped |

### Identifier choice (verified 2026-10-10)
`sr` is Cyrillic and `sr-Latn` is Latin (Apple tables treat bare `sr` as Cyrillic; CLDR likely-subtags `sr` -> `sr-Cyrl-RS`; a Latin catalog entry is declared `sr-Latn`). `zh-Hans` for Simplified Chinese. The same identifiers are used as String Catalog keys, `<id>.lproj` folder names on the xtool path and `CFBundleLocalizations` (XcodeGen cannot set `knownRegions`; Xcode compiles all catalog languages regardless). **Not yet verified on a device:** that an iPhone set to "Srpski" (Latin) resolves to `sr-Latn` and one set to "Српски" resolves to `sr`. That is on the device checklist (see "Manual on-device checks"). If Apple resolves a Serbian device language to a different id, only the catalog keys and the lists in `xtool.yml` and `Config/*-Info.plist` need renaming (`validate_config.py` keeps them in sync).

### Store listing
**Serbian is not an App Store Connect metadata language** (Phase 0, RISKS #25, gate decision D10). The in-app Serbian (Cyrillic and Latin) is fine; the store page needs a fallback language (default proposal: English). Human decides.

## How a reviewer works (review document, Phase 4 C2, decision P3-3)
Everything a reviewer needs is generated into `docs/localization/review/` (see its `README.md`); nobody edits the catalog by hand.
1. Open `docs/localization/review/index.html` (self-contained, offline, phone and desktop, light/dark): one row per string and plural form with key, "where it is used" (the catalog comment), English and the 12 languages. A language picker shows e.g. only English + Slovak; search; filter all / needs_review / translated / changed since last review. Placeholders (`%@`, `%lld`, `%1$@`) are highlighted. A short "How to review" is at the top in English and Slovak.
2. Fill the **`corrected`** (and optionally `note`) column in the language's CSV (`<lang>.csv`: key, plural_form, context, english, current, corrected, note; UTF-8 with BOM). Empty = skip, `[ok]` = current text is right, any other text = the correction. Keep format specifiers identical in type and count; translate every plural form on its own row. Excel with `;` separators and files without BOM are fine.
3. The maintainer runs `python3 scripts/l10n-review-import.py --dry-run <lang>.csv`, then without `--dry-run`. Accepted rows become `translated` (reviewed); rows whose placeholders differ from English, or whose key/plural form does not exist, are rejected and listed. Corrected `sr` rows re-derive `sr-Latn`. The catalog stays in canonical form.
4. `python3 scripts/l10n-review-export.py` regenerates the folder (also run it whenever strings change); commit catalogs and folder together. Record reviewer, date and scope in the table below.
5. Drift check: `python3 scripts/l10n-srlatn-check.py` lists every sr-Latn value that differs from the transliteration of `sr` (`--fix` rewrites them as `needs_review`); `validate.sh` warns when it finds any.
6. `bash scripts/validate.sh` must stay green (completeness is a FAIL, not a warning). It runs the round-trip test (`scripts/l10n-review-test.py`) and **warns** (does not fail) when the review folder is stale. Staleness is a **hash** check (`docs/localization/review/SOURCE_HASH` = sha256 of both catalogs + `baseline.json`), not a file-time comparison, because git checkouts reset times.
7. `baseline.json` records what a reviewer last signed off (written only by the import); the "changed since last review" filter compares against it. Without an entry a row counts as changed until it is `translated`.

Row counts (2026-10-16): 1,205 keys (1,200 `Localizable` + 5 `InfoPlist`), 1,391 rows in the HTML; CSV rows per language: sk, cs, pl, uk 1,391; ro 1,329; sr, sr-Latn 1,329; hu, de, fr 1,267; ja, zh-Hans 1,205. All still machine translations until reviewed.

| Language | Reviewer | Date | Scope | Result |
|---|---|---|---|---|
| (none yet) | | | | |

## Terminology to check (per language)
Columns: lesson (school) / class-lecture (university term in `terminology.*`) / period label / bell schedule / subject / homework / exam vs test / term / odd-even weeks. These are the choices made in the machine pass, to be confirmed or changed by the reviewer.

| Lang | lesson | class (univ.) | period | bell schedule | subject | homework | exam / test (sample) | term | odd / even weeks |
|---|---|---|---|---|---|---|---|---|---|
| sk | hodina | prednáška | hodina (`%lld. hodina`) | rozvrh zvonenia | predmet | domáca úloha | skúška / písomka | semester, obdobie | nepárne / párne týždne |
| cs | hodina | přednáška | hodina | rozvrh zvonění | předmět | domácí úkol | zkouška / písemka | semestr, období | liché / sudé týdny |
| pl | lekcja | zajęcia | lekcja | plan dzwonków | przedmiot | praca domowa | egzamin / sprawdzian | semestr, okres | tygodnie nieparzyste / parzyste |
| hu | tanóra | óra | óra (`%lld. óra`) | csengetési rend | tantárgy | házi feladat | vizsga / témazáró dolgozat | félév, időszak | páratlan / páros hetek |
| ro | oră | curs | oră | program de sonerie | materie | temă | examen / test | semestru, perioadă | săptămâni impare / pare |
| de | Stunde | Veranstaltung | Stunde | Klingelplan | Fach | Hausaufgabe | Prüfung / Klassenarbeit | Semester, Zeitraum | ungerade / gerade Wochen |
| fr | cours | séance | heure | horaires de sonnerie | matière | devoirs | examen / contrôle | semestre, période | semaines impaires / paires |
| uk | урок | пара | урок | розклад дзвінків | предмет | домашнє завдання | іспит / контрольна | семестр, період | непарні / парні тижні |
| sr (Cyrl/Latn) | час / čas | предавање / predavanje | час / čas | распоред звона / raspored zvona | предмет / predmet | домаћи задатак / domaći zadatak | испит / контролни | семестар, период | непарне / парне седмице |
| ja | 授業 | 講義 | 時限 (`%lld限`) | 時限表 | 科目 | 宿題 | 試験 / 単元テスト | 学期 | 奇数週 / 偶数週 |
| zh-Hans | 课 | 课程 | 节 (`第%lld节`) | 作息时间表 | 科目 | 作业 | 考试 / 单元测验 | 学期 | 单周 / 双周 |

Questions for reviewers, all languages: (a) is the "class" word for the university profile natural, or should `terminology.classLecture` be "lecture"? (b) bell schedule: the app means the table of period start/end times that repeats every day. (c) Apple terms for Time Sensitive, Focus, silent switch and Settings must match the user's iOS wording (ja "即時通知", zh "时效性", fr "Concentration", de "Fokus", ...). (d) formal vs informal address. Machine pass: informal in de (du), hu, pl, ro and zh-Hans; formal in sk, cs, uk, sr (vykanie) and fr (vous); ja polite style. The product should pick one policy per language (a younger audience suggests informal where natural).

## Known risky strings
- **Long languages (German, Hungarian, French, Romanian, Polish, Ukrainian):** tight cells (tab bar, badges, steppers, `schedule.change.*` badges, `lesson.status.*`, `onboarding.time.*` labels). Longest short UI strings vs English at C1: de `Zeiten der Veranstaltungen`, `Erste Veranstaltung beginnt`, `Dauer einer Veranstaltung`; hu `Hogyan érkeznek az emlékeztetők`, `Módosult a csomagolási lista`, `Időszak dátumainak megadása`; ro `Lista de lucruri de adus s-a schimbat`; pl `Przełącznik wyciszenia i tryb skupienia`; fr `Université / enseignement supérieur`. Report overflow to the UI engineer after the pseudo-locale / long-string pass.
- **CJK (ja, zh-Hans):** no spaces, so line breaking happens inside sentences; check `lineLimit`, truncation and `minimumScaleFactor` on tiles and widgets; full-width punctuation (`、。：？（）`) is intentional. `a11y.separator` is `、` (ja) and `，` (zh-Hans).
- **Serbian script choice:** both scripts ship; `sr-Latn` is mechanically transliterated, so Latin wording follows the Cyrillic review. Latin brand names (`Tabula`, `iPhone`, `Pro`, `iOS`, `App Store`) stay Latin inside Cyrillic text. A/B day labels keep Latin letters to match the data model.
- **Strings saved as user data** (`onboarding.default.*`, `sample.*`): translated once at creation time in the language active then; they do not follow later language changes. Names should be short and natural.
- **`sample.subject.foreignLanguage` / `nativeLanguage`:** English is the first foreign language in the 11 translated locales; the native-language subject is the language itself (Slovenčina is NOT used for sk: "Slovenský jazyk"). Reviewer: check against local school conventions.
- **Plural wording with a second argument** (`reminder.exam.inDays*`, `reminder.packTonight.*`, `reminder.task.dueInDays*`): the date argument is formatted by the app and put in parentheses to avoid case/preposition agreement with an unknown string. Hungarian and Slavic reviewers may prefer different phrasing.
- **`share.error.tooMany.*`:** worded as "Maximum when sharing: N noun" so the noun can agree with the number in every language without a case ending.
- **Apple terms:** "Time Sensitive", "Focus", silent switch, App Group, iCloud, App Store. Check against the iOS release the reviewer uses.
- **Grammatical gender/number of user text** inserted into sentences (`%@` = room, teacher, subject names): sentences were kept free of agreement with the inserted text.
- **Info.plist strings** (`Resources/InfoPlist.xcstrings`, Phase 3 C2): `NSCameraUsageDescription`, `NSMicrophoneUsageDescription`, `NSPhotoLibraryUsageDescription`, `NSAlarmKitUsageDescription` in all 12 languages, all `needs_review` (machine-translated; `sr-Latn` is derived from `sr`). `CFBundleDisplayName` stays "Tabula" in every language. Reviewer: these are short permission prompts, check that the reason is clear and polite; address form is informal in de, pl, hu, ro, zh-Hans and formal/plural in sk, cs, fr, uk, sr; reconcile with the rest of the catalog. The widget extension's own display name ("Tabula Widgets") and the watch app are not localised (not shown to users). Add any new `NS*UsageDescription` to the plist AND the catalog; `validate_config.py` fails otherwise.

## Machine-translation provenance
Phase 10 WP3 (2026-11-05): 5 keys (`share.sheet.qr.failed`, `import.error.pdfLocked`, `import.pdf.pages.failed.title` / `.message` / `.action`), model-authored, `needs_review`; address form as in the rest of the catalog (informal de, pl, hu, ro; formal/plural sk, cs, fr, uk, sr). Reviewer: "Choose Another File" should match `import.capture.file`.
Pass 3 (2026-10-10, Phase 2 QA fix pass): 5 keys (`editor.warnings.*`, `editor.warning.periodInFreeForm`, `editor.subject.emojiName`), model-authored, reviewer: check the free-form/bell-schedule wording against the terms used by `editor.time.bell` / `editor.time.free`. Pass 2 (2026-10-10, follow-up): the 383 editor / timetable / today keys, same terminology table; the six unused `*.placeholder.*` keys were removed. Pass 1 (Phase 2 stage C1, 2026-10-10): model-authored for all 11 target languages from the English strings and translator comments. No external translation service, no glossary import. `sk` probe strings (8) pre-existed from Phase 0.

## Manual on-device checks (language)
- Settings > Tabula > Language: all 12 languages offered (incl. Srpski/Српски). Cold start in each: no raw keys (`shell.tab.today`, `a11y.lesson.room`) anywhere; plural strings (conflicts, share warnings, reminder bodies) read correctly for 1, 2, 5, 21.
- Device language "Srpski (latinica)" picks Latin, "Српски" picks Cyrillic; if not, see "Identifier choice".
- Dynamic Type XXL + de/hu/fr + ja/zh on the Today and Timetable tabs, widget gallery names.

### Phase 3 Stage A additions (2026-10-10, notifications-engineer)
56 new keys (`shell.tab.tasks/exams`, `tasks.*`, `exams.*`, `attachments.*`, `reminders.override.*`, `alarm.*`,
`reminder.test.*`, `health.*`), English + machine translations for all 11 authored languages (`sr-Latn` derived),
all `needs_review`. Terminology follows the existing `settings.reminders.*` strings (e.g. sk "Časovo citlivé",
de "Zeitkritisch", ja "即時通知"). French uses NBSP before ":"; Serbian keeps the app name "Tabula" in Latin script, as
the existing strings do. Apple UI terms (Focus, Low Power Mode, Background App Refresh, Action button, Control Center)
should be checked against each language's iOS wording during review. Recorded in `translations/<lang>.json`.

### Phase 3 stage B3 additions (2026-10-14, sync-storage-engineer)
49 new `attachments.*` keys (add menu, row titles/hints, rename/delete/link dialogs, quota and error messages, voice
recorder), English + model-authored translations for the 11 authored languages (`sr-Latn` derived), all
`needs_review`. Terms: "Voice note" follows the iOS app name where natural (de "Sprachnotiz", fr "Mémo vocal",
ja "ボイスメモ", zh "语音备忘"); keep `https://example.com` literal. `attachments.usage.*` / `attachments.error.quota`
insert locale-formatted byte sizes ("12,3 MB"). The Stage A key `attachments.placeholder` is no longer used by code
(left in place; remove in a cleanup pass). `NSMicrophoneUsageDescription` is English-only like the other usage strings.
### Phase 3 Stage B2 additions (2026-10-10, swiftui-engineer-sonnet)
72 new keys (`exams.segment.*`, `exams.week.*`, `exams.period.*`, `exams.when.*`, `exams.kind.*`, `exams.detail.*`,
`exams.editor.*`, `exams.a11y.*`, `exams.subtitle`, `exams.action.*`, `exams.empty.*`), model-authored for 11 languages
(`sr-Latn` derived), all `needs_review`. Reviewer: exam-type terms (sk "Polsemestrálna skúška", pl "Kolokwium" for
midterm, ja 中間試験/期末試験), plural forms of `exams.when.inDays/daysAgo` and `exams.period.count` (sk/cs/pl/uk/ro/sr
categories), and "Exam period" (sk "Skúškové obdobie", de "Prüfungszeitraum").
### Phase 3 Stage B4 additions (2026-10-10, localization-engineer-sonnet)
91 new keys (`reminders.*`, `health.*`, `settings.reminder-health.*`, `settings.reminders.*`: reminder rule editor, follow-up, reminder times, override section, permission sheet, quiet hours, health check and test results), machine-translated (model-authored) for all 11 authored languages, `sr-Latn` derived, all `needs_review`. Not native quality. 8 plural keys (hours/minutes/days/reminder counts, Time Sensitive lead) use the full CLDR categories for sk/cs/pl/uk/sr/ro; reviewers please check Slavic genitive/accusative forms ("minúty" vs "minút", "hodinu pred") and Hungarian wording without a case suffix after the time argument. Terminology reuses existing strings (Time Sensitive, Loud alarm, Standard, Focus, Quiet hours = sk "Pokojné hodiny", cs "Tiché hodiny", de "Ruhezeiten"). Quiet hours wording is new and worth a native check.

### Phase 3 Stage C1 additions (2026-10-14, swiftui-engineer)
9 new keys (`lesson.badge.tasks/exam`, `a11y.lesson.tasks/exam`, `today.section.dueToday`, `today.tasks.overdue(.hint)`,
`timetable.detail.tasks/addHomework`), model-authored for 11 languages (`sr-Latn` derived), all `needs_review`.
Reviewer: `lesson.badge.tasks` must stay very short (it sits on lesson tiles next to an icon); the VoiceOver phrases
`a11y.lesson.tasks/exam` are appended to the comma-separated lesson sentence (lowercase mid-sentence); the overdue chip
`today.tasks.overdue` agrees with an implied "tasks" (sk/cs "po termíne", pl/uk/sr/ro gender/number forms). Terminology
reuses Task = sk "Úloha", cs "Úkol", de "Aufgabe"; Exam = sk "Skúška", de "Prüfung"; homework = sk "domáca úloha",
de "Hausaufgabe", fr "devoir", ja 宿題, zh 作业.

## Screenshot fixes (Phase 3)

New keys `tasks.quickAdd.due.tomorrow`, `tasks.quickAdd.due.nextLesson` (replace `tasks.quickAdd.dueTomorrow` / `dueNextLesson`) and `settings.reminders.kind.edit.a11y` are machine-translated into all 12 languages (needs_review). The date comes first in the next-lesson value; check the middle dot reads naturally in ja/zh.
### Phase 3 final QA fixes (2026-10-15, Opus fix agent)
1 new key (`attachments.unavailable`, neutral text when the attachments section is shown without its editor host) and
1 changed English text (`health.notifications.notDetermined`: Tabula now asks once, after the first save of a task or
exam that has a reminder; old translations dropped, re-authored). Model-authored for 11 languages (`sr-Latn` derived),
all `needs_review`. Reviewer: "asks once" must not read as a promise to ask again; ro uses "reamintire" as elsewhere.

### Phase 4 Stage C1 additions (2026-10-16, core-domain-engineer)
2 new keys (`editor.subjects.moveUp`, `editor.subjects.moveDown`: VoiceOver actions on a subjects-list row) and 1 changed
English text (`editor.subjects.footer`: the list is no longer alphabetical; it now says how to reorder — old translations
dropped, re-authored). Model-authored for 11 languages (`sr-Latn` derived), all `needs_review`. Reviewer: the footer
names the system Edit button, so it must match the iOS label in each language (sk "Upraviť", cs "Upravit", pl "Edytuj",
hu "Szerkesztés", ro "Editează", de "Bearbeiten", fr "Modifier", uk "Редагувати", sr "Уреди", ja 編集, zh 编辑); the move
actions are short imperative labels read by VoiceOver.

### Phase 4 Stage C1 QA fixes (2026-10-16, core-domain-engineer)
4 new keys (`editor.subjects.reorder` toolbar button, `editor.subjects.reorder.done` its VoiceOver label in reorder mode,
`editor.subjects.footer.single`, `editor.subjects.moved` VoiceOver announcement with two numbers) and `editor.subjects.footer`
re-authored again (it now names the Reorder button, not Edit). Model-authored for 11 languages (`sr-Latn` derived), all
`needs_review`. Reviewer: the footer must use exactly the wording of `editor.subjects.reorder`; `editor.subjects.moved` is
phrased without a counted noun after the numbers ("position 3 of 8" / sk "na pozíciu 3 z 8") so no plural forms are needed —
check that this holds in each language (hu uses "Új pozíció: 3, összesen 8").
### Phase 4 Stage A additions (2026-10-16, widgets-watch-engineer)
13 new keys (`widget.nowNext.*`, `widget.open.*`, `widget.pro.*`), model-authored for 11 languages (`sr-Latn` derived),
all `needs_review`. The widget otherwise reuses the Today header keys (`today.header.*`, `a11y.lesson.*`). Reviewer: the
widget name `widget.nowNext.name` appears in the iOS widget gallery (sk "Teraz a ďalej", de "Jetzt & Als Nächstes");
`widget.nowNext.nextShort` is one line on the Lock Screen and must stay short; `widget.pro.short` ≤ about 4 characters;
the brand stays undeclined ("aplikácia Tabula", "aplikace Tabula", "aplikacja Tabula"); `widget.nowNext.inline.current
%@ %@` is only a separator format (`%1$@ · %2$@`, ja `・`).
### Phase 4 Stage B2 additions (2026-10-22, widgets-watch-engineer)
12 new keys (`liveActivity.exam.*`, `liveActivity.alert.at`, `settings.liveActivities.*`), model-authored for 11 languages
(`sr-Latn` derived), all `needs_review`. The Live Activities otherwise reuse the Today header / widget keys. Reviewer: use
Apple's official names for "Live Activities", "Lock Screen" and "Dynamic Island" in each language (de "Live-Aktivitäten",
fr "Activités en direct", sk/cs "Živé aktivity", ja "ライブアクティビティ", zh-Hans "实时活动" / "灵动岛");
`liveActivity.exam.*` are one-line captions on the Lock Screen and must stay short; `liveActivity.alert.at` is the body of
the alert iOS shows when a scheduled activity starts ("Mathematics at 8:00"; hu "%1$@ – kezdés: %2$@" avoids the time
suffix, ja/zh put "start" after the time); the brand stays undeclined ("aplikácia Tabula").
### Phase 4 Stage B3 additions (2026-10-23, notifications-engineer)
19 new keys in Localizable.xcstrings (`intent.*`, `widget.homework.markDone`, `alarm.button.done`) and a new catalog,
`Resources/AppShortcuts.xcstrings`, with the 4 App Shortcut phrases; all model-authored for 11 languages (`sr-Latn`
derived), all `needs_review`. Reviewer: intent titles appear in the Shortcuts app and in Siri / Spotlight, so use the
platform's imperative style ("Označiť úlohu ako hotovú", "Aufgabe als erledigt markieren"); `alarm.button.done` is the
button on the full-screen alarm and must stay one short word; `widget.homework.markDone` is a VoiceOver label
(language-specific quotation marks around the task title). The App Shortcut phrases are what people SAY to Siri: every
translation must keep `${applicationName}` exactly once (validate_config.py checks it) and read naturally with the app
name inserted (hu uses "a(z) ${applicationName}" because the article depends on the name; ja/zh put the name first).
The AppShortcuts catalog is not part of the review export (the export covers Localizable + InfoPlist); review its 4 keys
in the file itself. The brand stays undeclined ("aplikácia Tabula", "Отвара Tabula"). Final QA: + `intent.param.alarm`
(an internal parameter title, rarely visible); `probe.intent.shortTitle` removed (the probe's App Shortcut is gone).
### Phase 4U U1 additions (2026-10-26, swiftui-engineer)
6 new keys (5 after QA: `editor.validation.announcement` was removed again), model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `now.marker` (the highlighter
"NOW" marker on the current lesson; the app shows it in capitals, VoiceOver reads it as written, so keep one short word:
"Teraz", "Jetzt", 今), `editor.validation.announcement` (VoiceOver only, after Save on an incomplete form), and the
title-field hints `exams.editor.name.prompt`, `tasks.field.title.prompt`, `editor.subject.name.prompt`,
`editor.timetable.name.prompt` (grey text inside the empty field, also its VoiceOver label; the exam word follows each
language's existing `exams.*` wording, e.g. sk "skúška", cs "zkouška"). Removed as unused (the screens now use the standard × close button and the new prompts):
`timetable.action.done`, `editor.common.close`, `exams.editor.name`, `tasks.field.title`, `editor.subject.name`,
`editor.timetable.name`.
### Phase 4U Stage U5b additions (2026-10-26, swiftui-engineer)
44 new keys (`editor.bell.*` for the restructured bell schedule editor, `editor.lesson.weeks.*`, `editor.lesson.moreDetails*`,
`editor.timetables.reorder*` / `*.action`, `editor.common.edit`, `editor.timetable.days`, `editor.subject.icon`,
`editor.subject.palette.locked*`, `editor.dayChange.move`) and 21 rewritten keys (translations dropped and re-authored),
model-authored for 11 languages (`sr-Latn` derived), all `needs_review`; 29 unused editor keys removed. Meaning changes
to check: **Breaks → Holidays** in the terms editor (`editor.breaks.*`, `editor.terms.title/open`, `editor.impact.breaks`,
`editor.rotation.day.skipsBreaks`): "holidays" are days off school, never the gap between lessons (sk "voľné dni", de
"Ferien", fr "vacances"); the day-change kinds "Use another day's timetable" / "Shortened lessons";
`timetable.detail.changeDay` "Cancel, Move or Substitute…" (a button, keep it short); `editor.fields.*` and
`onboarding.fields.subtitle` now say that the detail switches only affect lesson cards (UX decision D10).
`editor.lesson.weeks.named` is "Week %@" for a one- or two-letter week name ("Week A"); longer names are shown alone.
`editor.lesson.weeks.every.segment` is one segment of a three-part segmented control and must stay short.
### Phase 4U Stage U5a additions (2026-10-23, swiftui-engineer-sonnet)
34 new keys (`settings.section.*`, `settings.bell.*`, `settings.terms.row`, `settings.timetables.add`, `settings.value.*`,
`settings.reminders.summary.on`, `settings.reminders.delivery.*`, `settings.schooltype.title`, `settings.datetime.*`,
`settings.colors.*`, `settings.aboutfeedback.title`, `settings.about.{feedback,privacyPolicy,rate,acknowledgements.body2}`,
`reminders.tier.timeSensitive.unavailable`, `health.{checks,technical}.title`), model-authored for 11 languages (`sr-Latn`
derived), all `needs_review`. 31 keys of the old Appearance / Calendar / Reminders / About screens were removed. Reviewer:
count phrases (`settings.reminders.summary.on`, `settings.colors.applied`, `settings.colors.apply.confirm.message`) are
written as "label: N" in the Slavic languages to avoid noun declension, check they read naturally; `settings.colors.undo`
should differ from Cancel where the language allows (ro "Anulează modificarea"; fr uses Apple's "Annuler"); the Time Sensitive
tier names reuse the existing `settings.reminders.timesensitive.title` wording per language.
### Phase 4U Stage U4 additions (2026-10-26, swiftui-engineer)
31 new keys (`timetable.cycle.oddWeek/evenWeek`, `timetable.quickAdd.every.*`, `.slot.period`, `.scope.*`,
`.cycleWeekOnlyFooter`, `timetable.subtitle.withCycle`, `timetable.now`, `timetable.legend.*`, `timetable.day.*`,
`timetable.a11y.todayHint.*`, `timetable.options.editTimetable/addLesson`, `timetable.empty.noLessons.*`,
`timetable.detail.timeChanged.a11y`), model-authored for 11 languages (`sr-Latn` derived), all `needs_review`; and
`timetable.detail.changes` changed to sentence case ("Changes on this day"; translations kept, `needs_review`).
Reviewer: "Odd week" / "Even week" are what Slovak and Czech schools say (sk "Nepárny/Párny týždeň", cs "Lichý/Sudý
týden"); `timetable.quickAdd.every.*` are complete phrases with the weekday in the right case and gender (sk "Každú
stredu", cs "Každou středu", pl "W każdą środę", uk "Щосереди") joined to the week and period only by the
`%1$@ · %2$@` formats; `timetable.now` is a one-word tag shown in capitals. Now unused (for U8 to remove):
`timetable.quickAdd.period`, `timetable.quickAdd.cycleWeekFooter`.
Integration (2026-10-26): `timetable.now` removed again; the timetable shows U1's `now.marker` (same word in all
13 languages, checked before removal).
### Phase 4U U6 onboarding (2026-10-26, swiftui-engineer)
52 new keys (`onboarding.schoolType.*`, `onboarding.language.*`, `onboarding.action.continue|start`,
`onboarding.start.setUp*|lookAround*|action.lookAround`, `onboarding.week.*`, `onboarding.time.kind.fixed*|individual*`,
`onboarding.time.later*`, `onboarding.unit.minutes`, `sample.banner.*`, `sample.remove.*`), model-authored for 11 languages
(`sr-Latn` derived), all `needs_review`. Slovak follows the Astra copy table where it fits ("Vyberte typ školy",
"Pevné časy hodín", "Vlastné časy hodín", "Otvoriť ukážku"). 55 obsolete onboarding keys removed (welcome / language card,
fields step, reminders step including every delivery-tier and Time Sensitive text, old rotation and start options).
Reviewer: "Week A / Week B" and "Day A / Day B" are full phrases (no concatenation); `onboarding.week.parity.*` name the
calendar (ISO) week number; `onboarding.action.start` keeps the brand undeclined ("aplikáciu Tabula", "aplikaci Tabula",
"aplikacji Tabula"); `onboarding.unit.minutes` is the unit after a number field; `sample.remove.addedByUser|unlinked` are
plural sentences appended to the confirmation message.

### Phase 4U integration QA additions (2026-10-29)
2 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `sample.remove.message.scope`
(the first sentence of `sample.remove.message` without "Everything you created yourself stays"; shown when the user
added or edited something in the sample) and `sample.remove.changedByUser` (plural: "Your changes to %lld sample
entries are removed too.").

### Phase 4U Stage U2 additions (2026-10-30, swiftui-engineer-sonnet)
36 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`; 11 of them reuse the reviewed wording
of an existing key (Overdue, Today, Tomorrow, This week, Later, Completed, Type, Undo, More details, Lesson, When).
Tasks: `tasks.section.*` (list headers, sentence case; `count` is the VoiceOver value, plural), `tasks.completed.show|hide`,
`tasks.filter.type|type.all|showCompleted`, `tasks.empty.allDone.*`, `tasks.toast.*`, `tasks.quick.*` (quick-entry sheet),
`tasks.kind.*.hint` (one line per task type), `tasks.repeat.summary.weeklyOn|everyWeeksOn` (the repeat rule on one line;
the weekday list follows a colon in every language except English "on" and Japanese, so no case ending is needed).
Exams: `exams.action.takenIt|moveToHistory|more`, `exams.editor.when*`, `exams.editor.moreDetails`.
Reviewer: `exams.action.takenIt` avoids the grammatical gender of the speaker in sk, cs, pl, uk. `a11y.task.subtasks` changed in
English only ("done" to "complete", the translations are unchanged and still correct). 18 dead keys removed
(`tasks.segment.*.count`, `tasks.empty.{today,upcoming,overdue,completed}.*`, `tasks.quickAdd.title`,
`tasks.quickAdd.due.nextLesson`, `tasks.editor.subtask.reorder`, `tasks.repeat.onDays`, `exams.action.markDone`,
`exams.editor.hasStart`).

### Phase 4U U3 Today (2026-10-30)
11 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `today.hero.until` (a time) and
`today.hero.untilDate` (a date; separate keys because some languages use different prepositions, e.g. French
"jusqu'à 10 h 45" / "jusqu'au ven. 30 oct."), `today.hero.lesson|lessonPlace` (one lesson on one line, " · "
separators), `today.hero.bring`, `today.subtitle.withCycle`, `today.exam.when`, `today.tasks.overdueRow` (plural, a
full row "1 overdue task" that opens Tasks › Overdue), `today.section.restOfToday|earlier|nextExam`. Removed:
`today.tasks.overdue` (the chip) and `today.section.nextSchoolDay` (the header now shows the date).
Reviewer: `today.section.earlier` labels a collapsed disclosure of the lessons that are already over; the hero's
durations reuse `widget.duration.*` and `widget.countdown.*`.

### Phase 4U U8 copy and terminology (2026-10-30, localization-engineer)
English base is now US English (D2), one word per concept (D11) and Title Case / sentence case per element (D12).
**Re-authored (English meaning changed; old translations dropped, model-authored for 11 languages, `sr-Latn` derived,
all `needs_review`), 25 keys:**
- Task (glossary, was "homework"): `editor.impact.linkedItems`, `editor.impact.linkedTasks`, `editor.lesson.delete.note`,
  `editor.subject.delete.note`, `editor.timetables.delete.note`, `timetable.detail.tasks` ("Tasks", was "Homework & tasks"),
  `widget.homework.name` ("Tasks", widget gallery name and in-widget title), `widget.homework.description`;
  `timetable.detail.addHomework` ("Add Homework", was "Add homework for this lesson").
- Custom times (was "Free times" / "free-form" / "Individual start and end times"): `editor.time.free`,
  `editor.timetables.new.free`, `editor.time.footer`, `onboarding.time.kind.individual` (sk keeps Astra's "Vlastné časy hodín"),
  `editor.warning.periodInFreeForm`. Translation: sk "Vlastné časy", cs "Vlastní časy", de "Eigene Zeiten", fr "Horaires personnalisés".
- Week A / Week B (was "Alternating weeks"): `editor.rotation.kind.weekCycle` and `editor.rotation.week.header` ("Week cycle",
  pairs with "Day cycle"; sk "Cyklus týždňov", de "Wochenzyklus"), `editor.rotation.footer`,
  `onboarding.week.repeat.alternatingWeeks|alternatingDays` ("Week A / Week B", "Day A / Day B") and their `.detail` lines.
- School type (was "profile"): `settings.profile.footer`.
- Developer language (M4): `editor.rotation.locked.footer` (a plain choice: start a new timetable or reset this one),
  `editor.subject.contrast.blends` (no "background"/"tiles" explanation), `store.banner.changeRejected.message` (no "inconsistent state").

**English value only, translations kept (they already follow their own rules):**
- Capitalisation (20): sentence case for empty states and headers `exams.empty.title|upcoming.title|history.title`,
  `tasks.empty.title`, `exams.next.title`, `editor.terms.open` (row label); Title Case for buttons and menu items
  `tasks.add`, `tasks.options`, `tasks.filter.all|type.all|showCompleted`, `tasks.sort.due`, `tasks.completed.show|hide`,
  `tasks.action.complete|reopen`, `tasks.editor.subtask.add`, `tasks.quick.more`, `editor.subjects.moveUp|moveDown`.
- US spelling (15): Color (`editor.subject.color`, `.color.custom`, `.contrast.low`, `share.warning.unknownColorName`),
  Gray, Harbor (palette names), Acknowledgments, "afterward" (`settings.colors.apply.confirm.message`), canceled
  (`a11y.lesson.cancelled`, `lesson.status.cancelled`, `timetable.day.cancelled`, `timetable.strip.dayCancelled`,
  `today.header.dayCancelled`, `editor.dayChange.existing.cancelLesson`, `editor.dayChange.noLessons`).
- School type names: `settings.profile.elementary|secondary|university` now use the onboarding names (Elementary school,
  Secondary / high school, University / college); their translations were copied from `onboarding.profile.*` (`needs_review`).

Removed as unused (U4 left them for U8): `timetable.quickAdd.period`, `timetable.quickAdd.cycleWeekFooter`.
Kept on purpose: `intent.addHomework.*` and the App Shortcut phrase "Add homework in ${applicationName}" (Siri phrases; a
change needs new phrases in `AppShortcuts.xcstrings`), "Change for This Day" (editor title and menu item, already paired
with the sentence-case "Changes on this day" header), alert titles (not covered by D12).
Reviewer: "Week cycle" must read as the counterpart of the existing "Day cycle" wording; `editor.warning.periodInFreeForm`
uses the "label: N" form in sk, cs, pl, uk and sr to avoid number agreement; "Custom times" must not read as "spare time".
### Phase 5 W1 additions (2026-10-30)
2 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `watch.open.title` ("Open Tabula
on your iPhone", the Apple Watch empty state; titles follow `widget.open.title`: infinitive, "aplikáciu Tabula") and
`watch.open.noSnapshot` (the line under it before the iPhone has sent the timetable).
### Phase 6 S1 additions (2026-10-31)
17 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `settings.icloud.*` (row title, the
"Not Available" value and footer of builds without iCloud, nine status lines; `settings.icloud.status.synced` takes a
localized relative time as %@) and `sync.firstSync.*` (alert title, message, buttons Merge / Keep This iPhone / Use
iCloud; the message names the Merge button by its exact title). "iCloud" and "iPhone" are never translated.
### Phase 6 S2 additions (2026-10-30)
24 new `settings.backup.*` keys (Settings › Backup: export, restore modes, Replace confirmation, plain-word errors),
model-authored for 11 languages (`sr-Latn` derived), all `needs_review`. Check: the path "Settings › Backup › Automatic
copies" in `settings.backup.replace.message` must use the translated tab name, `settings.backup.title` and
`settings.backup.automatic.header`; "Merge" / "Replace" in `settings.backup.mode.message` must match the button names.
### Grid layout option (2026-11-02)
8 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `settings.gridLayout.*` (Settings ›
General › Grid layout: title, the options "Days in rows" / "Periods in rows" with a one-line description each, footer)
and `settings.pro.active`, `settings.pro.active.detail` (the Tabula Pro status row). Removed: `settings.pro.plan`,
`settings.pro.tier.pro`, `settings.pro.unlocked` (the old "Current plan" row and its "during development" footer).
Check: "period" uses the catalog's school word (sk/cs "hodina", pl "lekcja", hu "óra", ja "時限", zh "节次"); the
footer's view name must match `timetable.view.grid`.

### Student tools (2026-12-29)
118 new keys (holiday lookup, quiet lessons and Focus filter, revision plan, calendar import, grades), model-authored for
11 languages (`sr-Latn` derived), all `needs_review`. See `docs/specs/STUDENT_TOOLS.md`.
- Revision (study for an exam) is deliberately not the word for "Repeat": sk "Učenie", cs "Učení", pl "Nauka", hu
  "Tanulás", ro "Recapitulare", de "Lernen", fr "Révisions", uk "Підготовка", sr "Учење", ja "復習", zh "复习".
  A planned session is a "block" (sk/cs/pl/uk/sr/hu), "sesiune", "Einheit", "séance".
- Focus uses the names in Apple's iPhone User Guide (checked 2026-12-29, page "Set up a Focus"). Changed in 8 existing
  `health.*` / `settings.reminders.*` keys as well: sk "Sústredenie" -> "Môj čas", uk "Фокусування" -> "Зосередження".
  Apple has no Serbian guide; sr keeps "Фокус". Please check sk and uk on a device.
- ro: the setup steps use Apple's "Configurări" for the iPhone Settings app; older strings say "Setări" (reviewer decides).

### Privacy texts (2026-12-31)
2 keys rewritten in English, translations redone for 11 languages (`sr-Latn` derived), all `needs_review`:
- `settings.backup.footer`: now names grades and absences and says the file is not encrypted (DATA_MAP G5). Terms
  follow `grades.title` / `settings.absences.title` (sk "známky, absencie", cs "známky, absence").
- `settings.about.privacy.body`: "if you turn on iCloud sync" became "unless you turn off iCloud sync" (sync is on by
  default); sk "ak nevypnete … aj vo vašom vlastnom iCloude", cs "pokud nevypnete … i ve vašem vlastním iCloudu".
- New key `settings.icloud.status.saveRefused` (iCloud refused some records for good, e.g. a managed or child Apple
  Account), 11 languages model-authored (`sr-Latn` derived), `needs_review`. sk "spravovanom alebo detskom Apple účte".

### Share code lifetime 30 -> 7 days (2026-12-31)
Owner decision: a timetable share code works for 7 days (worker `TTL_DAYS`). Only the number and its grammar changed in
4 keys, 12 languages, all `needs_review` (machine-adjusted, no native review): `settings.about.privacy.body`,
`share.service.notFound`, `share.sheet.code.footer`, `share.sheet.footer.code`, plus their translator comments.
Grammar points to check: ro "30 de zile" -> "7 zile" (no "de" below 20), pl "po 30 dniach" -> "po 7 dniach" and "przez 7 dni",
hu "7 napig / 7 nap után", cs/sk "7 dní", uk "7 днів", sr "7 дана" / "7 dana", ja "7日間 / 7日で / 7日です", zh "7 天".
The 30-day rule for automatic backup copies (`settings.backup.*`) is unrelated and unchanged.
### AIS / UIS university sync (2026-12-31)
6 new keys `ais.error.*` (errors of the AiS2 and UIS connection: request not on the read-only list, sign-in ended, system not
answering, unknown answer, odd/even weeks, signed in as another student or study), model-authored for 11 languages (`sr-Latn` derived), all `needs_review`.
Check: "odd/even week" uses the words students know (sk "nepárny/párny", cs "lichý/sudý", pl "nieparzysty/parzysty",
ja "奇数週/偶数週", zh "单周/双周"); "university system" stays generic because the product name differs (AiS2 or UIS).

### Calendar links that refresh by themselves (2026-12-31)
57 new keys (`calendarLink.*`, `settings.schoolConnection.title`) and 2 changed (`import.calendar.link.footer`,
`settings.about.privacy.online`: they no longer promise that a link is never saved), model-authored for 11 languages
(`sr-Latn` derived), all `needs_review`. See `docs/specs/CALENDAR_LINKS.md`.
- `calendarLink.guide.*.step*`: menu names in quotes are the university system's own words (Czech, Polish, Hungarian) and stay
  as written in every language; only the sentence around them is translated. Hungarian Neptun steps drop the English names.
- "Keychain" uses Apple's names: sk "kľúčenka", cs "klíčenka", pl "pęk kluczy", hu "kulcskarika", ro "breloc de chei",
  de "Schlüsselbund", fr "trousseau", uk "в’язка ключів", sr "привезак кључева", ja "キーチェーン", zh "钥匙串" (check on a device).

### MAIS grades and exams after sign-in (2027-01-01)
2 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `mais.error.maintenance` (MAIS shows a
maintenance page) and `mais.notice.withoutLetter` (plural: subjects finished without an A–FX letter, for example only
"absolvované", are not imported as grades). Slovak and Czech avoid the gendered "absolvoval/a" by naming the result
("iba absolvovanie", "jen absolvování").

### EduPage connection, app layer (2027-01-01)
88 new keys (`edupage.*` screens, `edupage.problem.*`, `edupage.error.unreachable`, `import.school.header`, `import.school.footer`),
model-authored for 11 languages (`sr-Latn` derived), all `needs_review`. See `docs/specs/SCHOOL_SYNC.md` §6.
- Slovak and Czech use "vy" and avoid past tenses that mark the user's gender (`edupage.settings.account` = "Prihlásený účet" /
  "Přihlášený účet", a noun phrase); check that this reads naturally.
- `edupage.school.prompt` (the field placeholder) is a made-up lower-case example per language ("mojaskola", "mojeskola", …), never a
  real school.
- "Beta" (`edupage.beta`) is a badge: keep it one short word.
- Longest buttons to check on a device: `edupage.photoInstead`, `edupage.preview.signIn` (Slovak and German first).

### Grades into the own timetable, MAIS details cap (2027-01-01)
2 new keys, model-authored for 11 languages (`sr-Latn` derived), all `needs_review`: `schoolSync.error.ownTimetable` (an answer
with lessons cannot go into a timetable the student made) and `mais.notice.waiting` (plural: more new grades than one refresh reads;
the rest come next time). Slovak "many" (`Ďalšej %lld známky…`) is only used for fractions; check the other forms.

### MAIS app layer (2027-01-01)
55 new `mais.*` keys (the MAIS page, the timetable and sign-in sheets, subjects, dialogs), model-authored for 11 languages
(`sr-Latn` derived), all `needs_review`. Slovak and Czech first (polite, gender-neutral: "termíny skúšok, ktoré máte zapísané").
Polish and Romanian keep bracketed endings ("zapisany(-a)", "înscris(ă)"); rephrase if the reviewer prefers. Longest in de, pl, ro,
uk, sr: `mais.signOut.message`, `mais.how.signIn`, `mais.error.save` and the Sign Out dialog buttons.

### Slovak and Czech pass over the school connection texts (2027-01-02)
Values only, state stays `needs_review`: 71 Slovak and 68 Czech string units in `edupage.*`, `mais.*`, `ais.*`, `calendarLink.*`,
`schoolSync.*`, `import.calendar.single.*` and `share.preview.exams` / `share.preview.replace.message` rewritten by the model for
natural wording, one term per thing and gender-neutral "vy" sentences. Terms: `docs/localization/GLOSSARY_SCHOOL.md`.
Still model-authored, not native-checked: the owner reviews Slovak first.

### Bakaláři public timetable, core (2027-01-02)
14 new keys (`bakalari.error.*`, `bakalari.notAffiliated`, `bakalari.preview.leftOut`), model-authored for 11 languages
(`sr-Latn` derived), all `needs_review`. See `docs/specs/SCHOOL_SYNC_BAKALARI.md` §5.
- Czech and Slovak use "vy" and "prosím", and no past tense that marks the user's gender. Czech inflects the system's name
  ("v Bakalářích", "Bakaláři poslali"), as Czech pupils say it; Slovak keeps "v systéme Bakaláři". Check that both read naturally.
- Keep "BAKALÁŘI software s.r.o." exactly (the vendor's company name) and "https".
- `bakalari.preview.leftOut` counts lessons ("hodina", "órát", "lekcja"), not items; Czech/Slovak "many" is only used for fractions.

### Bakaláři public timetable, iPhone screens (2027-01-02)
31 new keys (the connect sheet: towns, schools, typed address, How It Works, preview, the "not this way" pages; Settings › School
Connection › Bakaláři; Remove; the import alert), model-authored for 11 languages (`sr-Latn` derived), all `needs_review`.
`import.school.footer` now names EduPage and Bakaláři (English changed; all 12 languages rewritten). `sr-Latn` of
`bakalari.error.notPublished` and `bakalari.error.tooLarge` re-derived: it had kept the text from before the import offer.
- Glossary terms: "propojení" / "prepojenie", "Propojit s Bakaláři" / "Prepojiť s Bakaláři", "Vymazať" (Slovak delete).
  Czech inflects the name ("z Bakalářů", "kontroluje Bakaláře"); check "Propojit s Bakaláři" and "Odebrat propojení s Bakaláři"
  (instrumental "s Bakaláři" is the plural form Czech uses for the system).
- `bakalari.town.header` is "Obce" in cs/sk (the vendor's finder lists municipalities, towns and villages alike).
- `bakalari.address.prompt` is an invented example address ending in `.example`; translators changed only "school".
- 2027-01-02, after the sk/cs read-through on main: Bakaláři sk/cs texts follow `GLOSSARY_SCHOOL.md` ("Odstranit propojení",
  "co jste upravili", "Co jste přidali sami, zůstane." / "Čo ste pridali sami, zostane.", "propojení vytvořte znovu"); Slovak says
  "so systémom Bakaláři". New: the class question (`bakalari.classQuestion.*`, `bakalari.problem.classChanged`) and
  `bakalari.error.flush` / `edupage.error.flush` (the device could not save; nothing was connected).

### ПС-Розклад (Ukrainian university timetables), core (2027-01-02)
15 new keys (`rozklad.error.*`, `rozklad.notice.noTime`, `rozklad.notice.leftOut`, `rozklad.notAffiliated`), model-authored for 11
languages (`sr-Latn` derived), all `needs_review`. See `docs/specs/SCHOOL_SYNC_ROZKLAD.md` §5.
- Ukrainian first: polite plural ("Перевірте", "виберіть"), no past tense that marks the user's gender; a university lesson is
  "заняття" (1/2 заняття, 5 занять). Keep "ПП «Політек-СОФТ»" and "ПС-Розклад" exactly; other languages write them in Latin
  ("Politek-SOFT (PS-Rozklad)").
- The notices count lessons ("hodina", "lekcja", "óra", "Lehrveranstaltung", "cours"); Czech/Slovak "many" is only used for fractions.
- "Group" is the study group (академічна група); zh-Hans uses 班级, check that it reads right for a university.

### Optivum public plan (Polish schools), core (2027-01-02)
18 new keys (`optivum.error.*`, `optivum.notAffiliated`, `optivum.preview.*`), model-authored for 11 languages (`sr-Latn`
derived), all `needs_review`. See `docs/specs/SCHOOL_SYNC_OPTIVUM.md` §5.
- Polish first: it is the language of the users. It follows the app's Polish form ("Wybierz", "spróbuj", "Twoje"); "godzina
  lekcyjna" for a period. Check that "tygodnie naprzemienne" is what pupils call alternating weeks.
- Czech and Slovak use "vy" and "prosím"; "ste vybrali" / "jste vybrali" is plural, so it does not mark the user's gender.
- Keep "VULCAN" in capitals, "Optivum", "http", "https", "/plan/" and "index.html" exactly.
- `optivum.preview.leftOut` reuses the Bakaláři wording (same English). `optivum.preview.sharedPeriod` counts lessons and is
  always at least 2 in practice.
- `validFrom` and `generated` take a date formatted by the app; Hungarian avoids a suffix on the date ("kezdete: %@").
### Optivum public plan, iPhone layer (2027-01-02)
30 new keys (`optivum.name`, `.offer`, `.address.*`, `.howItWorks.*`, `.groups.answerAll`, `.preview.footer`, `.problem.*`,
`.eduPage.message`, `.settings.*`, `.groupsQuestion.title`, `.question.footer`, `.remove.*`, `.error.flush`, `.error.save`,
`.suspicious.title`, `.import.connected.*`), model-authored for 11 languages (`sr-Latn` derived), all `needs_review`.
- Polish first: informal "Ty" as the app's Polish ("Wybierz", "Twoje"), "klasa"/"oddział" as the pages write them, "Ustawienia ›
  Połączenie ze szkołą" as the existing keys. `optivum.remove.message` avoids a gendered past tense ("To, co dodajesz samodzielnie").
- sk/cs follow `GLOSSARY_SCHOOL.md` ("Prepojiť s rozvrhom Optivum", "Odstrániť prepojenie", "Vymazať hodiny", "Čo ste pridali sami, zostane.").
- Keep "Plan lekcji Optivum" (the program's Polish name), "EduPage", "/plan/", "index.html", "https" exactly;
  `optivum.address.prompt` is the invented `school.example/plan` in every language.
### ПС-Розклад, iPhone layer (2027-01-02)
38 new keys (`rozklad.name`, `.offer`, `.address.*`, `.howItWorks.*`, `.group.*`, `.subgroups.*`, `.preview.*`, `.problem.*`,
`.error.flush`, `.error.save`, `.suspicious.title`, `.settings.*`, `.rename.*`, `.remove.*`, `.import.connected.*`), model-authored for
11 languages (`sr-Latn` derived), all `needs_review`.
- Ukrainian: polite plural, "заняття" for a university lesson, "Підключення до закладу" for Settings › School Connection (as the
  existing keys), "підключення" for the connection. Please check "Підгрупи та потоки" (subgroups and streams) and the rename question.
- sk/cs follow `GLOSSARY_SCHOOL.md` ("Prepojiť s PS-Rozklad", "Odstrániť prepojenie", "Čo ste pridali sami, zostane.").
- `rozklad.group.more` counts the groups shown (always 100 today); every plural form carries the number.
- `rozklad.address.prompt` is the invented `rozklad.university.example` in every language.

### Škola OnLine (Czech schools, Beta, signed in), core (2027-01-02)
18 new keys (`skolaonline.error.*`, `skolaonline.notice.noTime`, `skolaonline.notice.leftOut`, `skolaonline.notice.cancelledGuessed`, `skolaonline.status.noLessons`,
`skolaonline.beta.notice`, `skolaonline.notAffiliated`, `skolaonline.signIn.where`), model-authored for 11 languages (`sr-Latn`
derived), all `needs_review`. See `docs/specs/SCHOOL_SYNC_SKOLAONLINE.md` §6.
- Czech first, then Slovak: polite plural ("Přihlaste se", "vyberte"), glossary words (přihlásit se, propojení, hodina, žák);
  "Škola OnLine" is feminine in Czech and Slovak ("odhlásila", "neodpověděla"). Keep "Škola OnLine", "BAKALÁŘI software s.r.o."
  and the host `aplikace.skolaonline.cz` exactly.
- The Beta notice must keep all three parts: built from the vendor's public interface description, not tested with a real
  account, may stop working if the vendor changes its sign-in.
- Lessons are school lessons ("hodina", "lekcja", "óra", "Stunde", "cours", "урок", "час").

### Online lesson link (2027-01-02)
1 new key, `timetable.detail.onlineLesson` ("Online Lesson": the lesson detail row with the meeting link a school connection gave),
model-authored for 11 languages (`sr-Latn` derived), all `needs_review`.
- sk and cs "Online hodina", uk "Онлайн-заняття" (university lesson). Please check that the word fits a row label
  next to a web address.
