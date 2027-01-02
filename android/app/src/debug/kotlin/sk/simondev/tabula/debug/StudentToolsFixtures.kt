package sk.simondev.tabula.debug

import android.content.Context
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.holidays.HolidayRequest
import sk.simondev.tabula.core.model.BreakKind
import sk.simondev.tabula.core.schoolsync.CalendarLinkConnection
import sk.simondev.tabula.core.schoolsync.CalendarLinkFeed
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.ReadableWidth
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.editors.HolidayLookupView
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.imports.CalendarImport
import sk.simondev.tabula.imports.PhotoImportModel
import sk.simondev.tabula.imports.PhotoImportView
import sk.simondev.tabula.logic.editors.HolidayLookupModel
import sk.simondev.tabula.logic.schoolsync.PendingAnswer
import sk.simondev.tabula.schoolsync.SettingsSchoolConnectionView

// The iOS debug fixtures of the holiday lookup and the calendar import (`assets`), so their screenshot routes need no network. The holiday answers
// come from OpenHolidays (ODbL-1.0), verbatim.

/** `holidays.lookup`: Slovakia, Bratislava Region, everything found; the page alone, Add has no editor to add to. */
@Composable
fun HolidayLookupRoute(context: Context) {
    val model = appModel
    NavigationStack { HolidayLookupView({ lookup(context, model.activeTimetable?.enabledDays ?: Weekday.workweek, model.today) }) {} }
}

/**
 * `import.calendar-preview`, `import.calendar-exams` (with one-time events), `import.calendar-only-exams`: a fixture calendar as if it had been picked in Files. With [link] (`calendar-link.keep`) as if it had been loaded from
 * there, and with [keepsUpToDate] (`calendar-link.connect`) the connection preview.
 */
@Composable
fun CalendarPreviewRoute(context: Context, link: String? = null, keepsUpToDate: Boolean = false, fixture: String = "calendar-fixture.ics") {
    val model = appModel
    val options = CalendarImport.Options(
        model.calendarContext, model.today, model.formatter.locale.language, l10n("import.review.defaultName"), l10n("editor.breaks.kind.noSchool"),
    )
    PhotoImportView(initial = { PhotoImportModel(PhotoImportModel.Stage.Calendar(CalendarImport.parse(context.asset(fixture), options, link))) }, keepsUpToDate = keepsUpToDate)
}

/** An invented private address; only its host may ever show. */
const val fixtureLink = "https://calendar.university.example/feeds/7f3a.ics"

/** `settings.school-connection-…`: connected to the fixture calendar, as [change] makes it; [asks]: with the question about a much smaller answer. */
@Composable
fun SchoolConnectionRoute(context: Context, asks: Boolean = false, change: (CalendarLinkConnection) -> CalendarLinkConnection = { it }) {
    val model = appModel
    val links = LocalServices.current.calendarLinks
    LaunchedEffect(Unit) {
        val calendar = CalendarLinkFeed.read(context.asset("calendar-fixture.ics"), listOf("en"))
        val zone = model.calendarContext.timeZone
        val snapshot = CalendarLinkFeed.snapshot(calendar, CalendarLinkConnection.scope(fixtureLink)!!, "Winter Semester", null, zone, model.today).snapshot
        val connection = CalendarLinkConnection.of(fixtureLink, null, snapshot.name, zone, snapshot, model.now.minusSeconds(3 * 3600))!!
        links.show(change(connection), if (asks) PendingAnswer(snapshot, snapshot, null, null) else null)
    }
    ReadableWidth { NavigationStack { SettingsSchoolConnectionView() } }
}

private fun lookup(context: Context, enabledDays: Set<Weekday>, today: LocalDate): HolidayLookupModel {
    val start = HolidayLookupModel.of("SK", "en", today, enabledDays, emptyList())
    val (loading, requests) = start.receivingRegions(context.asset("holidays-regions.json"), start.regionsRequest!!).selectingRegion("SK-BL").finding()
    val answers = requests.associateWith {
        context.asset(if (it.kind == HolidayRequest.Kind.OpenHolidays(BreakKind.vacation)) "holidays-school.json" else "holidays-public.json")
    }
    return loading.receiving(answers, requests).model
}

private fun Context.asset(name: String) = assets.open(name).use { it.readBytes() }
