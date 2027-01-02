# Tabula for Android: porting contract

A 1:1 native port of the iOS app (`App/`, `Packages/`, `WidgetExtension/`, `WatchApp/`) to Kotlin and Jetpack Compose.
The Swift code is the spec. Same features, layout, texts, defaults, edge cases and file formats. When Swift and
`docs/specs/` disagree, follow the Swift code and add a line to "Deviations". Never change anything outside `android/`.

## Decisions (human, 2026-12-25)
- `minSdk 31`, application ID `sk.simondev.tabula`. Work stays on local branch `android-port`; nothing is pushed.
- Look: the iOS look (grouped lists, glass bars, sheets, wheels), NOT Material. No Material dependency on the phone.
- iCloud sync becomes a private Google Drive app-data folder. It needs an OAuth client the human creates later; until
  then the sync screen says honestly that it is not available. Backup files stay compatible with iOS.
- SF Pro and SF Symbols may only ship on Apple platforms. We ship Inter (OFL) and our own vector icons.

## Modules
| Module | Ports | Kind |
|---|---|---|
| `:core` `sk.simondev.tabula.core.<folder>` | `TimetableCore/<Folder>` and its tests | JVM |
| `:logic` `sk.simondev.tabula.logic.<folder>` | the files of `TimetableUI` without SwiftUI/UIKit, and their tests | JVM |
| `:l10n` | generated from `Resources/Localizable.xcstrings` | Android |
| `:design` `sk.simondev.tabula.design` | Theme, shared controls, iOS-style components, icons | Compose |
| `:app` `sk.simondev.tabula.<folder>` | `App/Sources/<Folder>`, widgets, live updates | app |
| `:wear` `sk.simondev.tabula.wear` | `WatchApp/` | Wear OS app |

One Kotlin file per Swift file, same file and type names, so both sides stay easy to compare.
Keep the why-comments that still apply; drop Apple API notes and phase history.

## Swift to Kotlin
| Swift | Kotlin |
|---|---|
| value `struct` | `data class` with `val`s, changed through `copy` |
| `enum` with payload | `sealed interface` |
| open vocabulary (keeps unknown raw values) | same semantics: unknown values survive decode and encode |
| `Date` | `java.time.Instant` (milliseconds on the wire) |
| `TimeZone` | `java.time.ZoneId` |
| `UUID` | `java.util.UUID`; JSON text is UPPERCASE as in Swift |
| typed `throws` | an exception class per Swift error type |
| `@Observable` model | class with Compose `mutableStateOf` in `:app`; plain classes in `:logic` |
| `Task`, `async` | coroutines; main thread = `Dispatchers.Main.immediate` |
| ICU date formats | the interface in `:logic` Formatting: `android.icu` in the app, `icu4j` in tests |
| `LocalizedText`, `String(localized:)` | the iOS catalog key through `context.l10n("key", args)`; never a literal text |

### Core types (`:core`), decided in stage 1
Names stay Swift's, including lowerCamel enum constants and static members (`EntityType.lesson`, `LessonType.lab`,
`ColorValue.white`, `LocalDate.earliest`). Union cases are nested classes with a capital: `.period(id, span: 2)` →
`LessonSlot.Period(id, span = 2)`, `.none` → `RotationScheme.None`.

