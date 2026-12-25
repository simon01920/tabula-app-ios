# AI IMPORT — from photo/screenshot/PDF to timetable (free, on-device)

## Goal
User photographs or uploads a timetable; the app builds the timetable, shows it beside the original for approval, highlights uncertain cells, asks targeted clarifying questions, and saves only after explicit approval. **Per-use cost to us: zero.** No network inference by default.

## Findings that shape the design
- Vision (iOS 26) `RecognizeDocumentsRequest` detects tables (rows/columns), but OCR language coverage for Slovak, Czech, Polish, Hungarian, Romanian, Serbian must be **measured**, not assumed (`supportedRecognitionLanguages` at runtime; diacritics accuracy on fixtures).
- Apple's Foundation Models (on-device ~3B) needs an Apple Intelligence-capable device **and a supported device language**. Forum reports say Polish, Czech, Hungarian, Romanian and others are unsupported and `SystemLanguageModel.isSupported` is false there; Slovak is very likely the same. It also excludes pre-iPhone-15-Pro hardware. Therefore it can only be a **bonus tier**, never the primary path. Check `SystemLanguageModel.supportedLanguages` at runtime.
- Hence: the primary LLM is a **bundled-on-demand open-weight model** running locally.

## Structure from pixels (2026-12-25, replaces pipeline steps 1–2 below)
`RecognizeDocumentsRequest` is no longer used: measured, its tables are wrong for timetables (docs/eval/IMPORT_EVAL.md).
1. **Text:** `RecognizeTextRequest` over the page and four overlapping quarters, merged by `OCRTiles`.
2. **Cells:** `CellRegions` (TimetableCore, pure Swift) marks borders and colour changes, takes the connected region around each
   line as its cell, and straightens tilted photos from the outline of the cells. Lines joined across cells are cut.
3. **Layout**, first that fits:
   - `TimedLayout`: a calendar week (days across, hour scale, blocks) or an agenda (a heading per day). Lessons carry their own
     times (`ImportLesson.times`) unless all of them share non-overlapping times; such an import becomes a free-form timetable.
   - `CellGrid`: cell edges are the rows and columns, so merged cells keep their span; loose text joins the grid.
   - `LineClustering`: no borders at all, text positions only.
4. Then the parser, reconciliation and review as below. The review can also correct day, periods or times and add a missed lesson.

## Cloud models (researched 2026-12-25, not integrated; needs a human decision)
- **Google Gemini API and Google Cloud are out:** their terms forbid services likely to be used by under-18s.
- Meta's Llama vision models are out: the licence excludes EU companies (check before any reuse).
- Usable with parental-consent or minors' safeguards in our terms: Mistral (EU endpoints), Anthropic, OpenAI. Cloudflare Workers
  AI hosts open models (Gemma, Qwen) and does not train on inputs; its minors policy was not checked.
- Apple's Private Cloud Compute model (iOS 27) is free for Small Business Program members but needs the paid account and an
  entitlement, and Slovak, Czech, Polish, Hungarian, Romanian, Ukrainian and Serbian are not on its language list.
- App Review 5.1.2(i): name the provider and ask before sending a picture to third-party AI.
- Shape if approved: off by default, a "Try again with cloud AI" button in the review, picture → our Worker (no key in the app,
  App Attest, daily limit) → JSON → the same review screen. Never automatic.

## Pipeline (each layer independently testable)
0. **Capture:** VisionKit document scanner / Photos / Files (images + PDF via PDFKit rendering). Perspective correction, contrast normalisation.
1. **Structure:** `RecognizeDocumentsRequest` → `RecognizedTable` (cells with text, row/col spans, bounding boxes, per-cell OCR confidence).
2. **Fallback structure:** `VNRecognizeTextRequest` + geometric clustering when no table found.
3. **Deterministic parser (TimetableCore):** detect header row/column (days in 12 languages incl. abbreviations; period numbers; time ranges in formats like 08:00–08:45, 8.00-8.45, "1. hod"); infer bell schedule; split cell text into subject / room / teacher / building / type using patterns and the user's enabled fields; merged-cell and multi-line handling; produce candidates + **per-cell confidence with reasons**.
4. **LLM normaliser (only for cells below threshold, and for bell-schedule/abbreviation inference):** input = OCR cell text + position JSON (not the image); output = JSON constrained by grammar/schema. Hard rules: never invent lessons absent from the OCR; copy text verbatim for subject names; return `unknown` + alternatives instead of guessing; temperature 0.
5. **Reconciliation:** merge deterministic + LLM results, recompute confidence, build the **review model**.
6. **Review UI:** original image beside parsed grid; low-confidence cells highlighted; targeted questions ("Is 'Bio' Biology? Room 204 or 2O4?"); inline editing; bulk "apply to all identical cells"; explicit Approve → save.

