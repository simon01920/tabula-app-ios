# Gate: school connections, credits, exams from calendar files (2026-12-31 to 2027-01-02)

Specs: `docs/specs/SCHOOL_SYNC.md`, `CALENDAR_LINKS.md`, `SCHOOL_SYNC_MAIS.md`, `SCHOOL_SYNC_AIS.md`, `STUDENT_TOOLS.md` §4.1 and §7.
iOS `main` at `8f7dc738`; Android `android-port` at `84fc4fdc`. Nothing here has run on a real phone or against a real school account.

## Done
| Part | Agent / tier | iOS `main` | Android `android-port` |
|---|---|---|---|
| Shared sync base, calendar links that refresh, Find Your University (country first), share codes 7 days, privacy rules | core-domain / swiftui · **Opus** | `70fbff55` | `f92ed3ca` |
| EduPage (name or the school's own website; no sign-in for a published timetable; sign-in for grades, homework, tests) | swiftui · **Opus** | `a0b12b55`, `ae1dd5c6` | `1f89d88f` |
| MAIS: timetable without sign-in; grades and exam dates with sign-in, into the student's own timetable | core-domain / swiftui · **Opus** | `92fcc16f`, `c4856fe3`, `a888d459` | `ee2e5159` |
| Credits per subject, earned of all, credit-weighted average (owner request and approval 2027-01-01; two optional `Subject` fields) | swiftui · **Opus** | `459c6081` | `6375d0a8` |
| AiS2 and UIS (Beta; no signed-in answer seen yet) | swiftui · **Opus** | `fd095f17`, `e190c9a5` | `23c7ea41` |
| Fixes found by the Android port and the reviews (passwords, Delete, connect again, open questions) | core-domain · **Opus** | `c4856fe3`, `163fed85` | in the commits above |
| Exams from a calendar file, picked in the preview (owner decision 2026-12-31) | swiftui · **Opus** | `4a8bfc22`, `8f7dc738` | `84fc4fdc` |
| QA before every merge | qa-reviewer · **Opus**, 20+ runs | each part: "fix first" rounds until "merge" | same |
| Website help pages (13 languages) and privacy policy draft (EN, SK) | general-purpose · **Sonnet** | tabula-web branch `docs/school-connections` (`fa4ea68`), not deployed | — |

Orchestrator: Opus 5.6, from 2027-01-02 Fable 5.2 (owner's model change).

## Evidence
- iOS `validate.sh` on the merged tree: ALL CHECKS PASSED, TimetableCore 992 tests, TimetableUI 939 (also on two cores), catalog complete
  in 13 languages; `xtool-dev.sh build` exit 0; GitHub iOS CI green on `4a8bfc22`.
- Android full run: core 1019 tests, logic 925, app 5, wear 9, lint 0 errors, `privacyCheck`, both release builds.
- Swift and Kotlin compared by golden files (school sync, own timetable, credits, calendar import): no difference, including
  thousands of random scenarios. The port found about 15 Swift bugs; all are fixed on `main`.
- Release builds on a headless Android emulator against invented schools on this PC (EduPage, MAIS, AiS2): sign-in hosts, redirects,
  one automatic sign-in, kills between writes, Delete and connect again.
- Slovak screenshot sheets of every new page: owner's folder "Tabula progress".

## Not done / limits
- **Never on a device, never with a real account.** The MAIS, AiS2 and UIS sign-in pages were never opened from the app.
- **AiS2 and UIS formats come from open-source clients.** Only one university's shared sign-in host is known; the others stop with a
  clear message if they sign in elsewhere (RISKS #158, #159).
- **UIS:** timetable only. Grades and exam dates later.
- **Android sign-in page:** a 307 redirect of the sign-in form to another host cannot be stopped (PORTING.md). iOS can.
- **Share by code does not work yet:** the share Worker is not deployed (`/v1/share` answers 404).
- **Translations** of all new texts are `needs_review`; only Slovak was read by the orchestrator.
- **Help pages:** pictures only in Slovak and Czech. **Privacy policy:** draft, three placeholders, not published.
- **Bakaláři (public timetable, Czech schools):** core and iPhone screens built 2027-01-02 (`SCHOOL_SYNC_BAKALARI.md` §4a), not yet run on a phone or a real school.
- **USOS (Poland), Škola OnLine, IS/STAG, Ukrainian systems:** researched, not built.
- Open risks: RISKS #155–#164.

## Decisions needed
| # | Decision | Recommendation |
|---|---|---|
| SC-1 | Approve this gate | After the device checklists below |
| SC-2 | Deploy the share Worker (Cloudflare) | Yes, before any release; sharing by code fails without it |
| SC-3 | Publish the help pages and the privacy policy | With the first release that has these features; fill in name, address, effective date first |
| SC-4 | Cloudflare Network Error Logging on the website | Turn off, then drop its sentence from the policy |
| SC-5 | Volunteers: one AiS2 student, one UIS student | `docs/checklists/AIS_DEVICE.md` (Slovak steps at the top) |
| SC-6 | Exams-only calendar file goes into the active timetable (built on the orchestrator's recommendation) | Keep |
| SC-7 | Android refreshes calendar links while the phone is locked (iOS does not) | Keep |
| SC-8 | Release (TestFlight, Play) | Needs the paid Apple and Google developer accounts |

## Device checklists
`docs/checklists/EDUPAGE_DEVICE.md`, `CALENDAR_LINKS_DEVICE.md`, `MAIS_DEVICE.md` (owner's own account first), `AIS_DEVICE.md`,
`STUDENT_TOOLS_DEVICE.md` (credits K, calendar exams E1–E14); Android: `android/docs/DEVICE_CHECKLIST.md` sections I–L and G3a–G3d.
