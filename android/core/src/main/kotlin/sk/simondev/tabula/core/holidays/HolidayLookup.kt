package sk.simondev.tabula.core.holidays

import sk.simondev.tabula.core.calendar.*
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.model.BreakKind
import sk.simondev.tabula.core.share.ShareLimits
import sk.simondev.tabula.core.share.ShareText
import sk.simondev.tabula.core.share.ShareValidator
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.SyncJSONParser

// Holidays by country (docs/specs/STUDENT_TOOLS.md §1): request URLs, lenient decoding, region matching, merging.
// Pure: the app sends the requests (HTTPS, no cookies or cache, 15 s, 2 MB) and hands the bytes back.

/** One GET request of the holiday lookup. Its URL carries country, language and dates, nothing else. */
data class HolidayRequest(val kind: Kind, val url: String) {
    sealed interface Kind {
        /** The country's regions, for the picker. */
        data object Regions : Kind
        /** OpenHolidays: `BreakKind.holiday` = public holidays, `BreakKind.vacation` = school holidays. */
        data class OpenHolidays(val kind: BreakKind) : Kind
        /** Nager.Date: the public holidays of one calendar year. */
        data object Nager : Kind
    }
}

/** A region (or community) a holiday can be limited to. In tree order; [depth] 0 = top level. */
data class HolidayRegion(val code: String, val name: String, val depth: Int)

/** One holiday as a service reported it, before region and weekday are applied. */
data class HolidayEntry(
    val name: String,
    val range: LocalDateRange,
    /** `holiday` or `vacation`. */
    val kind: BreakKind,
    val isNationwide: Boolean,
    /** Region codes it applies to (empty when nationwide or not stated). */
    val codes: List<String>,
    /** Only some schools of the region, or half a day: offered, never ticked in advance. */
    val isPartial: Boolean,
    /** From Nager.Date, whose region codes can differ from the picker's. */
    val isNager: Boolean,
)

/** A holiday offered to the user. */
data class HolidayCandidate(
    val name: String,
    val range: LocalDateRange,
    /** `holiday` (public) or `vacation` (school). */
    val kind: BreakKind,
    /** Not nationwide. */
    val isRegional: Boolean,
    val isSelected: Boolean,
    /** A live break of the timetable or a global one covers the same dates. */
    val isAlreadyAdded: Boolean,
) {
    val id: String get() = "${kind.rawValue}|$range|$name"
}

/** The answer was not a holiday list. */
class HolidayLookupError : Exception("not a holiday list")

object HolidayLookup {
    /** Countries of openholidaysapi.org (checked 2026-12-28). */
    val openHolidaysCountries: List<String> =
        "AD AL AT BE BG BR BY CH CZ DE EE ES FR HR HU IE IT LI LT LU LV MC MD MT MX NL PL PT RO RS SE SI SK SM VA ZA".split(' ')

    /** Countries of date.nager.at (checked 2026-12-28); a superset of [openHolidaysCountries]. */
    val countries: List<String> = (
        "AD AG AI AL AM AO AR AT AU AW AX BA BB BD BE BF BG BH BI BJ BL BM BO BQ BR BS BW BY BZ CA CC CD CF CG CH CI CK CL CM CN " +
            "CO CR CU CV CW CX CY CZ DE DJ DK DM DO DZ EC EE EG ER ES ET FI FK FM FO FR GA GB GD GE GF GG GH GI GL GM GN GP GQ GR GT " +
            "GW GY HK HN HR HT HU ID IE IM IQ IS IT JE JM JP KE KH KI KM KN KR KY KZ LC LI LR LS LT LU LV LY MA MC MD ME MF MG MH MK " +
            "ML MN MP MQ MR MS MT MW MX MZ NA NC NE NF NG NI NL NO NR NU NZ PA PE PF PG PH PL PM PN PR PT PW PY RO RS RU RW SB SC SD " +
            "SE SG SH SI SJ SK SL SM SN SO SR SS ST SV SX SY SZ TC TD TG TK TN TO TR TT TV TZ UA UG US UY VA VC VE VG VI VN VU WF WS " +
            "YE ZA ZM ZW"
        ).split(' ')

    // Requests

    /** The looked-up dates: [today] and the 12 months after it. */
    fun window(today: LocalDate): LocalDateRange =
        LocalDateRange(today, LocalDate.of(today.year + 1, today.month, today.day) ?: today.adding(days = 365))