| Swift | Kotlin |
|---|---|
| `Lesson.ID` | `EntityID<Lesson>` (value class, `.uuid`, `.uuidString`); `EntityID.parse("…")`; new: `ids.next()` |
| `uuid.uuidString`, `UUID(uuidString:)` | `uuid.uuidString`, `parseUUID(s)` (`model.EntityID.kt`). Never `UUID.toString()`, `UUID.fromString`, `UUID.compareTo` for data |
| failable `init?` | a companion function that returns null: `LocalDate.of(y, m, d)`, `LocalDate.parse("2026-10-06")`, `LocalDate.ofDays(n)`, `LocalTime.of(8, 0)`, `LocalTime.of(minuteOfDay)`, `LocalTime.parse("08:00")`, `Weekday.of(1)`, `Weekday.ofFoundation(1)`, `ColorValue.of("#E53935")`, `HLCTimestamp.parse(s)`, `CalendarContext.of("Europe/Bratislava", Weekday.monday)` |
| `LocalDate`, `LocalTime`, `LocalDateTime`, `Weekday`, `ISOWeek`, `LocalDateRange` | our own types in `core.calendar` (saturating arithmetic, minute precision); `.java` gives the `java.time` value for formatters, `LocalDate.of(javaDate)` the way back. `month` is an Int 1…12 |
| `date.adding(days: 1)`, `a.days(to: b)`, `range.contains(d)` | `date.adding(days = 1)`, `a.days(to = b)`, `d in range`; `range.days` is a lazy `Sequence` |
| `Date`, `DateInterval`, `TimeInterval` | `Instant`, `core.calendar.DateInterval`, `Double` seconds |
| `TimeZone(identifier:)` | `timeZone("…"): ZoneId?` |
| `Int` | `Int` (32-bit; a larger stored number is a `DecodingError`); `Int64` → `Long`, `UInt32`/`UInt64` → `UInt`/`ULong` |
| `Data` | `ByteArray` in functions, `support.Data` (value equality) in data-class fields |
| changing a struct | `lesson.copy(room = "101")`; nested: `db.copy(lessons = db.lessons.map { … })` |
| `mutating func setX(_:)` | `withX(…)` returning the copy (`withAbsenceSettings`, `withFields`, `withTracked`) |
| `inout ids`, `inout clock` | stateful objects passed along: `IDGenerator`, `TimestampClock` |
| `EntityMeta` | data class; `EntityMeta.created(at = clock.tick(now))`; never edit clocks by hand, go through `MutationStamper` |
| `SyncEntity` (`E.entityType`) | interface with `id`, `meta`, `entityType`, `isDeleted`, `withMeta`; the static side is the companion, a `SyncEntityType<E>` |
| open vocabulary | value class with `rawValue`, `isKnown`, `effective`; `LessonType("colloquium")`, `LessonType.knownValues` |
| closed `enum: String` | `enum class`; `name` is the raw value, `entries` = `allCases` |
| `Codable` | `toJSON(): JSONValue` and a companion `JSONDecodable<T>` (`fromJSON`). Helpers in `support/CodingSupport.kt`: `jsonObject("id" to id, …)` (omits nulls, sorts sets), `json.need("id", EntityID.json())`, `json.opt("notes", Decode.string)`, `Decode.list(…)`. No `@Serializable` |
| `TabulaJSON.makeEncoder().encode(x)` | `TabulaJSON.encode(x)` (`ByteArray`), `encodeToString(x)`; `pretty = true` for backups |
| `makeDecoder().decode(T.self, from:)`, `decodeUntrusted` | `TabulaJSON.decode(T, bytes)`; checks the nesting depth always |
| `JSONValue` | `JSONValue.Null/Bool/Integer/Real/Text/Array/Object`; `.double` = `Real`, `.string` = `Text` |
| `String <`, `strings.sorted()` | `compareScalars(a, b)`, `strings.sortedByScalars()` wherever the order is persisted, hashed or shared |
| `PaddedNumber` | `padStart(n, '0')` |
| `LocalizedArgument.string/.text` | `LocalizedArgument.Text/.Localized` (`Integer`, `Date`, `Time` as is) |
| `Conflict(kind:date:occurrenceIDs:)` | `Conflict.of(kind, date, ids)` (sorts the IDs) |
| `AbsenceCounter.maxAllowance` | `AbsenceSettings.maxAllowance` |
| `Range<Int>` of minutes (`StudyDay`) | `MinuteSpan(start, end)` in `core.study` |
| `StudySessions.openCount(of:in:)` | `StudySessions.open(examID, database).size` |
| `StudyPlanDraft(exam:…)`, `draft.options.minutes = 60` | `StudyPlanDraft.of(…)`, `draft.copy(options = draft.options.copy(minutes = 60))` |
| `ReminderOverride.studySession(minutes:)`, `draft.remindsAtSessionStart = on` | `studySessionReminder(minutes)`, `draft.withReminderAtSessionStart(on)` |
| `GradeDraft(grade:…)`, `GradeDraft(newOn:…)`, `setSubject(_:)` | `GradeDraft.of(…)`, `GradeDraft.new(…)`, `withSubject(…)`; the package is `logic.grades` |
| `subject.credits` (get, set), `SubjectDraft(subject:formatter:)`, `AISConnection.carryingCredits` | `subject.credits` and `subject.withCredits(…)` (`core.schedule`, import them), `SubjectDraft.of(subject, formatter)`, `AISSnapshot.carryingCredits` (no AIS connection in the app yet) |
| `db.validate()`, `task.nextOccurrence(…)`, `rule.nextDate(after:)`, `settings.absenceSettings`, `color.preferredTextColor` | extension functions/properties with the same names: import them |
| repository (`actor`, `async`) | `@Synchronized` blocking functions on `java.io.File`; call them on `Dispatchers.IO` |
| `HybridLogicalClock` (`inout`) | mutable class, one thread only; `HybridLogicalClock.withRandomNode()`, `clock.copy()`; persist with `TabulaJSON.encode(clock)` |
| `MutationStamper.stamp(old:new:clock:now:)` | `MutationStamper.stamp(old, new, clock, now)`; same for `delete`, `restore` |
| errors (`BackupArchiveError.notABackup`) | subclasses of a sealed exception: `catch (e: BackupArchiveError.NotABackup)`; payloads are properties |
| `String.compare(options: .numeric)`, `sorted { a < b }` of school names | `compareNumeric(a, b, ignoreCase)`, `compareCanonical` / `thenByCanonical` (NFC, as `String <`); `compareScalars` stays for what was ported before |
| `SchoolSnapshot`, `SchoolSyncPlanner`, `ICSSchoolCalendar`, `CalendarLink*` | `core.schoolsync`; `EduPage*` → `core.edupage`, `MAIS*` → `core.mais`, `AiS2`, `UIS`, `AIS*` → `core.ais`, `Bakalari*` → `core.bakalari`, `Optivum*` → `core.optivum`, `Rozklad*` → `core.rozklad`; addresses are `String`s |
| `BakalariSchool(address:)`, `BakalariPage(answer:kind:today:)`, `BakalariTimetable(permanent:)` | `BakalariSchool.of(…)`, `BakalariPage.read(…)`, `BakalariTimetable(permanent)` (throws); `WeekAnchor.week` and `Town.schoolCount` are `Long` |
| `OptivumSchool(address:)`, `OptivumClassList(answer:)`, `OptivumClassPage(answer:)`, `OptivumTimetable(page:)`, `following(url)` | `OptivumSchool.of(…)`, `OptivumClassList.read(…)`, `OptivumClassPage.read(…)`, `OptivumTimetable(page)` (throws), `following(Outcome.Redirect)` |
| `RozkladUniversity(address:)`, `RozkladLessons(answer:)`, `RozkladGroup.list(answer:)`, `following(url)`, `Misuse.requestDoesNotMatch` | `RozkladUniversity.of(…)`, `RozkladLessons.read(…)`, `RozkladGroup.list(answer)`, `following(Outcome.Redirect)`, `Misuse.RequestDoesNotMatch` |
| `OnlineLessonLink.url(_:)` | `OnlineLessonLink.validated(…)`: addresses are `String`s |
| `SchoolAddress`, `SchoolHTML` (shared by Bakaláři and Optivum) | the same in `core.schoolsync`; `SchoolURL` beside them reads an address as Foundation's `URL` and `URLComponents` do |
| `connection.record(…)`, `pacing.didStart(…)`, `EduPageFlow` (`mutating`) | return the new value: `Recorded(connection, asksUser)`, the next `AISPacing`, `EduPageFlow.Next(flow, requests)`. `MAISTimetableFlow`, `MAISStudentFlow` and `MAISStudentAccess` are stateful classes |
| `SchoolSyncPlanner.plan(…, into: own)`, `.applySchoolSync(…, into: own)` | `SchoolSyncPlanner.planInto(own, …)`, `applySchoolSyncInto(own, …)`: own names, because Kotlin does not ask for `into` and a call without it would mean the connection's own timetable, or `replacing` (which deletes the student's) |
| `EduPageFlow`, `CalendarLinkGuide`, `DatabaseMutation.applySchoolSync` | `logic.schoolsync` |
| `URLError` in `CalendarLinkPolicy` | `CalendarLinkPolicy.TransportError` (`tooLarge`, `cancelled`, `other`): the app maps its exceptions to it |
| `CalendarSingleChoices` (`mutating`) | returns the new value: `choosing(choice, at)`, `choosingAll(choice, suggested)`, `stepping(at, by)`, `showingAll()` |
| `ICSImportResult.payload(choices:)`, `.draft`, `.exams(_:into:of:…)`, `.examSubject` | extension functions `payload(choices)`, `draft(choices)`; `calendarExams(shared, into, database, …)`; `ExamSubjects.index` |
| `FoundationFileSystem`, `databaseURL` | `DiskFileSystem`, `databaseFile` |
| `FirstSyncChoice.useICloud`, `CloudSyncStatus.iCloudDataDeleted` | `useCloud`, `CloudDataDeleted` |

Texts that name Apple things ("iCloud", "iPhone", "Siri") get Android wording in `android/l10n/overrides/<area>/<lang>.json`
for ALL 13 languages, then `py -3 android/tools/xcstrings_to_android.py`. Never edit generated files.

