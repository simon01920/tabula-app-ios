package sk.simondev.tabula.logic.schoolsync

import java.text.Collator
import java.util.Locale
import sk.simondev.tabula.core.imports.ImportText
import sk.simondev.tabula.core.ais.AISProduct
import sk.simondev.tabula.core.ais.AISUniversity
import sk.simondev.tabula.core.mais.MAISUniversity
import sk.simondev.tabula.core.support.parts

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
    enum class Country(val regionCode: String, internal val language: String) {
        sk("SK", "sk"), cz("CZ", "cs"), pl("PL", "pl"), hu("HU", "hu");

        companion object {
            /** The country shown first: the device's region, else the country of the app's language, else Slovakia. */
            fun suggested(region: String?, language: String?): Country =
                entries.firstOrNull { it.regionCode.equals(region, ignoreCase = true) } ?: entries.firstOrNull { it.language.equals(language, ignoreCase = true) } ?: sk
        }
    }

    val stepKeys: List<String> get() = (1..stepCount).map { "calendarLink.guide.$id.step$it" }
    val noteKey: String? get() = if (hasNote) "calendarLink.guide.$id.note" else null

    /** One row of the list: a university and the guide of its system. */
    data class University(
        /** Without the abbreviation ("Uniwersytet Warszawski"); a name known only by its abbreviation stays as it is. */
        val name: String,
        val abbreviation: String?,
        val guide: CalendarLinkGuide,
    ) {
        val id: String get() = guide.id + "|" + name

        /** "UW · USOS" */
        val detail: String get() = listOfNotNull(abbreviation, guide.system).joinToString(" · ")
    }

    /**
     * A university Tabula connects to itself (no calendar link needed): listed by name beside the guides; its row opens that connection with the university
     * chosen: MAIS, and AiS2 and UIS (one "AIS" connection; the student never picks the product). Bakaláři is one row for every Czech school on it
     * (the school is chosen in its own sheet).
     */
    sealed interface Connector {
        val id: String
        val name: String
        /** What it offers, in one short line. */
        val offerKey: String

        data class OfMAIS(val university: MAISUniversity) : Connector {
            override val id get() = "mais|" + university.id
            override val name get() = university.name
            override val offerKey get() = offerKey(university)
        }

        data class OfAIS(val university: AISUniversity) : Connector {
            override val id get() = "ais|" + university.id
            override val name get() = university.name
            override val offerKey get() = offerKey(university)
        }

        data object Bakalari : Connector {
            override val id get() = "bakalari"
            override val name get() = "Bakaláři"
            override val offerKey get() = "bakalari.offer"
        }
    }

    companion object {
        fun offerKey(university: MAISUniversity): String =
            if (!university.hasPublicTimetable) "mais.offer.grades" else if (university.student != null) "mais.offer.both" else "mais.offer.timetable"

        fun offerKey(university: AISUniversity): String = if (university.product == AISProduct.uis) "ais.offer.uis" else "ais.offer.ais2"

        val offerKeys: List<String> = listOf("mais.offer.grades", "mais.offer.both", "mais.offer.timetable", "ais.offer.uis", "ais.offer.ais2", Connector.Bakalari.offerKey)

        /** The universities of [country] by name; with a [query] those with every word of it in their name, abbreviation or system (case and accents ignored). */
        fun universities(country: Country, query: String = ""): List<University> {
            val words = ImportText.fold(query).parts(' ')
            val names = Collator.getInstance(Locale.forLanguageTag(country.language)).apply { strength = Collator.SECONDARY }
            return all.filter { it.country == country }.flatMap { guide ->
                guide.universities.map { entry ->
                    val parts = entry.split(" – ")
                    University(parts.last(), if (parts.size > 1) parts.first() else null, guide)
                }
            }.filter { university -> ImportText.fold(university.name + " " + university.detail).let { text -> words.all { it in text } } }
                .sortedWith { a, b -> names.compare(a.name, b.name) }
        }

        /** The connector universities of [country] by name, filtered like [universities]. */
        fun connectors(country: Country, query: String = ""): List<Connector> {
            val words = ImportText.fold(query).parts(' ')
            val names = Collator.getInstance(Locale.forLanguageTag("sk")).apply { strength = Collator.SECONDARY }
            val all = when (country) {
                // Every AiS2 and UIS university, also those whose address did not answer when checked (their page says so).
                Country.sk -> MAISUniversity.all.filter { it.student != null || it.hasPublicTimetable }.map { Connector.OfMAIS(it) to " MAIS" } +
                    AISUniversity.all.map { Connector.OfAIS(it) to " AIS" }
                Country.cz -> listOf(Connector.Bakalari to " skola school")
                else -> emptyList()
            }
            return all.filter { (connector, system) -> ImportText.fold(connector.name + system).let { text -> words.all { it in text } } }.map { it.first }
                .sortedWith { a, b -> names.compare(a.name, b.name) }
        }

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
            // pl-unis.md (pl-unis-pages/p_uzp, p_uzk): the public page plan.uz.zgora.pl offers a group's calendar as an .ics address
            // ("Pobierz dane" › "Google (ICS)", with a copy icon). UZ is not a USOS member. A group calendar, no sign-in.
            CalendarLinkGuide("uz", Country.pl, "Plan zajęć UZ", listOf("UZ – Uniwersytet Zielonogórski"), stepCount = 3, hasNote = false, help = "https://plan.uz.zgora.pl/"),
            // hu.md §3: the vendor's documentation (2026.1 Hungarian, 2026.3 English) and the old web's menu.
            CalendarLinkGuide("neptun", Country.hu, "Neptun", listOf(
                "ELTE – Eötvös Loránd Tudományegyetem", "BME – Budapesti Műszaki és Gazdaságtudományi Egyetem", "DE – Debreceni Egyetem",
                "Corvinus – Budapesti Corvinus Egyetem", "ÓE – Óbudai Egyetem", "NJE – Neumann János Egyetem",
            ), stepCount = 3, hasNote = true,
                help = "https://campuscodeworks.atlassian.net/wiki/spaces/NHDHU20261/pages/51085747"),
        )
    }
}