## LLM tiers
- **Tier A (bonus):** Apple Foundation Models with guided generation when available, language supported, and device eligible. The WWDC26 notes mention on-device image understanding arriving in a newer OS release; check actual availability on the target OS and report — do not depend on it.
- **Tier B (primary, universal):** open-weight small model, 4-bit quantised, run via **llama.cpp** (GBNF grammar-constrained JSON, GGUF) or **MLX Swift** (Apple, Metal) — pick by spike (build feasibility under xtool and CI, memory, speed, structured output). Candidates to evaluate with data: Qwen3 1.7B/4B (Apache-2.0, broad multilingual coverage), Phi-4-mini (MIT), Gemma 3 1B/4B (custom licence — read terms), Llama 3.2 3B (community licence). Verify each licence at selection time. Selection criteria: JSON-validity rate under constraints, per-field accuracy across the 12 languages, peak memory (budget ≲ 2 GB; consider the increased-memory-limit entitlement), latency (≲ 20 s per timetable), model size (≲ 2.5 GB).
- **Tier C (optional, OFF by default, decide at gate):** Cloudflare Workers AI free daily allocation as a server fallback for very weak devices. Only with consent, App Attest protection, and size/rate limits; images may contain personal data — document GDPR implications. If doubts remain, skip it.
- Tier D: deterministic-only result with more manual review prompts (always available).

## Model delivery
Not in the app binary. User-initiated, Wi-Fi-preferred download with progress, resume, SHA-256 verification, delete-from-settings, and clear size disclosure. Hosting candidates: Cloudflare R2 (as far as I know free egress and a free storage tier — verify) or Apple-hosted Background Assets (included with the Developer Program — verify limits/terms). Choose with cost evidence; record in docs/ENVIRONMENT.md.

## Evaluation harness (build first)
`Fixtures/import/`: ≥ 30 timetables (synthetic + real-style photos: skewed, low light, handwriting-lite, screenshots, PDFs, merged cells, uni 90-min blocks, A/B weeks), across all 12 languages, each with expected JSON. Metrics: structure accuracy, per-field exact/fuzzy match, confidence calibration (are low-confidence cells really the wrong ones?), time per import, memory peak. The report goes in `docs/localization/` or `docs/eval/` and informs the Phase 9 gate. Be honest about failures.

## Tests
Parser + reconciliation on Linux from `RecognizedTable` JSON fixtures; Vision adapter and model runner verified on the physical iPhone with a debug screen and a manual checklist.

## Implementation (Phase 9 I1, 2026-11-02)
Code in `Packages/TimetableCore/Sources/TimetableCore/Import/` (Linux-tested) and `Packages/TimetableUI/Sources/TimetableUI/Import/ImportReview.swift` (pure).
- **Seam:** `RecognizedTable` (JSON v1): `cells` (text, row/column, spans, `NormalizedRect` box with a top-left origin, confidence 0–1), or loose `lines` used only when `cells` is empty; plus page size and languages. `LineClustering` turns lines into cells. Day labels are the anchors, header lines give the columns, and lines of one cell are grouped by their shared centre. Limit: merged-cell spans in line mode come from the text width only (see docs/eval/IMPORT_EVAL.md).
- **Parser:** `TimetableImportParser.parse(_:options:) -> ImportCandidate`. Options: `ImportParserOptions(enabledFields:knownSubjects:)`.
  - Orientation is the axis with the most day labels; days as columns is transposed.
  - Ambiguous day abbreviations are resolved by order: "St, St" is Wednesday, Thursday; "So" is Saturday after Friday and Sunday after Saturday. A second run of days is week B.
  - Header rows above the first day give period numbers and times. Bell schedule: printed ranges; otherwise the standard length that fits the smallest gap (gap 50 gives 45 min, gap 100 gives 90 min); otherwise 08:00 + 45/10 with the notice `.timesAssumed`.
  - Every non-empty, non-header cell becomes one lesson, or one per A/B marker. Nothing is invented.
- **Confidence:** OCR confidence × the penalty of each `ImportConfidenceReason`: `ocrLow`, `ocrConfusion`, `ambiguousSplit`, `abbreviation`, `unknownDay`, `unknownPeriod`, `timeConflict`, `timeInferred`, `normaliser`. Lessons below 0.6 (`ImportCandidate.reviewThreshold`) need review. `ImportAlternative` holds the other readings ("204" or "2O4", "Bio" or "Biológia", split variants, model suggestions).
- **LLM seam:** `CellNormaliser` (`async throws`, `Sendable`). Input: `NormalisationRequest`, the low-confidence cells as JSON. Output: `[NormalisationSuggestion]`, each field `.value` or `.unknown(alternatives:)`. `DeterministicNormaliser` is tier D. `ImportReconciliation.normalise(_:using:)` does three things:
  - It ignores IDs that are not low-confidence cells.
  - It applies a value only when the value is verbatim in the cell. Anything else becomes a question.
  - A throwing normaliser keeps the deterministic result.
- **Review and approve:** `ImportReview` holds:
  - the lessons, `questions` (merged across identical cells), `counts` and `notices`;
  - the edits `setValue(_:field:lesson:applyToIdentical:)`, `answer`, `dismiss`, `confirm`, `removeLesson`, `move` and `setPeriodTimes`;
  - `approve(bellScheduleName:) -> SharePayloadV1`, which goes through `ImportPayloadBuilder` to `DatabaseMutation.importShared`. Add as new and Replace with backup work the same as for a shared timetable.
- **Strings:** `ImportL10n.allKeys` covers `import.question.*`, `import.field.*`, `import.reason.*` and `import.notice.*`. I2 adds them to the catalog and to `DynamicL10nKeys.allKeys`.
