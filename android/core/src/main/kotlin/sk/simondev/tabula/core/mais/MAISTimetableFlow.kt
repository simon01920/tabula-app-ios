package sk.simondev.tabula.core.mais

import sk.simondev.tabula.core.support.*

// The public timetable of a MAIS portal as pure state (SCHOOL_SYNC_MAIS §1): faculty → term → programme → year → groups → export. Each
// picker is the server's own `<select>`; choosing posts the form back with the picker's `akcia`, and the next page brings the next
// picker's options. Options are read, never guessed (term IDs change every term). A saved `MAISChoice` walks the same steps without
// asking and stops with `ChoiceGone` when the university no longer offers one of its values.

enum class MAISStep(
    internal val field: String,
    /** The `akcia` the page's own `onchange` sends; groups have none. */
    internal val action: String?,
) {
    faculty("zvolenaFakultaId", "zmen_fakultu"),
    term("zvoleneObdobieId", "zmen_obdobie"),
    programme("zvolenyStudijnyProgramStudiaId", "zmen_sps"),
    year("zvolenyRokStudiaPoradie", "zmen_rok_studia"),
    groups("zvoleneSkupinyRozvrhovychJednotiekIds", null);

    val l10nKey: String get() = "mais.step.$name"
}

data class MAISOption(val value: String, val label: String)

/** The values picked so far; kept with the connection to refresh without asking. */
data class MAISChoice(
    val faculty: String? = null,
    val term: String? = null,
    val programme: String? = null,
    val year: String? = null,
    /** Null = not chosen yet; empty = no group (the timetable of the recommended study plan). */
    val groups: List<String>? = null,
    /** Groups chosen in the exported file (`MAISCalendar.groups`), one or more per level. */
    val fileGroups: List<String>? = null,
) : JSONEncodable {
    internal operator fun get(step: MAISStep): String? = when (step) {
        MAISStep.faculty -> faculty
        MAISStep.term -> term
        MAISStep.programme -> programme
        MAISStep.year -> year
        MAISStep.groups -> null
    }

    internal fun with(step: MAISStep, value: String?): MAISChoice = when (step) {
        MAISStep.faculty -> copy(faculty = value)
        MAISStep.term -> copy(term = value)
        MAISStep.programme -> copy(programme = value)
        MAISStep.year -> copy(year = value)
        MAISStep.groups -> this
    }

    /**
     * `SchoolSnapshot.scope` of this choice. [connection] is the app's stable key of the connection (a UUID made when it was added), not a
     * number of the school's. A term is its own timetable (an export holds one term), so the last term stays as it was; another group or
     * programme of the same connection updates the same timetable.
     */
    fun scope(university: MAISUniversity, connection: String): String = "${university.id}|$connection|term:${term.orEmpty()}"

    override fun toJSON() = jsonObject(
        "faculty" to faculty, "term" to term, "programme" to programme, "year" to year, "groups" to groups, "fileGroups" to fileGroups,
    )

    companion object : JSONDecodable<MAISChoice> {
        override fun fromJSON(json: JSONValue) = MAISChoice(
            json.opt("faculty", Decode.string), json.opt("term", Decode.string), json.opt("programme", Decode.string), json.opt("year", Decode.string),
            json.opt("groups", Decode.list(Decode.string)), json.opt("fileGroups", Decode.list(Decode.string)),
        )
    }
}

sealed interface MAISFlowState {
    /** Send this and give the answer to `read`. */
    data class Send(val request: MAISRequest) : MAISFlowState
    /** Ask the user (one value; several for `groups`), then call `choose`. [selected] is what the page has selected. */
    data class Ask(val step: MAISStep, val options: List<MAISOption>, val selected: List<String>) : MAISFlowState
    /** The exported calendar (iCalendar; MAIS sends it as `application/plain`): `MAISCalendar.read`. */
    data class Calendar(val data: Data) : MAISFlowState
}

/** Stateful (Swift: a struct with `mutating` functions): one run, one thread. The functions throw [MAISError]. */
class MAISTimetableFlow(val university: MAISUniversity, choice: MAISChoice = MAISChoice()) {
    var choice: MAISChoice = choice
        private set
    /** The step [choose] answers, or the one whose saved value is gone after `ChoiceGone`. */
    var step: MAISStep? = null
        private set
    private var form: HTML.Form? = null
    private var options: List<MAISOption> = emptyList()
    private var isAsking = false
    private var isExporting = false
    private var lastPosted: MAISFormField? = null
    private var sent = 0
    private var redirects = 0

    /** For a caller that keeps the next step only when it worked. */
    fun copy(): MAISTimetableFlow = MAISTimetableFlow(university, choice).also {
        it.step = step
        it.form = form
        it.options = options
        it.isAsking = isAsking
        it.isExporting = isExporting
        it.lastPosted = lastPosted
        it.sent = sent
        it.redirects = redirects
    }

    /** The last page's hidden fields stay out of logs. */
    override fun toString(): String = "MAISTimetableFlow(${university.id}, step: ${step ?: "-"})"

    internal val page: String get() = MAISUniversity.page(university.portal ?: "https://invalid.invalid/", "rozvrhy.mais")

    /** The first request: the timetable page (it also starts the session). */
    fun start(): MAISRequest {
        if (university.portal == null || !university.hasPublicTimetable) throw MAISError.NoTimetable
        return counted(MAISRequest.get(page))
    }

    private fun counted(request: MAISRequest): MAISRequest {
        sent += 1
        if (sent > maxRequests) throw MAISError.PageChanged
        return request
    }

