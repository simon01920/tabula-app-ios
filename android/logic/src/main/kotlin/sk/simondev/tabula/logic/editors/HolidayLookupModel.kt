package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalDateRange
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.holidays.*
import sk.simondev.tabula.core.model.BreakKind

/**
 * State of the "Find Holidays" page. The view sends the requests this model asks for and hands the answers back; an answer to an outdated
 * question is ignored. Every change returns a new model.
 */
@ConsistentCopyVisibility
data class HolidayLookupModel private constructor(
    val today: LocalDate,
    /** The app language ("sk", "sr-Latn"). */
    val language: String,
    val enabledDays: Set<Weekday>,
    val existing: List<LocalDateRange>,
    /** ISO country code, or null when the device region has no source. */
    val country: String?,
    /** Regions of the picker; empty = no picker. */
    val regions: List<HolidayRegion> = emptyList(),
    val region: String? = null,
    val phase: Phase = Phase.idle,
    val candidates: List<HolidayCandidate> = emptyList(),
    val notices: List<Notice> = emptyList(),
    private val entries: List<HolidayEntry> = emptyList(),
    private val pending: List<HolidayRequest> = emptyList(),
) {
    enum class Phase { idle, loading, loaded, failed }

    /** What the page says above the list, besides the holidays that did arrive. */
    enum class Notice {
        publicFailed, schoolFailed, noPublic,
        /** Argument: the country's name. */
        noSchool;

        val l10nKey: String get() = "holidays.notice.$name"
    }

    /** The new state and the [requests] to send; none = done. */
    data class Step(val model: HolidayLookupModel, val requests: List<HolidayRequest>)

    // Choices

    /** Changes the country and clears everything that belonged to the old one. */
    fun selectingCountry(country: String): HolidayLookupModel =
        if (country == this.country || country !in HolidayLookup.countries) this
        else HolidayLookupModel(today, language, enabledDays, existing, country)

    /** Changes the region; holidays already found are matched again (ticks start over). */
    fun selectingRegion(region: String?): HolidayLookupModel = if (region == this.region) this else copy(region = region).matched()

    /**
     * The request for the region picker, or null when the country has none. Sent only after the user opened the page's lookup, like every
     * request here.
     */
    val regionsRequest: HolidayRequest? get() = country?.let { HolidayLookup.regionsRequest(it, language) }

    /** Takes the answer to [request] (null = failed: the page works without a region picker). */
    fun receivingRegions(data: ByteArray?, request: HolidayRequest): HolidayLookupModel {
        if (request != regionsRequest || data == null) return this
        return copy(regions = orNull { HolidayLookup.regions(data, language) }.orEmpty())
    }

    // Lookup

    /** Starts a lookup. */
    fun finding(): Step {
        val country = country ?: return Step(this, emptyList())
        val requests = HolidayLookup.requests(country, language, today)
        return Step(copy(phase = Phase.loading, candidates = emptyList(), notices = emptyList(), entries = emptyList(), pending = requests), requests)
    }

    /** Takes the answers to [requests] (a missing one failed). */
    fun receiving(answers: Map<HolidayRequest, ByteArray>, requests: List<HolidayRequest>): Step {
        if (phase != Phase.loading || requests != pending || country == null) return Step(this, emptyList())
        var hasFailedPublic = false
        val entries = ArrayList(entries)
        val notices = ArrayList(notices)
        for (request in requests) {
            val found = answers[request]?.let { data -> orNull { HolidayLookup.entries(data, request, language, today) } }
            entries += found.orEmpty()
            if (found == null) {
                if (request.kind == HolidayRequest.Kind.OpenHolidays(BreakKind.vacation)) notices += Notice.schoolFailed else hasFailedPublic = true
            }
        }
        val hasPublic = entries.any { it.kind == BreakKind.holiday }
        if (requests.firstOrNull()?.kind != HolidayRequest.Kind.Nager && !hasPublic) {
            val next = HolidayLookup.nagerRequests(country, today)
            return Step(copy(entries = entries, notices = notices, pending = next), next)
        }
        if (hasFailedPublic) notices.add(0, Notice.publicFailed) else if (!hasPublic) notices.add(0, Notice.noPublic)
        if (Notice.schoolFailed !in notices && entries.none { it.kind == BreakKind.vacation }) notices += Notice.noSchool
        val hasFailed = entries.isEmpty() && (Notice.publicFailed in notices || Notice.schoolFailed in notices)
        val done = copy(phase = if (hasFailed) Phase.failed else Phase.loaded, notices = notices, entries = entries, pending = emptyList())
        return Step(done.matched(), emptyList())
    }

    private fun matched() = copy(candidates = HolidayLookup.candidates(entries, region, enabledDays, existing))

    private fun <T> orNull(body: () -> T): T? = try {
        body()
    } catch (_: HolidayLookupError) {
        null
    }

    // Ticks

    /** Ticks or unticks a holiday; one that is already in the timetable stays as it is. */
    fun toggling(id: String): HolidayLookupModel =
        copy(candidates = candidates.map { if (it.id == id && !it.isAlreadyAdded) it.copy(isSelected = !it.isSelected) else it })

    /** The candidates of one group of the list. */
    fun candidates(of: BreakKind): List<HolidayCandidate> = candidates.filter { it.kind == of }

    /** What "Add N Holidays" adds. */
    val selected: List<HolidayCandidate> get() = candidates.filter { it.isSelected }

    companion object {
        /** [existing]: the ranges of the draft's breaks and of the global breaks. */
        fun of(deviceRegion: String?, language: String, today: LocalDate, enabledDays: Set<Weekday>, existing: List<LocalDateRange>) =
            HolidayLookupModel(today, language, enabledDays, existing, deviceRegion?.uppercase()?.takeIf { it in HolidayLookup.countries })
    }
}
