package sk.simondev.tabula.logic.schoolsync

import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.support.parts
import sk.simondev.tabula.core.support.trimSpaces

/**
 * "Find your university" (docs/specs/CALENDAR_LINKS.md §5): where a student finds the calendar link in their university's system. Only
 * systems whose steps the research files document (school_timetable-research: cz-unis.md, pl-unis.md, hu.md, ais.md); a help page only where
 * the research found one. Menu names stay in the system's own words inside the translated steps.
 */
@ConsistentCopyVisibility
data class CalendarLinkGuide private constructor(
    val id: String,
    val country: Country,
    /** The system's own name, shown as written. */
    val system: String,
    /** Universities named in the research, as written there (abbreviation and name), for the search. */
    val universities: List<String>,
    private val stepCount: Int,
    private val hasNote: Boolean,
    val help: String?,
) {
    /** The screen names them with `Locale.getDisplayCountry`. */
    enum class Country(val regionCode: String) { sk("SK"), cz("CZ"), pl("PL"), hu("HU") }

    val stepKeys: List<String> get() = (1..stepCount).map { "calendarLink.guide.$id.step$it" }
    val noteKey: String? get() = if (hasNote) "calendarLink.guide.$id.note" else null

    /** Every word of [query] is in the system's name or a university's name (case and accents ignored). */
    fun matches(query: String): Boolean {
        val text = ImportText.folding((listOf(system) + universities).joinToString(" "))
        return ImportText.folding(query).parts(' ').all { it in text }
    }

    companion object {
        /** The guides that match [query] (all of them for an empty query), in country order. */
        fun search(query: String): List<CalendarLinkGuide> = if (query.trimSpaces().isEmpty()) all else all.filter { it.matches(query) }

        val allL10nKeys: List<String> get() = all.flatMap { it.stepKeys + listOfNotNull(it.noteKey) }

        val all: List<CalendarLinkGuide> = listOf(
            // ais.md §3: Candle's group calendars are public .ics links (1BIN.ics opened, text/calendar).
            CalendarLinkGuide("candle", Country.sk, "Candle", listOf("UK – Univerzita Komenského v Bratislave, FMFI"), stepCount = 2, hasNote = false,
                help = "https://candle.fmph.uniba.sk/kruzky"),
            // cz-unis.md §3: official STAG help, current to 31.12.2026; the ten universities it names.
            CalendarLinkGuide("stag", Country.cz, "IS/STAG", listOf(
                "ZČU – Západočeská univerzita v Plzni", "UPOL – Univerzita Palackého v Olomouci",
                "JČU – Jihočeská univerzita v Českých Budějovicích", "OSU – Ostravská univerzita", "UHK – Univerzita Hradec Králové",
                "VFU – Veterinární univerzita Brno", "UJEP – Univerzita Jana Evangelisty Purkyně v Ústí nad Labem",
                "TUL – Technická univerzita v Liberci", "UPCE – Univerzita Pardubice", "UTB – Univerzita Tomáše Bati ve Zlíně",
            ), stepCount = 3, hasNote = false,
                help = "https://is-stag.zcu.cz/opencms/napoveda/stag-v-portalu/portal-doplnujici_kalendar.html"),
            // cz-unis.md §3: Rozvrh NG › Můj rozvrh › Export, confirmed by the Matfyz wiki (30.12.2026).
            // Note: SIS is reported to challenge requests that do not come from a person; phone requests are untested (RISKS).
            CalendarLinkGuide("sis", Country.cz, "SIS", listOf("UK – Univerzita Karlova"), stepCount = 3,
                hasNote = true, help = "https://wiki.matfyz.cz/SIS"),
            // cz-unis.md §2, §3: IS MU family, help seen (as search excerpts) for each of these.
            CalendarLinkGuide("ismu", Country.cz, "IS MU", listOf(
                "MU – Masarykova univerzita", "AMBIS", "SU – Slezská univerzita v Opavě", "VŠEM", "VŠTE – Vysoká škola technická a ekonomická",
                "VŠFS – Vysoká škola finanční a správní", "NEWTON", "JAMU – Janáčkova akademie múzických umění", "MVŠO", "UCP", "JABOK",
            ), stepCount = 2, hasNote = true, help = null),   // note: is.muni.cz answers plain requests with a check page (RISKS)
            // cz-unis.md §3: timetable.fit.cvut.cz/new › calendar icon.
            CalendarLinkGuide("fit", Country.cz, "ČVUT FIT", listOf("ČVUT – České vysoké učení technické v Praze, FIT"),
                stepCount = 2, hasNote = false, help = "https://timetable.fit.cvut.cz/new"),
            // pl-unis.md §3: Mój USOSweb › Plan zajęć › eksportuj, confirmed by the PANS Chełm guide and at Vistula (usos-widget);
            // the other USOS members are listed because they run USOSweb, where the menu is usually the same. Only the coming weeks.
            CalendarLinkGuide("usos", Country.pl, "USOS", listOf(
                "UW – Uniwersytet Warszawski", "UJ – Uniwersytet Jagielloński", "UAM – Uniwersytet im. Adama Mickiewicza w Poznaniu",
                "UŁ – Uniwersytet Łódzki", "UWr – Uniwersytet Wrocławski", "PW – Politechnika Warszawska", "PWr – Politechnika Wrocławska",
                "UKEN – Uniwersytet Komisji Edukacji Narodowej", "UMK – Uniwersytet Mikołaja Kopernika", "UŚ – Uniwersytet Śląski",
                "PolSl – Politechnika Śląska", "UMCS – Uniwersytet Marii Curie-Skłodowskiej", "UWM – Uniwersytet Warmińsko-Mazurski",
                "UEK – Uniwersytet Ekonomiczny w Krakowie", "PP – Politechnika Poznańska", "SGH – Szkoła Główna Handlowa",
                "UEP – Uniwersytet Ekonomiczny w Poznaniu", "UPWr – Uniwersytet Przyrodniczy we Wrocławiu",
                "WAT – Wojskowa Akademia Techniczna", "AGH – Akademia Górniczo-Hutnicza", "ZUT – Zachodniopomorski Uniwersytet Technologiczny",
                "PANS – Państwowa Akademia Nauk Stosowanych w Chełmie", "Vistula – Akademia Finansów i Biznesu Vistula",
            ), stepCount = 3, hasNote = true, help = null),
            // hu.md §3: the vendor's documentation (2026.1 Hungarian, 2026.3 English) and the old web's menu.
            CalendarLinkGuide("neptun", Country.hu, "Neptun", listOf(
                "ELTE – Eötvös Loránd Tudományegyetem", "BME – Budapesti Műszaki és Gazdaságtudományi Egyetem", "DE – Debreceni Egyetem",
                "Corvinus – Budapesti Corvinus Egyetem", "ÓE – Óbudai Egyetem", "NJE – Neumann János Egyetem",
            ), stepCount = 3, hasNote = true,
                help = "https://campuscodeworks.atlassian.net/wiki/spaces/NHDHU20261/pages/51085747"),
        )
    }
}
