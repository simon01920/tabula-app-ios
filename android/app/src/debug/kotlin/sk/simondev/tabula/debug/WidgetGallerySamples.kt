package sk.simondev.tabula.debug

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.logic.launch.SeedKind
import sk.simondev.tabula.logic.samples.SampleScenarios
import sk.simondev.tabula.logic.samples.ScenarioLocalization
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetSnapshotBuilder
import java.time.Instant
import java.util.Locale

/** One gallery scene: the snapshot as the app would have written it at [date], the fixed "now". */
class WidgetGalleryScene(val title: String, val snapshot: WidgetSnapshot, val date: Instant)

/** Fixed scenes for the `widgets.gallery…` routes, at the same instants as the iOS pictures (`WidgetGallerySamples.swift`). */
class WidgetGallerySamples(private val locale: Locale) {
    val zone = SampleScenarios.timeZone
    val context = CalendarContext(zone, Weekday.monday)
    val database = localized(SeedKind.secondary)!!
    private val today = SampleScenarios.today

    private fun localized(kind: SeedKind) = SampleScenarios.make(kind).database?.let { ScenarioLocalization.localized(it, locale.toLanguageTag()) }
    fun at(date: LocalDate, hour: Int, minute: Int): Instant = context.date(date, LocalTime.of(hour, minute)!!)
    private fun scene(title: String, date: Instant, tier: Tier = Tier.pro, database: TabulaDatabase? = this.database) =
        WidgetGalleryScene(title, WidgetSnapshotBuilder.make(database, date, context, tier, locale, locale.language), date)

    /** The chemistry test is on this day at 10:00. */
    val examDate = LocalDate.of(2026, 10, 22)!!
    val lessonAt: Instant = SampleScenarios.referenceNow
    /** Two minutes before the first gap of the day ends. */
    val breakAt = at(today, 8, 53)
    val afterAt = at(today, 17, 0)

    val lesson get() = scene("During a lesson", lessonAt)
    val freeTier get() = scene("During a lesson", lessonAt, Tier.free)
    val inBreak get() = scene("In a break", breakAt)
    val after get() = scene("After school", afterAt)
    val holiday get() = scene("Holiday", at(LocalDate.of(2026, 10, 29)!!, 9, 0))
    val examDay get() = scene("Exam day", at(examDate, 8, 30))
    val empty get() = scene("Nothing open", lessonAt, database = localized(SeedKind.blank))
}
