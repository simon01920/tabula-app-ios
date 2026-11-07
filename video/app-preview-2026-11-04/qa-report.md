# QA report — Tabula App Preview (EN, iPhone)

## v5 (2026-11-07): Phase 10 re-capture, Apple bezel, real UI motion
| Check | Result |
|---|---|
| Footage source | all 16 clips from run 42344413950 on `main` 7f7b463 (Phase 10); 7/7 shots rc=0 |
| Hyperframes gate | `check --json`: 0 findings in any category; **contrast 20/20** |
| Full-cut review | contact sheet every 0.5 s of `renders/tabula-preview-v4.mp4`: every scene shows the intended real interaction; no DEBUG row, test-runner icon, Home Screen, Slovak string, sample banner, price or Pro claim; **no Apple Intelligence line** (closes v3 Q1/B1) |
| Export contract | `qa/encoding-evidence.txt`: H.264 High@4.0, 886×1920, CFR 30, 870 frames, 29.000 s, 10.96 Mbps, AAC-LC 48 kHz stereo, 40.7 MB, fast start, clean decode, 0 black frames; static holds only 23.4–26.0 ("Also in Tabula" grid) and 26.6–29.0 (close) |
| Loudness | −15.9 LUFS, −1.5 dBFS true peak |
| Apple Marketing Guidelines (bezel) | Apple-provided bezel used as is; no shadow, reflection, tilt, spin or crop of the device image; copy beside, not on, the device; establishing full-device shot before zooms; dissolves only; "Sequences shortened." shown; fictional data; full status-bar icons |
| Owner decision | iPhone frame **in the App Store master too** (owner accepted the risk). Apple's App Store guidance says previews "must show only content within the app itself"; a frame isn't named, but a reviewer may object. Fallback: render without `#bezel` and restore the v3 frameless layout |
| Independent QA | **not re-run for v5** (the orchestrator self-verified the changed parts above). v3's independent findings are below; M1–M4 fixes carry over |

---

## v3 (2026-11-04)

Status: **QA findings addressed; no BLOCKER open.** One item needs the owner's judgement (Q1). Not App-Review-guaranteed: no export can guarantee review.

## Checks actually run
| Check | Tool / command | Result |
|---|---|---|
| Hyperframes gate | `npx hyperframes check --json` (CLI 0.9.9) on the final composition | ok: lint / runtime / layout (9 samples) / motion / craft / audio 0 errors 0 warnings; **contrast 19 checked, 19 passed** |
| Look test | `look-test-0-3s.mp4` (draft) + snapshots | 4 defects found and fixed (see `handoff.md`) |
| Full-cut review | contact sheets every 0.5 s; seams; changed ranges re-sampled after each fix | see findings |
| Export contract | `video/tools/encoding_evidence.sh` → `qa/encoding-evidence.txt` | H.264 High@4.0, 886×1920, SAR 1:1, yuv420p, BT.709, progressive, CFR 30/1, **870 frames, 29.000 s**, video 10.98 Mbps, AAC-LC 48 kHz stereo (avg 245.5 kbps, max 256k), 40.7 MB, moov before mdat, no rotation, full decode clean |
| Loudness | EBU R128 (ffmpeg ebur128) | **−15.9 LUFS**, true peak **−1.5 dBFS**, LRA 9.4; end silent (−98.9 dB in the last 0.3 s) |
| Black / frozen | blackdetect / freezedetect | 0 black frames. Static holds ≥ 1.5 s at 9.37–11.67, 12.63–14.43 and 26.6–29.0 s: deliberate real-UI holds (task tick region, exams list, close) |
| Poster | frame 75 (2.50 s) extracted from the final master | identical to the master frame (QA: PSNR inf) |
| Independent QA | `qa-reviewer` subagent (Opus), read-only | 1 BLOCKER, 4 MAJOR, 10 MINOR (resolution below) |
| Branch tests | QA ran TimetableUI `swift test` on a `video/app-preview` export (WSL) | 688 tests / 132 suites pass |
| Viewing | sampled frames at phone width (about 300 px) | captions and main UI legible; small secondary text (footers, room labels) barely legible: accepted |

