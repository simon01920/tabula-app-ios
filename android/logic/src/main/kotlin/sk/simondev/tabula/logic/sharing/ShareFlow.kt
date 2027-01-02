package sk.simondev.tabula.logic.sharing

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.imports.calendarExams
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.schedule.ConflictDetector
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.share.*
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.logic.editors.TimetableManagement
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.MutationError
import java.time.Instant

// The decisions behind the share sheet, the import entry points and the import preview. The codec, links and codes are core's (`ShareExport`,
// `ShareImport`, `ShareLink`, `ShortCode`), used as they are.

/** The shared timetable an incoming link, QR code, pasted text or typed code points at. */
sealed interface ShareInbound {
    /** The payload itself (inline link / QR); decode with `ShareImport.decode`. */
    data class Envelope(val text: String) : ShareInbound
    /** A short code; the envelope is fetched from the share service. */
    data class Code(val code: ShortCode) : ShareInbound

    companion object {
        private const val prefix = "tabula://import"
        private const val codeQuery = "?code="
        private val envelope = Regex("[A-Za-z0-9._-]+")

        /**
         * `tabula://import#<envelope>` or `tabula://import?code=<CODE>` (the landing page's "Open in Tabula" links). Strict: scheme and host in
         * any case, nothing else in the URL, a canonical code, envelope characters only.
         */
        fun parseAppLink(text: String): ShareInbound? {
            // Everything allowed is ASCII, so the length is the byte count.
            if (text.length > ShareLimits.maxLinkBytes || !text.startsWith(prefix, ignoreCase = true)) return null
            val rest = text.drop(prefix.length)
            return when {
                rest.startsWith('#') -> rest.drop(1).takeIf(envelope::matches)?.let(::Envelope)
                rest.startsWith(codeQuery) -> ShortCode.of(rest.drop(codeQuery.length))?.let(::Code)
                else -> null
            }
        }

        /**
         * Pasted text or a scanned QR payload: a share link (`https://<domain>/t#…`, `/c/CODE`), an app link, or a code typed with or without
         * the dash. Throws [ShareError.InvalidLink] or [ShareError.InvalidShortCode].
         */
        fun parsePasted(text: String, configuration: ShareConfiguration = ShareConfiguration.default): ShareInbound {
            val trimmed = text.trimBlank()
            if (trimmed.startsWith("tabula:", ignoreCase = true)) return parseAppLink(trimmed) ?: throw ShareError.InvalidLink
            if (trimmed.startsWith("http", ignoreCase = true)) return when (val link = ShareLink.parse(trimmed, configuration)) {
                is ShareLink.Inline -> Envelope(link.envelope)
                is ShareLink.Short -> Code(link.code)
            }
            return ShortCode.normalize(trimmed)?.let(::Code)
                ?: throw if ('/' in trimmed || ':' in trimmed) ShareError.InvalidLink else ShareError.InvalidShortCode
        }
    }
}

/** Live state of the code field (checked on every keystroke; spaces and dashes are ignored, letters any case). */
sealed interface ShareCodeInput {
    data object Empty : ShareCodeInput
    /** Valid so far, [remaining] characters to go. */
    data class Incomplete(val remaining: Int) : ShareCodeInput
    /** A character that no code contains (0, O, 1, I, L, punctuation, non-Latin letters). */
    data object InvalidCharacter : ShareCodeInput
    /** More than 8 characters. */
    data object TooLong : ShareCodeInput
    data class Complete(val code: ShortCode) : ShareCodeInput

    /** Catalog key of the hint under the field (null when there is nothing to say). `share.code.remaining` takes the count. */
    val messageKey: String?
        get() = when (this) {
            Empty, is Complete -> null
            is Incomplete -> "share.code.remaining"
            InvalidCharacter -> "share.code.invalidCharacter"
            TooLong -> "share.code.tooLong"
        }

    companion object {
        private fun isIgnored(c: Char) =
            Character.isSpaceChar(c) || c in '\t'..'\r' || c == '\u0085' || c == '-' || c in '\u2010'..'\u2015' || c == '\u2212'

        fun evaluate(text: String): ShareCodeInput {
            val symbols = text.filterNot(::isIgnored)
            // Only ASCII is upper-cased: "ı".uppercase() would become a Latin "I".
            if (symbols.any { (if (it in 'a'..'z') it.uppercaseChar() else it) !in ShortCode.alphabet }) return InvalidCharacter
            return when {
                symbols.isEmpty() -> Empty
                symbols.length > ShortCode.length -> TooLong
                symbols.length < ShortCode.length -> Incomplete(ShortCode.length - symbols.length)
                else -> ShortCode.normalize(text)?.let(::Complete) ?: InvalidCharacter
            }
        }
    }
}