## Apple feature to Android feature
| iOS | Android |
|---|---|
| Notifications, 64-slot rolling plan | same planner; exact alarms (`AlarmManager`) that post notifications, re-armed after reboot, update, time or zone change |
| Time Sensitive | channel with high importance; "Priority"/Do Not Disturb wording instead of Focus |
| AlarmKit loud alarm | `setAlarmClock` + full-screen alarm notification on the alarm audio stream, with Done and Snooze |
| Live Activities, Dynamic Island | Android 16 Live Updates (promoted ongoing notification with progress); plain ongoing notification on 12 to 15. Name: "Live updates" |
| WidgetKit | Glance widgets, same four widgets, sizes and content |
| App Shortcuts, Siri | launcher app shortcuts, same actions |
| Vision OCR | ML Kit text recognition on the device (Latin, Japanese and Chinese models; no Cyrillic model exists, say so honestly) |
| VisionKit document camera | "Take Photo" with the phone's camera app (owner decision 2026-12-31: no Google document scanner, it runs in Play services and we cannot say what it reports) |
| Apple Intelligence normaliser | not available: the deterministic parser runs alone, the AI rows show the "not available on this device" state |
| iCloud / CKSyncEngine | Google Drive app-data folder behind the same transport seam (`CloudSync` in core) |
| Share sheet, Files, Photos picker, QuickLook | Android share sheet, document picker, photo picker, `ACTION_VIEW` |
| Universal links | App Links with the same domain and paths |
| Focus filter, "Silence the whole iPhone" steps | "Silence This Phone": Do Not Disturb by a rule of our own (`PhoneSilence`) |
| Control Centre control "Add Homework" | Quick Settings tile (`AddHomeworkTileService`) |
| Settings > App | Android app settings, notification channel settings |
| WatchConnectivity | Wearable Data Layer |

## Adding a screen (`:app`)
The shell (`appshell`, `environment`, `routing`, `state`) is done; a feature fills only its own folder. `App/Sources/Import` is `imports` here
(`import` is a keyword); every other folder has the Swift name in lower case.
1. Port `<Feature>RootView.kt` etc. over the placeholder. Read state with `val model = appModel`, `appNavigation`, `LocalServices.current.reminders`;
   change data only with `model.apply(DatabaseMutation.…)`; texts from the core with `model.renderer`, dates with `model.formatter`.
2. Add the routes to `<Feature>Routes.kt`, ids and placements as in Swift: `AppRoute("tasks.editor", RoutePlacement.Sheet(AppTab.tasks)) { … }`.
   `.presentationDetents` of a screen shown by a route: `RoutePlacement.Sheet(tab, listOf(Detent.Medium, Detent.Large))`. The registry, `shot.sh`,
   deep links (`tasks.detail`, `exams.detail`, `tasks.editor-new`) and `EditorPresentation` find it by id; nothing else to register.
3. A tab root with sheets calls `ClosesForDeepLink { sheet = null }`; an editor or recorder with unsaved work calls `ProtectsUnsavedWork(dirty)`.
4. A service that follows the data (reminders, widgets, sync, attachment cleanup) is a class created in `AppServices`, which calls
   `model.observe { change -> … }` in its `init`. Device-local state goes to `model.environment.preferences`, files next to the store to
   `model.environment.storeDirectory`; both are throwaway in seed runs. Nothing may reach the system when `model.environment.seed != null`
   (except reminders with `launchOptions.liveReminders`).
5. A receiver or worker gets the services with `(context.applicationContext as TabulaApplication).services` and calls `model.load()` first.
6. Placeholder types to delete once `:logic` has them: `tasks.TaskSegment`.
Look: `THEMES="light dark ax" bash android/tools/shot.sh <out> <id>@<seed>` then `compare.py`. An unknown id shows the normal shell (and logs it).

## Proof
- Port the Swift tests with the code: same names, same cases, same expected values. Do not weaken or skip one; if a case
  cannot apply on Android, list it in your report with the reason.
- `android/golden/` holds output of the real Swift engine (`android/tools/golden`). JSON, share text and plans must match.
- UI: compare with the iOS screenshots at the same seed, language, theme and size. `android/tools/shot.sh` takes them on
  the `Tabula_Ref` emulator, which has the iPhone's 1320x2868 at 3x. References: `android/reference-ios/screenshots`
  (current) and `docs/ux-review/screens` (older, more screens; the Swift code wins).
- A report without command output is not accepted. Say plainly what is not done or not checked.

## Builds
`bash android/gw <tasks>` (right JDK, at most two builds at once on this PC; it waits for a free slot). Build only the
modules you changed. Do not start more daemons, do not raise memory, do not stop programs you did not start.
Every new dependency needs a permissive licence, a line in "Dependencies" and a real reason.

## Dependencies
AndroidX (with Wear Compose, complications, Tiles/ProtoLayout and concurrent-futures on the watch), kotlinx (serialization, coroutines), ML Kit, Play services: platform equivalents of Apple frameworks.
Haze (Apache-2.0): real-time glass. Shapes and fonts, not code: Lucide symbols (ISC), Inter, Open Runde, JetBrains Mono (OFL). ZXing core (Apache-2.0): QR drawing. JUnit: tests only. icu4j (Unicode/ICU licence): tests only, stands in for `android.icu`.

## Deviations
(Each: what differs, why, what the user sees.)
- Symbols: bell, calendar, person, graduation cap, backpack, map pin, stethoscope, checklist, books and clipboard (with their filled and
  badge variants) are Lucide shapes (ISC) and look different from iOS on purpose: our earlier drawings came too close to Apple's artwork.
- Core numbers: Swift `Int` is 64-bit, ours 32-bit. A backup holding a number beyond ±2 147 483 647 in an `Int` field (only
  possible in crafted files) is refused as damaged instead of imported.
- Core strings: Swift treats precomposed and decomposed accents (é, e + ´) as equal, Kotlin compares the characters. An edit
  that only changes this form counts as an edit here. The stored bytes are kept as they are on both.
