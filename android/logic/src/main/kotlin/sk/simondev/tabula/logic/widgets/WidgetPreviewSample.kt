package sk.simondev.tabula.widgets

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.core.model.SubjectSymbol
import sk.simondev.tabula.core.model.parseUUID
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import java.time.Instant
import java.time.ZoneId
import java.util.Locale

/** `WidgetGallerySamples.previewSnapshot`: a lesson that began 15 minutes ago, the next one, two tasks and an exam in five days. */
object WidgetPreviewSample {
    fun snapshot(now: Instant, zone: ZoneId, locale: Locale, name: (String) -> String): WidgetSnapshot {
        val local = CalendarContext(zone, Weekday.monday).local(now)
        val minute = local.time.minuteOfDay
        fun time(value: Int) = LocalTime.of(value.coerceIn(0, 24 * 60 - 1))!!
        fun id(n: String) = parseUUID("7AB0D000-0000-4000-8000-0000000000$n")!!
        val math = SubjectSummary(EntityID(id("01")), name("sample.subject.mathematics"), null, ColorValue(47, 111, 222), SubjectSymbol.Emoji("📐"))
        val biology = SubjectSummary(EntityID(id("02")), name("sample.subject.biology"), null, ColorValue(46, 160, 90), SubjectSymbol.Emoji("🌿"))
        val lessons = listOfNotNull(
            WidgetSnapshot.Lesson("preview:1", math, local.date, time(minute - 15), time(minute + 30), "12"),
            if (minute + 40 >= 24 * 60 - 1) null
            else WidgetSnapshot.Lesson("preview:2", biology, local.date, time(minute + 40), time(minute + 85), "7"),
        )
        val tomorrow = local.date.adding(days = 1)
        return WidgetSnapshot(
            generatedAt = now, timeZoneID = zone.id, followsDeviceTimeZone = true, localeID = locale.toLanguageTag(), languageCode = locale.language,
            hourCycle = HourCycle.auto, tier = Tier.pro, hasTimetable = true,
            days = listOf(WidgetSnapshot.Day(local.date, WidgetSnapshot.Day.Kind.school, lessons = lessons), WidgetSnapshot.Day(tomorrow, WidgetSnapshot.Day.Kind.free)),
            tasks = listOf(
                WidgetSnapshot.DueTask(id("11"), name("sample.task.homework"), math, local.date),
                WidgetSnapshot.DueTask(id("12"), name("sample.task.homework"), biology, tomorrow),
            ),
            nextExam = WidgetSnapshot.UpcomingExam(
                id("21"), name("sample.exam.title"), biology, local.date.adding(days = 5), LocalTime.of(9, 0), LocalTime.of(9, 45), "7",
            ),
        )
    }
}