    /** The region list of [country]; null when no source has regions. Belgium's school holidays go by community. */
    fun regionsRequest(country: String, language: String): HolidayRequest? =
        if (country !in openHolidaysCountries) null
        else HolidayRequest(HolidayRequest.Kind.Regions, openHolidays(if (country == "BE") "Groups" else "Subdivisions", country, language))

    /** The requests that answer "Find Holidays"; empty for an unknown country. [language] is the app language ("sk"). */
    fun requests(country: String, language: String, today: LocalDate): List<HolidayRequest> {
        if (country !in openHolidaysCountries) return nagerRequests(country, today)
        val window = window(today)
        return listOf("PublicHolidays" to BreakKind.holiday, "SchoolHolidays" to BreakKind.vacation).map { (path, kind) ->
            HolidayRequest(HolidayRequest.Kind.OpenHolidays(kind), openHolidays(path, country, language, window))
        }
    }

    /**
     * Public holidays from Nager.Date. Also the second try when OpenHolidays fails or has no public holidays yet (Spain had none for
     * 2027 in December 2026).
     */
    fun nagerRequests(country: String, today: LocalDate): List<HolidayRequest> {
        if (country !in countries) return emptyList()
        val window = window(today)
        return (window.start.year..window.end.year).map {
            HolidayRequest(HolidayRequest.Kind.Nager, "https://date.nager.at/api/v3/PublicHolidays/$it/$country")
        }
    }

    private fun openHolidays(path: String, country: String, language: String, window: LocalDateRange? = null): String {
        val letters = languageCode(language)
        val code = if (letters.length == 2 && letters.all { it in 'A'..'Z' }) letters else "EN"
        val dates = window?.let { "&validFrom=${it.start}&validTo=${it.end}" }.orEmpty()
        return "https://openholidaysapi.org/$path?countryIsoCode=$country&languageIsoCode=$code$dates"
    }

    private fun languageCode(language: String): String = language.take(2).uppercase()

    // Decoding

    /** The regions of a `Regions` answer, two levels deep, by name. Throws [HolidayLookupError]. */
    fun regions(data: ByteArray, language: String): List<HolidayRegion> {
        fun flatten(items: List<JSONValue>, depth: Int): List<HolidayRegion> = items.mapNotNull { item ->
            val code = item["code"]?.stringValue ?: return@mapNotNull null
            val name = text(item["name"], language) ?: return@mapNotNull null
            HolidayRegion(code, name, depth) to list(item["children"])
        }.sortedWith { a, b ->
            compareScalars(ImportText.fold(a.first.name), ImportText.fold(b.first.name)).takeIf { it != 0 } ?: compareScalars(a.first.code, b.first.code)
        }.flatMap { (region, children) -> listOf(region) + if (depth == 0) flatten(children, 1) else emptyList() }
        return flatten(items(data), 0)
    }

    private class Parsed(val entry: HolidayEntry, val isDayOff: Boolean)

    /**
     * The holidays of one answer. Malformed entries are skipped; an answer without a single readable one is an error
     * ([HolidayLookupError]).
     */
    fun entries(data: ByteArray, request: HolidayRequest, language: String, today: LocalDate): List<HolidayEntry> {
        val items = items(data)
        val window = window(today)
        val parsed = items.mapNotNull { item ->
            when (val kind = request.kind) {
                HolidayRequest.Kind.Regions -> null
                is HolidayRequest.Kind.OpenHolidays -> openHolidaysEntry(item, kind.kind, language)
                HolidayRequest.Kind.Nager -> nagerEntry(item, language)
            }
        }
        if (parsed.isEmpty() && items.isNotEmpty()) throw HolidayLookupError()
        return parsed.filter { it.isDayOff && it.entry.range.overlaps(window) }.map { it.entry }
    }

    private fun openHolidaysEntry(item: JSONValue, kind: BreakKind, language: String): Parsed? {
        val start = date(item["startDate"]) ?: return null
        val end = date(item["endDate"]) ?: return null
        if (start > end || start.days(to = end) > 366) return null
        val name = text(item["name"], language) ?: return null
        val isNationwide = item["nationwide"] == JSONValue.Bool(true)
        // "DE-MV-BBS" is a kind of school inside a region; "BE-FR" and "NL-NO" are places.
        val (places, schools) = list(item["groups"]).partition { it["code"]?.stringValue.orEmpty().parts('-').size < 3 }
        val comment = if (isNationwide) null else text(item["comment"], language)
        val detail = comment ?: if (schools.isEmpty()) null else schools.mapNotNull { it["shortName"]?.stringValue }.joinToString(", ")
        val entry = HolidayEntry(
            clean(if (detail == null) name else "$name ($detail)"), LocalDateRange(start, end), kind, isNationwide,
            if (isNationwide) emptyList() else (list(item["subdivisions"]) + places).mapNotNull { it["code"]?.stringValue },
            isPartial = item["temporalScope"]?.stringValue == "HalfDay" || comment != null || schools.isNotEmpty(), isNager = false,
        )
        // Not "Optional", "EndOfLessons" (a last school day) or "BackToSchool".
        return Parsed(entry, item["type"]?.stringValue in listOf("Public", "School"))
    }

