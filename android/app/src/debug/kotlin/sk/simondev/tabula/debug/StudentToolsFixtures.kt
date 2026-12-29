package sk.simondev.tabula.debug

import android.content.Context
import androidx.compose.runtime.Composable
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.holidays.HolidayRequest
import sk.simondev.tabula.core.model.BreakKind
import sk.simondev.tabula.design.NavigationStack
import sk.simondev.tabula.design.l10n
import sk.simondev.tabula.editors.HolidayLookupView
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.imports.CalendarImport
import sk.simondev.tabula.imports.PhotoImportModel
import sk.simondev.tabula.imports.PhotoImportView
import sk.simondev.tabula.logic.editors.HolidayLookupModel

// The iOS debug fixtures of the holiday lookup and the calendar import (`assets`), so their screenshot routes need no network. The holiday answers
// come from OpenHolidays (ODbL-1.0), verbatim.

/** `holidays.lookup`: Slovakia, Bratislava Region, everything found; the page alone, Add has no editor to add to. */
@Composable
fun HolidayLookupRoute(context: Context) {
    val model = appModel
    NavigationStack { HolidayLookupView({ lookup(context, model.activeTimetable?.enabledDays ?: Weekday.workweek, model.today) }) {} }
}

/** `import.calendar-preview`: the fixture calendar as if it had been picked in Files. */
@Composable
fun CalendarPreviewRoute(context: Context) {
    val model = appModel
    val options = CalendarImport.Options(
        model.calendarContext, model.today, model.formatter.locale.language, l10n("import.review.defaultName"), l10n("editor.breaks.kind.noSchool"),
    )
    PhotoImportView(initial = { PhotoImportModel(PhotoImportModel.Stage.Calendar(CalendarImport.parse(context.asset("calendar-fixture.ics"), options))) })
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