- Repository: Android usually forbids hard links, so each save writes the backup as a copy (one more file write).
- `cloudsync.json` (sync bookkeeping, never exchanged) is written with our JSON rules; iOS uses other date and data forms.
- Calendar import: the reader has the same work limit as iOS but does not look at coroutine cancellation (`:core` has no coroutines).
- Reminders carry their kind (`ReminderUserInfo.target`, `filterCriteria`) as on iOS, but nothing reads it: Android has no Focus filter.
- Package names: `TimetableCore/Import` is `core.imports` and `TimetableUI/Import` is `logic.imports` (`import` is a Kotlin keyword).
- Import: recognised text is normalised to NFC first, so results equal Swift's canonical string equality.
- Calendar import (`ICS*.kt`): names and rooms are stored in NFC (Swift keeps the file's form of an accent). `TZID=EST`, `MST`, `HST`, `PST`, `CST`,
  `IST` get a named zone with Foundation's offset, because `java.time` does not know them; "BST" stays unknown (Bangladesh or Britain),
  with the "unknown time zone" notice. A link's host follows the "Web links" rule below.
- `HolidayLookupModel`: Swift's `mutating` functions return the new model (`selectingCountry`, `selectingRegion`, `receivingRegions`, `toggling`);
  `finding()` and `receiving(…)` return `Step(model, requests)`. Send `requests` and call `receiving` again until they are empty.
- Debug screens: only `debug-developer`, `launch` and `debug.design` exist. `DebugScreen` (Phase 0) shows nothing but probes of Apple
  frameworks (App Group, String Catalogs, macros, Vision, Foundation Models, AlarmKit, App Intents), so it has no Android version.
- Onboarding: the typed minutes are stored while typing (iOS: when the field loses the focus), always inside the allowed range.
- Date, number and size texts: iOS 26 patterns are built in for every region (`ApplePatterns.kt`), so they equal iOS where the phone's ICU is
  recent (`tools/format-check.sh` compares the emulator with Swift). In a region other than the language's own ("en-CA", "de-CH"), the am/pm
  texts, digit separators and lists are the phone's.
  Kept differences: Japanese "12 KB" / "1 バイト" (iOS "12 kB", "1バイト"), no spaces round the dash of a Polish 12-hour range over noon.
  Android 12 (ICU 69) also writes Hungarian 1234 as "1 234", Serbian 12-hour times with "пре подне", and other space characters.
- Reminder health: without exact alarms (Android 12) the Notifications row warns that reminders can be some minutes late; iOS has no such state.
- Web links: a host that Java would change silently ("ß" to "ss") is refused instead of opened as another site.
- `StrandedStoreMigration` does not exist here (there is only one store). `SampleContentRecord.stamps` is never missing.
- Demo and sample tables also exist in release builds (iOS strips the translations there).
- Sync: Drive cannot refuse an outdated write, so each phone writes one file of its own and merges the others' (`CloudSyncEngine`); iCloud
  has one record per item. The two clouds never meet. Drive has no silent push without a server: in the background a job syncs once after the
  app was left and then every hour. The settings have a "Sign In to Google" button while no account is chosen (iOS uses the system's account).
- Sync identity (clock node, ledger) belongs to one phone: it is not backed up, and is made anew when the random name of this installation
  (`no_backup/device-id`) differs from the one noted with it (`DeviceIdentity`). A tool that copies the whole app folder, `no_backup` too, is not noticed. A restored phone is therefore asked the first-sync question again.
- Android's cloud backup runs only where it is end-to-end encrypted (the phone has a screen lock); a transfer from phone to phone always works.
- Android's cloud backup leaves attachments and the automatic archives out (it stops for the whole app above 25 MB); a restored attachment
  says "Not available on this device". A transfer from phone to phone takes them along.
- Attachments: "Preview" opens another app (or the share sheet when none fits), Android has no built-in Quick Look. A recording stops when
  the app leaves the screen (Android would record silence).
- `ShareError`: the localized text is `.text` (`.message` belongs to `Throwable`).
- Widgets: the snapshot builder uses the plain size check (encode, trim, encode again); iOS counts bytes to save encodes. Same result.
- Widgets: `localeID` is a language tag (`sk-SK`). The watch gets the snapshot bytes as one data item.
- Loud alarms: task and exam alarms always offer Done (iOS only when its build has App Intents). `IntentHost` is not needed: receivers run
  in the app's process after `TabulaApplication.onCreate`.
- Live updates: the running ones are stored as JSON (`LiveActivityExisting.json`), because a posted notification cannot be read back.
- Photo import: ML Kit reads Latin, Japanese and Chinese (the model of the app's language first; others when the weekdays call for them), not Cyrillic; the
  capture screen says so. Android repairs a misread weekday and warns when lessons have no day (`WeekdayRepair.kt`, `docs/IMPORT_EVAL.md`); iOS does not.
- PDF export: digits are the font's plain ones (not tabular), because a PDF reader cannot copy or search the tabular glyphs. The image export keeps them.
- "Take Photo" is hidden without a camera app. The page is not straightened as by Apple's scanner. Android asks for the camera permission, because
  the app declares it for QR codes. The photo is one file in the cache, deleted once read or at the next start. When Android
  ends Tabula while the camera or file picker is open, the import page is closed on return, as with "Choose File".
- Share: the message and the link are one text, because the Android share sheet has no separate fields.
- Export: after "Export" a dialog offers Share or Save as File (the Android share sheet has no "Save to Files"). Shared files stay in the
  cache for an hour, because Android does not tell when the other app has finished reading; the next start of the app deletes them. A file
  that was not shared goes with the sheet or the next export.

- Reminders: Android keeps no pending requests for an app, so `ReminderSchedule` does (device-only preferences, not in backups) and arms two system
  alarms, for the next notification and the next loud alarm. One that comes late (phone off, clock moved) is still shown on its day, a lesson's only
  within 10 minutes; a late loud alarm becomes a notification. After a reboot reminders come back once the phone was unlocked (no direct boot).
- Loud alarms stop by themselves after 10 minutes and stay as a notification.
- Widgets: a one-row or one-cell Home Screen widget takes the place of the Lock Screen sizes (and is Pro like them); higher cells show more rows.
  Texts use the system font: a launcher cannot load ours. While a countdown shows, the minutes and the bar move once a minute, only with the screen on.
- Live updates: Android draws the notification, so there is no "NOW" marker; the chip shows the minutes left, or the time when that is too long.
- "What's Next?" answers in a dialog over the Home Screen (iOS: Siri's dialog); the caption texts are the same.
## Watch (Wear OS)
- Look: a round screen, so the title and the time are centred, the unit word of the countdown sits beside the value (it wraps under it when
  it does not fit) and a long room, or any room on a small screen, goes under the lesson name. From 1.15x text the name has its own line.
- Ambient mode (Wear OS 6): no seconds, fills, badges or progress bar. Wear OS 3 to 5 show the system's own dimmed picture.
- Complications: one data source with short text, ranged value (the lesson's remaining time) and long text, for the Apple families circular,
  corner, rectangular and inline. The ring moves only from Android 13 (Wear OS 4). Wear OS draws no curved corner line.
- Smart Stack: a tile (the rectangle's three lines). Wear OS tiles are ordered by the user, so there is no relevance score. Its countdown
  counts from Wear OS 4; after an hour or more it reads whole minutes ("90 min left", not "1 h 30 min"). The tile picker shows the app icon.
- The live countdown in a complication is written by the watch face, in the watch's language, not the app's.
- Not standalone (`com.google.android.wearable.standalone` false), as the Apple Watch app: it only shows what the phone sends.
- Shared with `:wear` and therefore moved: `IcuTextFormats` and the launcher icon are in `:design` (minSdk 30), `WidgetPreviewSample` in `:logic`.
- Shell: changing Android's "Display size" recreates the activity (Compose keeps old measurements otherwise). Saved data stays, an open sheet
  closes and an unsaved draft in it is lost. Rotation, folding, text size, theme and language keep everything open.
- Timetable: a sideways swipe that a scrolling grid already uses does not also turn the week (iOS does both).
- Share links (`https://<domain>/t`, `/c/…`) open the import screen directly. Android verifies the domain only after it serves
  `/.well-known/assetlinks.json` with the signing key; until then such links open in the browser.

## Privacy
- `privacyCheck` (`android/build.gradle.kts`) reads the merged release manifests of phone and watch and the sources, before every release build and app
  test. It fails on any component or permission that is not in `manifest-allowed.txt`, on Google's `datatransport`, on clear text, on a cloud
  backup without end-to-end encryption, and on code that opens a connection without `TabulaConnection` or reads `ANDROID_ID`. After a library
  update: find out what a new entry does and sends before you add it.
- ML Kit would send Google usage data with a per-installation ID through `datatransport`. The manifest removes its three components; then
  the transport finds no backend and drops each event before storing it (logcat: "Transport backend 'cct' is not registered"). Google does not document
  this, so check that logcat line and one photo import again after an ML Kit update, with a release build. R8 once
  removed ML Kit's constructors and only release builds crashed: `registrarCheck` now fails such a build.
- New secrets, sessions and connection files go to `noBackupFilesDir`: Android never copies it, neither to the cloud nor to a new phone.
- iOS only: `CloudFailure` (CloudKit's error codes); Drive has its own errors. Texts Android never shows are in `LEFT_OUT` of the converter.

## Open points from the wording pass (owner: whoever ports the screen)
- Done: `health.backgroundRefresh.*` (background battery use, `ActivityManager.isBackgroundRestricted`), `health.hiddenApp.*` (force-stopped or in the locked
  private space), `settings.language.footer` and `onboarding.language.hint` (row hidden on Android 12), `reminders.permission.why` (never on Android 12, which
  has no permission prompt), `settings.import.model.*` (the same honest disabled state as iOS).
- Android system terms were written from memory: a native speaker should check them.
- Needs review in all 12 languages (machine translation, 2027-01-01): `import.calendar.link.footer`, `settings.about.privacy.online`, `system.noResults`, `system.noResults.hint`.
- Needs review in all 12 languages (machine translation, 2026-12-31): `settings.about.privacy.body`, `settings.backup.footer` (from iOS),
  `import.capture.camera`, `import.capture.message`, `onboarding.start.importPhoto.detail`,
  and the 7 days of a share code: `share.service.notFound`, `share.sheet.code.footer`, `share.sheet.footer.code`.
- Fonts and symbols are our own set (Inter, Open Runde, own drawings): SF may not ship on Android. Letters differ slightly.
- Text size: Android goes to 200 % (body 34pt), iOS to 53pt. Layouts stack from 150 %, as from iOS AX1.
- Tapping the label of a toggle row switches it too (TalkBack reads one control); on iOS only the switch reacts.
- Confirmation dialogs are a card at the bottom that always has a Cancel button.
- Submenus open inside the menu instead of next to it.

## Settings, Tasks and Exams (SCREENS-B)
Differences:
- Backup: Export writes into a document the user picks (no share sheet); tapping an automatic copy saves it as a file.
- Acknowledgments lists the bundled notices (`assets/licenses`), since Android ships third-party fonts and libraries.
- Loud alarms have no permission prompt: switching them on opens the system page for exact or full-screen alarms.
- Quick entry: "More Options" opens the full editor as a large sheet on top (the sheet cannot resize itself).

## Holidays, calendar import, quiet lessons
- Silence This Phone: a device-only switch (not in backups or sync) with a Do Not Disturb rule "Lessons". Exact alarms at the lesson boundaries switch it;
  the lessons of the next 14 days are kept beside the reminders and planned again with them. The rule is made once and then belongs to the user: we never
  change its settings, and a rule deleted or disabled in the system settings turns our switch off. Do Not Disturb ended by hand stays off until the next
  lesson. Without the access or (Android 12) exact alarms the phone is not silenced and the page says why.
  **Known limit:** after a force stop in the middle of a lesson nothing of the app runs, so Do Not Disturb stays on until the app is opened or the user
  ends it; the same after "Clear storage", which also takes the access away. A restart keeps the state until the first unlock, then it is right again.
- The access page of Android 12 and newer lists all apps; the page of one app is no public API.
- `TabulaConnection` (`:logic`) opens every connection: `HttpsFetch`, `ShareServiceClient`, `GoogleDriveTransport`. `InputStream.readNBytes` exists only from Android 13: use `readAtMost`.
- Calendar file: the file picker shows every file, because many apps and drives name no type for `.ics`. "Paste" is a normal button (Android tells the user
  that the clipboard was read). A spinner covers the page as on iOS; Back stops the download.
- One-time events (STUDENT_TOOLS §4.1): the rules are iOS's; `ics.json`, `ics-fuzz.json` and `ics-exams-fuzz.json` compare events, suggestions, payloads of several choices
  and the exams added to a timetable with the Swift engine (`run.sh ics <n> <seed> <file>` with `TABULA_ICS=<file>` for longer rounds). Calendar links keep `examKind`.
  Differences: a row is one TalkBack element that a double tap opens as a menu, besides the volume keys and the actions; "N exams are already there" is counted
  once per choice, not again while the sheet closes; the buttons scroll with the list from 150 % text size (iOS: AX1). Routes: `import.calendar-exams`, `import.calendar-only-exams`.
- `HolidayLookupView` gets `onAdd` instead of a binding to the draft. Country and region search ignores accents with `ImportText.fold`.
- "Add Homework" has no Lock Screen widget: phones with Android 12 to 16 have no such place. The tile asks to unlock first.

## School connections (`core.schoolsync`, `edupage`, `mais`, `ais`, `bakalari`, `optivum`; `logic.schoolsync`)
Derived IDs, scopes, hashes of links, group keys and plans must equal iOS byte for byte, because backups move between the two.
`android/golden/school.json` (`run.sh school`) holds snapshots, plans and databases of the Swift engine; `SchoolGoldenTests` runs the same steps. It
covers the own timetable, credits (corrected matches, typed values, totals and averages) and the signed-in MAIS pages too, with random rounds (`run.sh school <n> <seed> <file>`).
- Names from a school keep the file's form of an accent (`cleanAsWritten`), unlike the calendar import above: the IDs are made from these bytes.
  Swift still sees "ň" and "n" + "ˇ" as one text. Here a calendar lesson whose spelling changes between two reads stays the same lesson, but its
  text is written again; two spellings of one name inside one answer are two names.
- Numbers of a school: Swift's `SchoolNumber` is `swiftDouble` and `roundedInt` here.
- Into the own timetable: the names of the school and the student are compared without accents and case, so another spelling of an accent is the same
  subject here too. Only a school's own IDs (`code:…`) are compared by their characters.
- The frozen past and returning items (SCHOOL_SYNC §2): `SchoolSnapshot.departed`, `SchoolSyncCount.kept` and `keepWritten` work as in Swift, with the same JSON keys.
  Every Swift `@Test` of `PlannerPastPreviousTests` has its twin of the same name; `school.json` has the cases "Past: …", "Returning …", "Remembered records: …" and
  "Random returning …" (step `refresh`; `old` = the last answer as an app without the records saved it).
- **Regenerate after a Swift change.** Nothing ties a golden file to the Swift source it came from: a test that is equal to an old file proves nothing. After every change of the Swift
  planner (`SchoolSync/`) or of a connector, and after a merge of `main` that brings one, run `run.sh school`, `ics`, `bakalari`, `optivum` and `rozklad`, then the tests with `--rerun`.
- The app must store `snapshot.keepingUnread(previous)` as the next `previous`, never the bare answer (`CalendarLinkConnection.succeeded` does it itself).
- The university list is sorted by `java.text.Collator` of the country's language; the golden file compares the order with Foundation's.
- Answers in UTF-16 are unreadable here (Foundation reads them); no known school system sends them.
- `toString` of every type that holds a session, cookie, link, person or answer is redacted, also where Swift relies on not printing it.
- Texts: `l10n/overrides/schoolsync` replaces Apple's keychain, iCloud and Safari wording (machine translation, needs review in all languages).

### Calendar links that refresh (`logic.schoolsync.CalendarLinkSync`, `app/…/schoolsync`)
- For every connector: `SchoolConnectionStore<C>` (connection file and named secrets), `ConnectionOperations` (one at a time; a leaving operation cuts the
  running request; `steps` for a connect sheet, which stop with their caller), `SchoolSyncHost` (what the app gives), `CalendarLinkPolicy.isDue`,
  `TabulaConnection.use` (time limit, cancelling) and for the screens `ConnectionStateRows`, `SchoolRefreshStatus` (MAIS, AIS, Bakaláři), `AddOrReplaceBar`, `ReplaceTimetableAlert`,
  `MuchSmallerAnswerAlert`. Tests: `SchoolPhoneKit` (kills between writes, full disk). `HttpsFetch.get` follows redirects to other hosts: never for a
  request with a password or cookie.
- Delete Lessons / Delete Data, for every connector (`deleteSchoolData`; decided for both apps 2027-01-01): what the school brought goes, past weeks and
  older answers too. A lesson with the user's notes, bring list or own day change ends yesterday. Connected again (`previousForConnecting`), everything
  comes back, unless a lesson of the school that is untouched or still running is left: then the user deleted single lessons, and they stay deleted.
  A calendar's reader gets `database.forReader(scope)`, so that it recognises those too.
- Storage: `no_backup/calendar-link/connection.json` and `link.secret` (AES-256-GCM, key `tabula.calendar-link` in the Android Keystore, deleted with the
  connection). No connection file at the start → the secrets go. Order of writes: link, database, connection file.
- Differences from iOS:
  - A locked phone does not stop a background refresh: app files stay readable after the first unlock, and S9 asks only for a key that cannot be exported.
  - When the system lost the key, the connection says that the link no longer works (Replace Link helps); iOS has no such state. A damaged connection file is
    forgotten with its secret; iOS leaves it alone, because there it can mean a locked phone.
  - Operations run to their end when the screen that started them closes. Only the request is cut by Remove.
  - The question about a much smaller answer is the app's own alert above every sheet, so nothing has to wait for a sheet to close. A later answer that
    is fine, or the next question, takes the place of an unanswered one.
  - Apply Anyway applies only the answer that waited at the tap; one replaced meanwhile by a newer answer is dropped without an error.
  - Errors of Refresh Now and of pulling down are shown in an alert.
  - Known limit: a 304 ("not changed") keeps the lessons as they were read before. After an app update that reads calendars better, or another app
    language, the new reading comes with the next change of the calendar, or at once with Replace Link and the same link.
  - The background part is in the reminders' worker, after the reminders. Android decides when it runs.
  - "No Results" of the search is our own text (`system.noResults`); iOS brings its own.
- Screenshot routes (debug builds): `settings.school-connection`, `calendar-link.guide`, `import.calendar-link`, `calendar-link.keep`, `calendar-link.connect`,
  `settings.school-connection-connected`, `-link-gone`, `-paused`, `-question`. They need no network.

### EduPage (`logic.schoolsync.EduPage*`, `app/…/schoolsync/EduPage*`)
- `EduPageClient` decides (S2 to S6), `EduPageHttpsWire` only sends: no redirect followed, no cookie store, 15 s / 30 s, 8 MB, a login never sent twice by the
  system. `EduPageSiteLookup`, `EduPageConnecting`, `EduPageConnection` / `EduPageRefresh` as in Swift; `EduPageSync` is the app's class, here in `:logic`.
- Storage: `no_backup/edupage/connection.json`, `session.secret`, and with "Stay signed in" `name.secret`, `password.secret` (one key, `tabula.edupage`).
  Order of writes: database, secrets, connection file. No connection file at the start → the secrets go.
- The automatic sign-in happens once per ended session, whatever follows: its session is kept also when the next page does not answer, and a sign-in
  without an answer is not repeated. Both are noted in the background too.
- Known limit: Android cannot cut a name lookup. Without a working DNS server the search for a school's website, and every request, can take some seconds
  longer than the 30 s.
- `EduPageFixtureWire` is the made-up `demo-school`. Seed runs of debug builds talk only to it; release builds do not contain it.
- Differences from iOS:
  - A name that does not resolve is "cannot reach the school", never "no such school": Android says the same when it is offline, and EduPage answers 404 for
    unknown schools.
  - Steps stop when the user goes back or types another address (iOS lets them end). After an error the sheet stays on its page.
  - A failed request for the e-mail code does not show the code field (iOS shows it beside the error).
  - Signing out clears an open question about a much smaller answer.
  - A locked phone, a lost key and a damaged file: as for calendar links. A lost key is an ended session: the published timetable goes on.
  - The sign-in and second-factor pages have `FLAG_SECURE` (not in seed runs, which are made for screenshots).
  - After Remove the page closes. The free limit is explained under "Add as New", as in the other imports.
- The disabled prominent button is light grey with a dark grey label (`Color.onFill`) in the whole app, not the system's white on near-white.
- Screenshot routes: the iOS ids (`edupage.school` … `edupage.problem-parts`), plus `edupage.sign-in-stay`, `.second-factor-code`, `.settings`, `.question`.

### MAIS (`logic.schoolsync.MAIS*`, `app/…/schoolsync/MAIS*`)
**The sign-in page (S7), shared with AIS.** One file, `SchoolSignInWebView.kt`, may use a WebView and the cookie store; `privacyCheck` refuses them anywhere else, and everywhere
what would reach into a page or ignore a certificate (`addJavascriptInterface`, `evaluateJavascript`, `javascript:`, `proceed(`, …).
- Opens: only https on exactly the student host (`MAISSignInPolicy.allows`, no port, no user). Every request is asked about before it goes
  (`shouldInterceptRequest`), every page change again (`shouldOverrideUrlLoading`, redirects included).
- From other hosts the page gets only what it is made of, as in a browser (`MAISSignInPolicy.blocks`; decided 2027-01-02, MAIS and AIS): styles, scripts, pictures over
  https, and `data:`/`blob:`. Blocked: another page, a frame (`Accept: text/html`), anything but GET, http and every other scheme, service workers. Third-party cookies
  are off (Android's default; `privacyCheck` refuses the call that turns them on).
  Accepted risks: the other host sees the phone's IP address and the page's address (Referer); a script from a broken-into host runs in the page and could read
  what is typed, as in a browser.
  A tapped link elsewhere says so in one line, a sign-in that goes elsewhere is `otherSignInSite`.
- There is no second window (such a link is judged like any other), no download, file chooser, location, camera, file or `content:` access; other schemes
  are ignored. JavaScript runs (MAIS needs it), none of it ours. No debugging in release builds. Certificate errors: always "cancel"; the page then
  says "cannot reach" with Try Again. The address line above the page is ours.
- Cookies: Android has one cookie store per app, and it gives names and values for an address, nothing else. Nothing in Tabula uses it but this page, so it is
  emptied completely: before the page opens, after every way out (proved, "No", Cancel, back, a crash of the page), once more two seconds later (an answer
  still on its way), and at the next start when a marker file says that the process died in between. Cache, storage, history and form data go with it.
- The session cookie is asked for with the exact student address (host and path fit then). Two more questions to the local store, which send nothing, tell the
  rest: a cookie that a made-up subdomain would get too has a `Domain`, one that plain http would get is not `Secure`; both are refused, and so are two
  different values. What is taken is proved by one GET of `home.mais` with our own client, which follows no redirect and sends the cookie only to that host.
- The whole sheet has `FLAG_SECURE` (not in seed runs).
- Limits, seen on Android 12 with WebView 91 (release build, local https server with an invented MAIS):
  - A WebSocket or WebRTC connection the university's own page opens does not pass the host check (WebView does not ask); only that page's scripts could do it.
  - A university's server that answers the sent sign-in form with a 307 (308 too, not tried) to another https host gets the form sent on there: WebView tells nobody about
    such a redirect before it goes. Its page is not shown, and the sheet says "signs in on another site". iOS is asked before (`decidePolicyFor`). A 302 (the usual one) and
    a form that points elsewhere are stopped before anything goes. By its documentation WebView asks as little about the redirect of a
    picture or script of the university's page (not tried).
  - While the page is open, WebView keeps its cookie and the pages in the app's private folder (not encrypted). A process killed there leaves them until the
    next start of the app, which deletes them.
  - The phone's own password manager may offer to fill in or save the password, as in a browser. Tabula does not ask it to and sees nothing of it.
  - Clearing empties the app's only web store. A second feature with web pages would have to share or split it (WebView profiles).

**Storage and order of writes.** `noBackupFilesDir/mais`: `connection.json` (iOS keys) and, only with Stay Signed In, `session.secret` (key `tabula.mais` in the
Keystore). Database, then session, then connection file. A start deletes a session that no connection file asks for. Delete whose change is not on the disk keeps
the connection and says `school.delete.error.save` (EduPage and calendar links too).

**Differences from iOS**
- `forConnecting`, `planInto`, `applySchoolSyncInto`: own names; Swift has overloads.
- Own subjects are sorted by `compareNumeric`, iOS uses the system's Finder order. Universities: Slovak order in the guide, the app's language on the MAIS page.
- `mais.stay.footer` says "encrypted on this device" instead of naming the keychain (13 languages, overrides).
- The sign-in page offers Try Again in its place after a failed load; iOS reloads by itself.
- Screenshot routes: the iOS ids, plus `mais.page-empty`, `.no-timetable`, `.sign-in-changed`, `.connected-timetable`, `.settings`, `.question`, `.problem-person`.

### AIS: AiS2 and UIS (`logic.schoolsync.AIS*`, `app/…/schoolsync/AIS*`)
SCHOOL_SYNC_AIS §6 is the description; here is what is Android's own. The shell is MAIS's: `AISSync` follows `MAISSync` with one sign-in for both parts,
`SignInFrame`, `SignInSite`, `SubjectsSettings`, `MAISSubjectRows` and the store are shared.
- **Sign-in page.** `SignInSite.of(university, shouldCheck)`: the university's host and the sign-in hosts the core lists. `AISSignInGate` decides which finished page
  is checked; WebView may report one page as finished twice, so a finish without a start does not count. A page that went
  to a host that is not listed is gone: the problem stays there until Sign In Again, nothing loads by itself (MAIS: Try Again).
- **Sessions.** The connection and each connect sheet have their own `AISClient`, so a refresh between two steps never changes whose sign-in a step uses; they share the
  university's `AISPacer` (iOS shares one client).
- **Cookie.** The store tells no `Domain`. The session cookie is asked for with the address the reads use; one that a made-up neighbour (`tabula-check.<parent>`)
  would get too belongs to a parent domain and is refused. `Domain` = the host itself is accepted, as on iOS.
- **Storage.** `noBackupFilesDir/ais`: `connection.json` (iOS keys) and, only with Stay Signed In, `session.secret` (key `tabula.ais`). `AISAuth` is never stored. Order
  of writes as MAIS: database, session, file. Only universities of the app's own list are opened, whatever the file says.
- **Delete** empties the grades part first, then `deleteSchoolData`: the other way round the lessons' subjects stay, because grades still use them.
- **After signing in**, a much smaller answer only asks its question; the old "sign-in ended" goes (MAIS too).
- **Differences from iOS:** Sign In Again closes its sheet when the right student is signed in and only the answer is the problem (the page shows it with its way
  out); every switch off: no request at all; "Replace" warns about recorded absences and grades; a connection whose grades step failed closes the sheet after the
  message; an ended session also offers Sign In beside another problem. `mais.stay.footer` names no system, because both connections show it.
- Screenshot routes: the iOS ids, plus `ais.page-unconfirmed`, `.sign-in-stopped`, `.settings`, `.signed-out`.

### Bakaláři (`core.bakalari`, `logic.schoolsync.Bakalari*`, `app/…/schoolsync/Bakalari*`)
SCHOOL_SYNC_BAKALARI §4a is the description; here is what is Android's own. No sign-in, no secret.
- **Core tests:** every Swift `@Test` of `TimetableCoreTests/Bakalari` under the same name (compared by name; `logic_tests.py` covers only TimetableUI). The fixtures are read
  from the Swift test folder, there is no second copy. `BakalariGoldenTests` compares `android/golden/bakalari.json` (`run.sh bakalari`) line by line: addresses, redirects,
  requests, damaged pages, snapshots and plans over the change of year, both clock changes and a leap day, and random classes (`run.sh bakalari <n> <seed> <file>`, then
  `TABULA_BAKALARI=<file>` and `--rerun`: the file is an input of the tests, like the golden files and Swift fixtures).
- **Core differences:** `SchoolURL` (shared, `core.schoolsync`) reads addresses as Foundation does (repairs odd characters, decodes the host), so that both apps refuse the same. So `owns` can be true for
  a text that is no valid address. Names are compared in NFC here, unlike in the other connectors: two spellings of an accent are one name, as in Swift, and the first
  spelling is kept. `toString` of a page, a lesson and the timetable holds no names. A page with a raw control character inside a text that nobody reads is `Unreadable` here;
  Foundation does not notice it (only damaged pages have one).
- **Scope:** `<school key>|classID:<class ID>` on both (decided 2027-01-02): the same ID under a new name stays one timetable with its groups and lesson IDs, another ID is
  always another timetable, also when that class now has the old name.
- **Transport.** `BakalariWire` takes only a `BakalariRequest`, which only the builders and `following(Outcome.Redirect)` make, so nothing else can be sent (S4). `privacyCheck` refuses
  another wire, a wire that takes an address, and Bakaláři code that reaches another transport. That guard is a heuristic over the source text: it knows Bakaláři code by the file name
  (`Bakalari*`), so a file with another name that sends a Bakaláři address through `HttpsFetch`, `TabulaConnection` or an EduPage wire is not caught, nor is a wire hidden behind
  reflection or a generic type. `BakalariClient` asks `owns` right before every request, lets Java's stricter `URI` and the
  `URL` of the connection read the address too (unreadable, or another host: `Unreadable`, not sent), and follows at most two redirects, those the core's `outcome` allows.
  `BakalariHttpsWire`: 15 s to connect and to read, 30 s in all, no redirect, no cookies, no cache, 2 MB / 4 MB; a refused certificate is `TabulaConnection.NotTrusted`
  (the certificate must be in the chain of causes; a handshake that is reset or times out is `Unreachable`).
- **Resolved addresses (S2).** Before sending, `InetAddress.getAllByName`, at most 5 s. Failed, empty or late: nothing is sent. One private, loopback, link-local, unique-local, carrier-grade
  NAT, multicast, 192.0.0.0/24 or reserved address among the found ones, also inside `64:ff9b::/96` or a mapped IPv6 address, refuses the request; `64:ff9b:1::/48` (NAT64 for
  local use) is always refused.
  Not covered: `HttpsURLConnection` asks for the name again (Android usually answers from its cache of a few seconds), so a name that changes its answer in between (DNS rebinding) is not
  caught; the server would still need a valid certificate for that public name. A proxy or VPN resolves on its own side; one that answers
  with made-up addresses in 198.18.0.0/15 works (that range is let through), one that answers with private addresses makes every school "not a Bakaláři school address". NAT64 networks with a prefix of their own are not recognised.
  A lookup cannot be stopped: after Cancel it ends by itself and holds nothing.
- **Storage.** `noBackupFilesDir/bakalari/connection.json` (iOS keys). Order of writes: database, then the file.
- **Differences from iOS:** after an error the sheet stays on its page (iOS can jump to the page of an older step); a search typed while the towns load stays; "Import a Photo or Calendar
  File" opens the import from the connection page too (iOS only closes the sheet); Choose Groups is off while the class is in question, because only its answer may choose a class; the Settings row
  names the school when Bakaláři is the only connection; the symbol is EduPage's `graduationcap`; cancelling and the alert above every sheet as for EduPage.
- Screenshot routes: the iOS ids, plus `bakalari.offline`, `.sign-in-needed`, `.empty`, `.settings`, `.question`.

### Optivum (`core.optivum`): core only
Public plan pages of Polish schools, no sign-in, no secret. SCHOOL_SYNC_OPTIVUM is the description. Not ported: transport, sync and screens (a later task, after the iPhone
screens exist). So `privacyCheck` knows only Bakaláři's wire yet; the Optivum wire needs the same guard.
- **Tests:** every Swift `@Test` of `TimetableCoreTests/Optivum` under the same name, with the Swift fixtures. `OptivumGoldenTests` compares `android/golden/optivum.json`
  (`run.sh optivum`) line by line: both old encodings byte by byte, addresses, redirects, requests, stored values, damaged and hostile pages, snapshots and plans on ten days, and
  random pages (`run.sh optivum <n> <seed> <file>`, then `TABULA_OPTIVUM=<file>` and `--rerun`).
- **Encodings:** ISO-8859-2 and Windows-1250 are two tables in `OptivumHTML`, because Android guarantees only ASCII, ISO-8859-1 and the UTF charsets. iOS has the same two tables. The five
  bytes Windows-1250 leaves open (81, 83, 88, 90, 98) become the control characters with the same numbers.
- **Core differences:** none in results. Names are compared in NFC, as for Bakaláři. Names whose numbers are equal but written differently ("wf 1", "wf 01") are ordered by their
  characters, as in Swift (`BakalariFinder.byName` in both). `toString` of a page, a lesson and the timetable holds no names.

### ПС-Розклад (`core.rozklad`): core only
Public timetables of Ukrainian universities, no sign-in, no secret. SCHOOL_SYNC_ROZKLAD is the description. Not ported: transport, sync and screens. The app layer plans only through
`RozkladTimetable.plan`, with the snapshot freshly read from the store. `privacyCheck` does not know a ПС-Розклад wire yet; it needs the same guard as Bakaláři's.
- **Tests:** every Swift `@Test` of `TimetableCoreTests/Rozklad` under the same name, with the Swift fixtures. `RozkladGoldenTests` compares `android/golden/rozklad.json`
  (`run.sh rozklad`) line by line: windows-1251 byte by byte, addresses, redirects, requests, links, stored values, hostile answers, and refreshes with edits around Kyiv's midnight, both
  clock changes and the year end. `run.sh rozklad <n> <seed> <file>` makes n random answers and timetables (then `TABULA_ROZKLAD=<file>` and `--rerun`) and holds their plans whole.
- **JSON:** `TabulaJSON.parse(marksBroken = true)`, only used here: as in Foundation, a broken number or escape spoils only its own field, not the whole answer.
- **Core differences:** none. Subgroup texts that compare as equal ("підгр. 1", "Підгр. 01") are ordered by their characters in both.
- **Kept as in Swift:** a port too large to be a number is read as no port (Bakaláři and Optivum refuse it).

### The online link of a lesson (`Lesson.link`, DOMAIN_MODEL §3.5)
Stored, merged, backed up and written by the sync as on iOS; the lesson editor keeps it, share links never carry it. `school.json` has the scenarios "Link …" and "Random links …". No screen
shows it yet: the lesson detail needs the row "Online Lesson" with `OnlineLessonLink.host`, which opens `OnlineLessonLink.validated` on a tap.

## Grades and revision
- The `chart.bar` symbol is Lucide's three plain bars, not outlined ones like Apple's. "Plan Revision": the "Add N Sessions" button
  sits on the bottom bar's material, as on the share import page; on iOS it floats over the list.

## Credits (STUDENT_TOOLS §7)
- Fields, totals, average, share key `cr` and the rules of the school sync are iOS's, step by step (`core.schedule.Credits`, `SchoolSyncPlanner.subjectCredits`). An
  Android build from before keeps both fields as unknown keys and merges them by their clocks (tested with names nobody knows).
- The seal next to "Earned" is Lucide's `badge-check`, not Apple's shape.
- TalkBack reads the card and the credits row of a subject as one sentence each; the row's hint is the name of its tap action.