    private fun nagerEntry(item: JSONValue, language: String): Parsed? {
        val day = date(item["date"]) ?: return null
        val local = item["localName"]?.stringValue?.let(::nonEmpty)
        val english = item["name"]?.stringValue?.let(::nonEmpty)
        // The local name is what the school calendar says; an English reader gets English unless it is plain Latin.
        val prefersEnglish = language.startsWith("en") && local?.any { it > '\u007F' } == true
        val name = (if (prefersEnglish) english ?: local else local ?: english) ?: return null
        val types = list(item["types"]).mapNotNull { it.stringValue }
        val entry = HolidayEntry(
            name, LocalDateRange(day), BreakKind.holiday, isNationwide = item["global"] == JSONValue.Bool(true),
            codes = list(item["counties"]).mapNotNull { it.stringValue }, isPartial = false, isNager = true,
        )
        return Parsed(entry, "Public" in types || "School" in types)
    }

    private fun items(data: ByteArray): List<JSONValue> {
        val parsed = try {
            SyncJSONParser.parse(data)
        } catch (_: DecodingError) {
            null
        }
        return (parsed as? JSONValue.Array)?.items ?: throw HolidayLookupError()
    }

    private fun list(value: JSONValue?): List<JSONValue> = (value as? JSONValue.Array)?.items.orEmpty()

    private fun date(value: JSONValue?): LocalDate? =
        value?.stringValue?.let(LocalDate::parse)?.takeIf { it.year in ShareValidator.validYears }

    /** `[{"language":"SK","text":"…"}]`: the asked language, else English, else the first. */
    private fun text(value: JSONValue?, language: String): String? {
        val texts = list(value).mapNotNull { item ->
            item["text"]?.stringValue?.let(::nonEmpty)?.let { item["language"]?.stringValue?.uppercase() to it }
        }
        val wanted = languageCode(language)
        return (texts.firstOrNull { it.first == wanted } ?: texts.firstOrNull { it.first == "EN" } ?: texts.firstOrNull())?.second
    }

    private fun nonEmpty(text: String): String? = clean(text).ifEmpty { null }

    private fun clean(text: String): String = ShareText.sanitize(text.trimBlank(), ShareLimits.maxNameLength).text

    // Candidates

    /**
     * What the user can tick, by start, end and name. [existing] are the ranges of the breaks that already apply.
     *
     * Ticked in advance: nationwide holidays, and with a chosen [region] those of the region or an area around it. Holidays of only a
     * part of the region, or of some of its schools, are listed unticked; those of other regions are left out. Without a region every
     * regional holiday is listed unticked.
     */
    fun candidates(entries: List<HolidayEntry>, region: String?, enabledDays: Set<Weekday>, existing: List<LocalDateRange>): List<HolidayCandidate> {
        val added = existing.toSet()
        val byID = HashMap<String, HolidayCandidate>()
        for (entry in entries) {
            if (entry.range.dayCount < 7 && entry.range.days.none { it.weekday in enabledDays }) continue
            var isSelected = entry.isNationwide
            if (!entry.isNationwide && region != null) {
                isSelected = entry.codes.any { region == it || region.startsWith("$it-") }
                val isInside = entry.codes.any { it.startsWith("$region-") }
                if (!isSelected && !isInside && entry.codes.isNotEmpty() && !entry.isNager) continue
            }
            val isAdded = entry.range in added
            val candidate = HolidayCandidate(
                entry.name, entry.range, entry.kind, isRegional = !entry.isNationwide,
                isSelected = isSelected && !entry.isPartial && !isAdded, isAlreadyAdded = isAdded,
            )
            val other = byID[candidate.id]
            if (other == null || !other.isSelected && candidate.isSelected) byID[candidate.id] = candidate
        }
        val text = Comparator(::compareScalars)
        return byID.values.sortedWith(
            compareBy<HolidayCandidate>({ it.range.start }, { it.range.end }).thenBy(text) { it.name }.thenBy(text) { it.kind.rawValue },
        )
    }
}
