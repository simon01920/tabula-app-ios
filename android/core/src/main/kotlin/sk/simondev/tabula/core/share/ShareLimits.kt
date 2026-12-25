package sk.simondev.tabula.core.share

/**
 * Every limit of the share format in one place (docs/specs/SHARE_FORMAT.md §5).
 *
 * Import rejects anything over a limit with a typed `ShareError`; export shortens text and lists to fit (with a
 * `ShareWarning`) and refuses whole collections that are too large (`ShareError.tooMany`).
 * String lengths are counted in **Unicode scalars** (platform-independent, unlike grapheme clusters) and
 * export never splits a grapheme cluster when it shortens text.
 */
object ShareLimits {
    // Transport

    /**
     * Largest compressed payload that still goes into an inline link / QR code (`ShareRoute.inline`).
     * 2048 bytes → 2731 base64url characters → a link of about 2.8 KB, inside the ~2.9 KB binary capacity of
     * a QR code at error-correction level L.
     */
    const val inlineCompressedBytes = 2048
    /** Largest envelope string (`"1." + base64url`), in bytes. Larger input is rejected before decoding. */
    const val maxEnvelopeBytes = 65_536
    /** Largest decompressed JSON, in bytes (zip-bomb guard: inflating stops as soon as it is exceeded). */
    const val maxJSONBytes = 1_048_576
    /** Deepest JSON nesting accepted (the v1 payload needs 5); checked before parsing. */
    const val maxJSONDepth = 16
    /** Longest link accepted by `ShareLink.parse` (envelope plus scheme, host and path). */
    const val maxLinkBytes = maxEnvelopeBytes + 512

    // Counts

    /** Subjects per payload. */
    const val maxSubjects = 200
    /** Lessons per payload. */
    const val maxLessons = 2000
    /** Bell schedules per payload. */
    const val maxBellSchedules = 20
    /** Periods per bell schedule. */
    const val maxPeriodsPerSchedule = 40
    /** Terms per payload. */
    const val maxTerms = 20
    /** Calendar breaks per payload. */
    const val maxBreaks = 200
    /** Tasks per payload. */
    const val maxTasks = 1000
    /** Exams per payload. */
    const val maxExams = 1000
    /** Items of one lesson's bring list. */
    const val maxBringListItems = 50
    /** Subtasks of one task. */
    const val maxSubtasks = 50
    /** Topics of one exam. */
    const val maxTopics = 50

    // Strings (Unicode scalars)

    /**
     * Names and other single-line text: timetable/subject/schedule/term/break names, short names, rooms,
     * buildings, teachers, period labels, rotation labels, task/exam titles.
     */
    const val maxNameLength = 100
    /** Multi-line notes (subject, lesson, task, exam). */
    const val maxNotesLength = 4000
    /** One bring-list item, subtask title or exam topic. */
    const val maxListItemLength = 100
    /** An emoji (timetable emoji, subject emoji symbol); a long ZWJ family sequence needs 11. */
    const val maxEmojiLength = 16
    /** An SF Symbol name (ASCII `a-z 0-9 .`). */
    const val maxSystemImageLength = 100
    /** An open-vocabulary raw value (ASCII `A-Z a-z 0-9 _ . -`), e.g. a lesson type from a newer app. */
    const val maxVocabularyLength = 40

    // Values

    /** Largest `span` of a period slot (cannot exceed the periods of a schedule). */
    const val maxSpan = maxPeriodsPerSchedule
    /** Largest repeat interval of a task. */
    const val maxRepeatInterval = 365
}