/** How a timetable is shared: inline when the compressed payload fits the inline budget, otherwise uploaded for a short code. */
sealed interface SharePlan {
    data class Inline(val link: ShareLink) : SharePlan
    data class Upload(val envelope: String) : SharePlan

    companion object {
        /** Bytes a QR code holds in byte mode at correction level L (version 40). SHARE_FORMAT §2. */
        const val qrByteCapacity = 2953

        fun make(envelope: ShareEnvelope): SharePlan =
            if (envelope.route == ShareRoute.inline) Inline(ShareLink.Inline(envelope.text)) else Upload(envelope.text)

        /**
         * The inline link offered when the upload fails, if it still fits one QR code (the sheet's QR and a link a messenger keeps whole); null
         * when it does not.
         */
        fun fallback(envelope: String, configuration: ShareConfiguration = ShareConfiguration.default): ShareLink? =
            ShareLink.Inline(envelope).takeIf { it.urlString(configuration).toByteArray().size <= qrByteCapacity }
    }
}

/** Why the share service could not store or return a timetable, in the words the user sees. */
enum class ShareServiceProblem(val messageKey: String) {
    offline("share.service.offline"),
    timedOut("share.service.timedOut"),
    rateLimited("share.service.rateLimited"),
    notFound("share.service.notFound"),
    tooLarge("share.error.tooLarge"),
    unavailable("share.service.unavailable"),
    invalidResponse("share.service.invalidResponse"),
}

data class ShareServiceException(val problem: ShareServiceProblem) : Exception(problem.name)

/**
 * The share Worker's contract: `POST /v1/share {v:1,payload}` → 201 `{code,url,expiresAt}`; `GET /v1/share/:code` → 200 `{v:1,payload}`;
 * errors `{error}` with 400/404/413/415/429/503.
 */
object ShareService {
    /** The one place the service's domain comes from. */
    val configuration: ShareConfiguration = ShareConfiguration.default
    const val requestTimeoutSeconds = 15
    /** The longest response worth reading: an envelope and the JSON around it. */
    const val maxResponseBytes = ShareLimits.maxEnvelopeBytes + 256

    val uploadURL: String get() = "https://${configuration.domain}/v1/share"
    fun fetchURL(code: ShortCode): String = "$uploadURL/${code.rawValue}"

    /** `{"payload":"<envelope>","v":1}`. */
    fun uploadBody(envelope: String): ByteArray = TabulaJSON.encode(jsonObject("payload" to envelope, "v" to 1))

    /** The code of a successful upload. The service's own `url` is ignored: links are built from [configuration]. */
    fun decodeUpload(status: Int, data: ByteArray): ShortCode = decode(status, 201, data) { it.need("code", ShortCode) }

    /** The envelope stored under a code (still untrusted: decode it with `ShareImport.decode`). */
    fun decodeFetch(status: Int, data: ByteArray): String = decode(status, 200, data) { body ->
        if (body.need("v", Decode.int) != 1) throw DecodingError("unknown version")
        body.need("payload", Decode.string)
    }

    private fun <T> decode(status: Int, expected: Int, data: ByteArray, read: (JSONValue) -> T): T {
        if (status != expected) throw ShareServiceException(problem(status))
        try {
            if (data.size <= maxResponseBytes) return read(TabulaJSON.parse(data))
        } catch (_: DecodingError) {
        }
        throw ShareServiceException(ShareServiceProblem.invalidResponse)
    }

    fun problem(status: Int): ShareServiceProblem = when (status) {
        404 -> ShareServiceProblem.notFound
        413 -> ShareServiceProblem.tooLarge
        429 -> ShareServiceProblem.rateLimited
        in 500..599 -> ShareServiceProblem.unavailable
        else -> ShareServiceProblem.invalidResponse
    }
}