    /** The export's redirect: exactly the portal's "report.htm" (SCHOOL_SYNC_MAIS §1), HTTPS, no query, fragment or escapes. */
    internal fun allowsRedirect(to: String): Boolean {
        val portal = university.portal ?: return false
        val url = MAISUniversity.parse(to)
        return url != null && MAISUniversity.isOnHost(url, of = portal) && url.rawFragment == null && url.rawQuery == null &&
            url.rawPath == MAISUniversity.parse(MAISUniversity.page(portal, "report.htm"))?.rawPath
    }

    /** Reads the answer to the last request. */
    fun read(response: MAISResponse): MAISFlowState {
        val address = MAISUniversity.parse(response.url)
        if (!MAISUniversity.isOnHost(address, of = university.portal)) throw MAISError.NotAllowed
        if (response.body.count > HTML.maxBytes) throw MAISError.TooLarge
        if (isExporting) {
            if (response.status in 300..399) {
                val next = response.location?.ifEmpty { null }?.let(MAISUniversity::parse)?.let { address!!.resolve(it).toString() }
                if (next == null || !allowsRedirect(next)) throw MAISError.NotAllowed
                redirects += 1
                if (redirects > maxRedirects) throw MAISError.PageChanged
                return MAISFlowState.Send(counted(MAISRequest.get(next, referer = page)))
            }
            check(response.status)
            if (response.body.count == 0) throw MAISError.EmptyAnswer
            if (!MAISCalendar.isCalendar(response.body.bytes)) throw MAISError.NotACalendar
            isExporting = false
            return MAISFlowState.Calendar(response.body)
        }
        if (response.status == 404 || response.status == 410) throw MAISError.NoTimetable
        check(response.status)
        if (response.body.count == 0) throw MAISError.EmptyAnswer
        // Trnava and DTI answer the timetable address with their home page.
        if ("/rozvrhy.mais" !in response.url) throw MAISError.NoTimetable
        val forms = HTML.forms(HTML.tokens(response.body.bytes) ?: throw MAISError.TooLarge)
        form = forms.firstOrNull { form -> MAISStep.entries.all { form.select(it.field) != null } } ?: run {
            // No timetable form at all (a home page at the same address) is no timetable; part of one is a changed page.
            val isPartial = forms.any { form -> form.id == "mainForm" || MAISStep.entries.any { form.select(it.field) != null } }
            throw if (isPartial) MAISError.PageChanged else MAISError.NoTimetable
        }
        return next()
    }

    /** Answers the step [read] asked. */
    fun choose(values: List<String>): MAISRequest {
        val step = step
        if (step == null || !isAsking || !options.map { it.value }.containsAll(values) || step != MAISStep.groups && values.size != 1) throw MAISError.NotAllowed
        isAsking = false
        if (step == MAISStep.groups) {
            choice = choice.copy(groups = values)
            return export()
        }
        choice = choice.with(step, values[0])
        for (later in MAISStep.entries.drop(step.ordinal + 1)) choice = choice.with(later, null)
        choice = choice.copy(groups = null)
        return post(step, values[0])
    }

    private fun next(): MAISFlowState {
        val form = form ?: throw MAISError.PageChanged
        for (step in MAISStep.entries) {
            val select = form.select(step.field)!!
            val offered = select.options.filter { it.value.trimSpaces().isNotEmpty() }.map { MAISOption(it.value, it.label) }
            val selected = select.options.filter { it.isSelected && it.value.isNotEmpty() }.map { it.value }
            this.step = step
            options = offered
            if (step == MAISStep.groups) {
                val wanted = choice.groups
                if (wanted != null) {
                    if (!offered.map { it.value }.containsAll(wanted)) throw MAISError.ChoiceGone
                    return MAISFlowState.Send(export())
                }
                if (offered.isEmpty()) {
                    choice = choice.copy(groups = emptyList())
                    return MAISFlowState.Send(export())
                }
                isAsking = true
                return MAISFlowState.Ask(step, offered, selected)
            }
            val wanted = choice[step] ?: offered.singleOrNull()?.value
            if (wanted != null) {
                if (offered.none { it.value == wanted }) throw MAISError.ChoiceGone
                choice = choice.with(step, wanted)
                if (selected == listOf(wanted)) continue
                return MAISFlowState.Send(post(step, wanted))
            }
            if (offered.isEmpty()) throw MAISError.NothingOffered
            isAsking = true
            return MAISFlowState.Ask(step, offered, selected)
        }
        throw MAISError.PageChanged
    }

    private fun post(step: MAISStep, value: String): MAISRequest {
        // The page still showing the old value after the post means the server ignored it: stop instead of posting forever.
        val field = MAISFormField(step.field, value)
        if (lastPosted == field) throw MAISError.PageChanged
        lastPosted = field
        return counted(MAISRequest.post(page, form!!.submission(mapOf(step.field to listOf(value), "akcia" to listOf(step.action!!))), referer = page))
    }

    private fun export(): MAISRequest {
        isExporting = true
        val values = hashMapOf(
            "akcia" to listOf("vytlac_kalendar"), "searchRadio" to listOf("S"), "typRadio" to listOf("typ_tyzdenny"),
            MAISStep.groups.field to choice.groups.orEmpty(),
        )
        for (step in MAISStep.entries) if (step != MAISStep.groups) values[step.field] = listOf(choice[step].orEmpty())
        return counted(MAISRequest.post(page, form!!.submission(values), referer = page))
    }

    companion object {
        /** A whole run (every picker, the export and its redirects) needs about 9 requests; more means the page loops. */
        internal const val maxRequests = 12
        internal const val maxRedirects = 3

        private fun check(status: Int) { if (status !in 200..299) throw MAISError.Unavailable }
    }
}