Not run: listening to the audio by ear (levels only; the owner auditioned and chose the music); `validate.sh`, the xtool build and `ios.yml` on the capture branch; any device test.

## Findings and resolution
| ID | Finding (QA) | Resolution |
|---|---|---|
| **B1 → Q1** | The footage shows the app's own footer "Uses Apple Intelligence on this iPhone. Nothing is uploaded." (Reading and Check Timetable) while the docs said FM can't run; no evidence the FM normaliser ran | **Kept, documented**: it's genuine app UI, shown because the simulator reported Apple Intelligence available, and our captions make no AI claim. Docs corrected (`feature-evidence.md`, `brag-plan.md`, `storyboard.md`). **Owner judgement**: accept, or re-capture where Apple Intelligence is unavailable |
| M1 | "Also in Tabula" mention of Widgets / Live Activities / Apple Watch backed by compiled + rendered evidence only; the least-verified item was highlighted | Highlight removed; now plain text (no chips) over the week grid. Owner decision to mention them stands; `handoff.md` makes device verification a pre-upload step |
| M2 | Free-plan music: attribution / rights; mp3s not excluded from the public repo | `video/app-preview-*/audio/` and `composition/assets/music/` added to `.git/info/exclude`; terms verified by WebFetch (§1.5 upgrade, §4.8(a) credit); owner upgrades or credits before publishing |
| M3 | Simulator stock photos visible in the picker | Picker shot removed; the import opens on Reading Timetable with the owner's own photo |
| M4 | capture-manifest stale (R5, SHAs, run conclusions) | Rewritten; clip map generated from `prep_clips.CLIPS` + each shot's `manifest.json` |
| m1 | Import compressed with soft dissolves | Kept dissolves (Apple's recommended transition); the reading shot now shows the steps advancing, and the review with "23 need checking" stays visible; the compression is documented |
| m2 | Imported timetable is "Imported Timetable" with a different palette | Accepted: it's the real import result (default name, auto colours); noted |
| m3 | "Week, day or tiles." only over the day view; pills over tiles | Fixed: the caption now covers day → tiles; the mention moved to the week grid |
| m4 | AAC avg 245.5 vs 256 kbps | Documented (native encoder ABR); probably accepted by App Store Connect, to be confirmed at upload |
| m5 | Encoding evidence garbled | Regenerated by a script with labelled sections |
| m6 | Workflow push trigger; S2 manifest `seed` field | Noted in `capture-manifest.md` / `handoff.md` (decide before merging) |
| m7 | Stale docs (plan / brief) | Fixed |
| m8 | `validate.sh` / xtool / `ios.yml` not run on the branch | Open: required before any merge to main |
| m9 | 5.1 MB `import-source.png` on the public branch | Open: owner decides (keep, or keep only the 227 KB flat version) |
| m10 | Small secondary text at phone size | Accepted (native UI at 54 %; captions carry the message) |

## Verified OK (QA + orchestrator)
No DEBUG row, debug label, sample banner, Home Screen, test-runner icon, Slovak string, price, Pro or purchase claim in the master. Data consistent across shots (Tue 10 Nov 10:20; Mathematics 204 · Ms Carter; Biology quiz Fri 13 "in 3 days"; History test "in 9 days"). Reminder footage shows in-app controls only (no delivery implied). Branch code: seeds are Debug-only (`#if DEBUG`, `allowsDeveloperOverrides`), the DemoData change is behaviour-neutral for existing seeds, the TabulaApp scheme and xtool path are unchanged, and the workflow has `contents: read`, no secrets and pinned actions.

## Sources (read 2026-11-04)
Apple: App Review Guidelines 2.3.1 / 2.3.4 / 2.3.7 / 2.3.8 (https://developer.apple.com/app-store/review/guidelines/), App previews guidance (https://developer.apple.com/app-store/app-previews/), App preview specifications (https://developer.apple.com/help/app-store-connect/reference/app-information/app-preview-specifications/). ElevenLabs Music Terms (https://elevenlabs.io/music-terms). BRAG 0.5.0 (latent-spaces/brag), Hyperframes 0.9.9 skills (heygen-com/hyperframes).