/** What the import preview shows before anything is written. */
data class ShareImportSummary(
    val name: String,
    val emoji: String?,
    /** Subject names in the sender's order, then by name. */
    val subjectNames: List<String>,
    val lessonCount: Int,
    val bellSchedules: List<Schedule>,
    /** Lessons that overlap another lesson in the weekly template. */
    val conflictCount: Int,
    val includesTasks: Boolean,
    val taskCount: Int,
    val examCount: Int,
    val warnings: List<ShareWarning>,
) {
    data class Schedule(val name: String, val periods: List<Period>)
    data class Period(val start: LocalTime, val end: LocalTime)

    companion object {
        /** Validates [payload] (throws [ShareError]) and resolves it in a scratch database to count conflicts. */
        fun of(payload: SharePayloadV1, context: CalendarContext): ShareImportSummary {
            val preview = ShareImport.preview(payload)
            val imported = ShareImport.materialize(payload, SequentialIDGenerator(namespace = 0x5348), HybridLogicalClock(0x5348u), Instant.EPOCH)
            val scratch = imported.inserted(into = TabulaDatabase(settings = AppSettings.untouchedDefaults))
            val conflicts = ScheduleResolver.of(scratch, imported.timetable.id, context)?.let(ConflictDetector::templateConflicts).orEmpty()
            return ShareImportSummary(
                name = preview.timetableName, emoji = preview.emoji,
                subjectNames = payload.subjects
                    .sortedWith(compareBy<ShareSubject> { it.sortIndex ?: Int.MAX_VALUE }.thenComparator { a, b -> compareScalars(a.name.lowercase(), b.name.lowercase()) })
                    .map { it.name },
                lessonCount = preview.lessonCount,
                bellSchedules = payload.bellSchedules.map { schedule ->
                    Schedule(schedule.name, schedule.periods.filter { it.kind == PeriodKind.lesson }
                        .sortedWith(compareBy({ it.start }, { it.end })).map { Period(it.start, it.end) })
                },
                conflictCount = conflicts.flatMap { it.lessonIDs }.toSet().size,
                includesTasks = preview.includesTasks, taskCount = preview.taskCount, examCount = preview.examCount, warnings = preview.warnings,
            )
        }
    }
}

/**
 * A calendar result with exams and no lessons into the existing timetable [to] (STUDENT_TOOLS.md §4.1): the exams get that timetable's
 * subjects ([calendarExams]), ones already there are skipped; nothing else changes. One mutation, so one step. A deleted or missing
 * timetable → [MutationError.NotFound] (the model refuses a read-only store itself).
 */
fun DatabaseMutation.Companion.addCalendarExams(exams: List<ShareExam>, to: EntityID<Timetable>) = DatabaseMutation(label = "add calendar exams") { database, clock, now ->
    if (database.timetables.none { it.id == to && !it.isDeleted }) throw MutationError.NotFound(EntityType.timetable, to.uuid)
    database.copy(exams = database.exams + calendarExams(exams, to, database, SystemIDGenerator(), clock, now).exams)
}

/**
 * Adds the shared timetable as a new timetable, or in place of [replacing] (same position; the old timetable is deleted like "Delete
 * Timetable": its tasks and exams stay, unlinked). The new timetable becomes active and onboarding counts as finished; [profile] is set when
 * given (import from onboarding).
 *
 * An import that finishes onboarding into a database without live reminder rules gets the profile's preset rules, as onboarding would; after
 * onboarding, rules the user deleted stay deleted. A [replacing] timetable that no longer exists is an error ([MutationError.NotFound]), never
 * a silent add. [startsFromScratch] only when nothing is stored yet (first launch), so the model accepts it without a base.
 */
fun DatabaseMutation.Companion.importShared(
    payload: SharePayloadV1, replacing: EntityID<Timetable>? = null, profile: UserProfile? = null, startsFromScratch: Boolean = false,
) = DatabaseMutation(
    label = if (replacing == null) "import shared timetable" else "import shared timetable (replace)", replacesDatabase = startsFromScratch,
) { database, clock, now ->
    val replaced = replacing?.let { id ->
        database.timetables.firstOrNull { it.id == id && !it.isDeleted } ?: throw MutationError.NotFound(EntityType.timetable, id.uuid)
    }
    fun TabulaDatabase.applying(steps: List<DatabaseMutation>) = steps.fold(this) { current, mutation -> mutation.step(current, clock, now) }
    val append = if (replaced == null) TimetableManagement.appendIndex(database) else null
    val ids = SystemIDGenerator()
    val prepared = database.applying(append?.steps.orEmpty())
    val imported = ShareImport.materialize(payload, ids, clock, now, sortIndex = append?.sortIndex ?: replaced!!.sortIndex)
    var result = imported.inserted(into = prepared)
    if (replaced != null) result = result.applying(listOfNotNull(TimetableManagement.deleteMutation(replaced.id, result)))
    if (result.settings.onboardingCompletedAt == null && result.reminderRules.all { it.isDeleted }) {
        val presets = ProfilePreset.of(profile ?: result.settings.profile).reminderRules
        result = result.copy(reminderRules = result.reminderRules + presets.map { it.makeRule(ids.next(), EntityMeta.created(at = clock.tick(now))) })
    }
    result.applying(listOf(DatabaseMutation.settings {
        it.copy(
            activeTimetableID = imported.timetable.id, onboardingCompletedAt = it.onboardingCompletedAt ?: now, profile = profile ?: it.profile,
        )
    }))
}
