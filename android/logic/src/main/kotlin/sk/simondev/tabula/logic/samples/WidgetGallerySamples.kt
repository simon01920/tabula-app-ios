package sk.simondev.tabula.logic.samples

import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.calendar.LocalTime
import sk.simondev.tabula.core.calendar.Weekday
import sk.simondev.tabula.core.calendar.timeZone
import sk.simondev.tabula.core.entitlements.Tier
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.HourCycle
import sk.simondev.tabula.core.model.SubjectSummary
import sk.simondev.tabula.core.model.SubjectSymbol
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.theme.ColorValue
import sk.simondev.tabula.logic.widgets.*
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.UUID

/** One scene of the debug widget gallery. */
data class WidgetGalleryScene(
    /** "lesson", "break", "after", "holiday", "exam-day", "empty". */
    val id: String,
    /** Developer label (not localised). */
    val title: String,
    /** The snapshot as the app would have written it at [date]. */
    val snapshot: WidgetSnapshot,
    /** The fixed "now". */
    val date: Instant,
) {
    /** The zone the scene's times are meant in. */
    val timeZone: ZoneId get() = timeZone(snapshot.timeZoneID) ?: SampleScenarios.timeZone

    fun caption(locale: Locale): String = WidgetGallerySamples.caption(title, date, timeZone, locale)
}

/** Fixed scenes for the debug `widgets.gallery` route, built from the seeded secondary timetable, so screenshots always show the same states. */
object WidgetGallerySamples {
    /** [title] + the instant in [timeZone] (not the device's). */
    fun caption(title: String, date: Instant, timeZone: ZoneId, locale: Locale): String =
        "$title · " + DateTimeFormatter.ofLocalizedDateTime(FormatStyle.MEDIUM, FormatStyle.SHORT).withLocale(locale).format(date.atZone(timeZone))

    val context = CalendarContext(SampleScenarios.timeZone, Weekday.monday)

    private fun at(date: LocalDate, hour: Int, minute: Int = 0) = context.date(date, SampleScenarios.t(hour, minute))

    private fun scene(id: String, title: String, database: TabulaDatabase, date: Instant, tier: Tier, locale: Locale, languageCode: String?) =
        WidgetGalleryScene(id, title, WidgetSnapshotBuilder.make(database, date, context, tier, locale, languageCode), date)

    /** During a lesson, in a break, after school, on a holiday. The seeded text is in [dataLanguage]. */
    fun scenes(locale: Locale, languageCode: String?, tier: Tier = Tier.pro, dataLanguage: String? = "sk"): List<WidgetGalleryScene> {
        val database = ScenarioLocalization.localized(SampleScenarios.secondary().database, dataLanguage)
        fun scene(id: String, title: String, date: Instant) = scene(id, title, database, date, tier, locale, languageCode)
        val reference = scene("lesson", "During a lesson", SampleScenarios.referenceNow)
        return listOf(
            reference, scene("break", "In a break", breakTime(reference.snapshot)), scene("after", "After school", at(SampleScenarios.today, 17)),
            scene("holiday", "Holiday", at(SampleScenarios.d(2026, 10, 29), 9)),
        )
    }

    /** Exam day (the chemistry test starts at 10:00) and the blank profile (no tasks, no exam). */
    fun extraScenes(locale: Locale, languageCode: String?, tier: Tier = Tier.pro, dataLanguage: String? = "sk"): List<WidgetGalleryScene> {
        fun scene(id: String, title: String, database: TabulaDatabase, date: Instant) =
            scene(id, title, ScenarioLocalization.localized(database, dataLanguage), date, tier, locale, languageCode)
        return listOf(
            scene("exam-day", "Exam day", SampleScenarios.secondary().database, at(SampleScenarios.d(2026, 10, 22), 8, 30)),
            scene("empty", "Nothing open", SampleScenarios.blank(), SampleScenarios.referenceNow),
        )
    }

    /**
     * A tiny snapshot for the widget picker's preview: around [now], a lesson that started 15 minutes ago (45 minutes long) and the next one 10
     * minutes after it, so live timers run instead of showing 0:00. Texts come from [name] (catalog keys in the app's language).
     */
    fun previewSnapshot(now: Instant, timeZone: ZoneId, localeID: String, languageCode: String?, name: (String) -> String): WidgetSnapshot {
        val local = CalendarContext(timeZone, Weekday.monday).local(now)
        val minute = local.time.minuteOfDay
        fun id(n: Int) = UUID.fromString("7ab0d000-0000-4000-8000-0000000000%02d".format(Locale.ROOT, n))
        fun time(value: Int) = LocalTime.of(value.coerceIn(0, LocalTime.minutesPerDay - 1))!!
        fun subject(n: Int, key: String, color: ColorValue, emoji: String) =
            SubjectSummary(EntityID(id(n)), name(key), color = color, symbol = SubjectSymbol.Emoji(emoji))
        val math = subject(1, "sample.subject.mathematics", ColorValue(47, 111, 222), "📐")
        val biology = subject(2, "sample.subject.biology", ColorValue(46, 160, 90), "🌿")
        val lessons = listOfNotNull(
            WidgetSnapshot.Lesson("preview:1", math, local.date, time(minute - 15), time(minute + 30), room = "12"),
            if (minute + 40 < LocalTime.minutesPerDay - 1) {
                WidgetSnapshot.Lesson("preview:2", biology, local.date, time(minute + 40), time(minute + 85), room = "7")
            } else null,
        )
        val tomorrow = local.date.adding(days = 1)
        return WidgetSnapshot(
            generatedAt = now, timeZoneID = timeZone.id, followsDeviceTimeZone = true, localeID = localeID, languageCode = languageCode,
            hourCycle = HourCycle.auto, tier = Tier.pro, hasTimetable = true,
            days = listOf(
                WidgetSnapshot.Day(local.date, WidgetSnapshot.Day.Kind.school, lessons = lessons),
                WidgetSnapshot.Day(tomorrow, WidgetSnapshot.Day.Kind.free),
            ),
            tasks = listOf(
                WidgetSnapshot.DueTask(id(11), name("sample.task.homework"), math, local.date),
                WidgetSnapshot.DueTask(id(12), name("sample.task.homework"), biology, tomorrow),
            ),
            nextExam = WidgetSnapshot.UpcomingExam(
                id(21), name("sample.exam.title"), biology, local.date.adding(days = 5), LocalTime.of(9, 0), LocalTime.of(9, 45), "7",
            ),
        )
    }

    /** Two minutes before the end of the day's first gap between lessons. */
    internal fun breakTime(reference: WidgetSnapshot): Instant {
        var latestEnd: Instant? = null
        for (item in TimedLessons.active(reference.day(SampleScenarios.today)!!, context)) {
            if (latestEnd != null && latestEnd < item.start) return item.start.minusSeconds(120)
            latestEnd = maxOf(latestEnd ?: item.end, item.end)
        }
        return at(SampleScenarios.today, 9, 43)
    }
}

/** One scene of the debug live update gallery: a lesson or an exam content state at a fixed instant. */
data class LiveActivityGalleryScene(
    /** "lesson", "break", "finished", "examCountdown", "examRunning". */
    val id: String,
    /** Developer label (not localised). */
    val title: String,
    /** The fixed "now". */
    val date: Instant,
    val content: Content,
) {
    sealed interface Content {
        val style: LiveActivityStyle

        data class Lesson(val state: LessonActivityAttributes.ContentState) : Content { override val style get() = state.style }
        data class Exam(val id: UUID, val state: ExamActivityAttributes.ContentState) : Content { override val style get() = state.style }
    }

    val timeZone: ZoneId get() = content.style.timeZone

    fun caption(locale: Locale): String = WidgetGallerySamples.caption(title, date, timeZone, locale)
}

/** Scenes for the debug live update gallery: content states built by the real planner from the seeded secondary timetable. */
object LiveActivityGallerySamples {
    fun scenes(locale: Locale, languageCode: String?, dataLanguage: String? = "sk"): List<LiveActivityGalleryScene> {
        val database = ScenarioLocalization.localized(SampleScenarios.secondary().database, dataLanguage)
        val context = WidgetGallerySamples.context
        val today = SampleScenarios.today
        val examDay = SampleScenarios.d(2026, 10, 22)
        fun snapshot(date: Instant) = WidgetSnapshotBuilder.make(database, date, context, Tier.pro, locale, languageCode)
        fun sources(date: Instant) = LiveActivitySources.of(snapshot(date), database, date, context)
        fun lesson(id: String, title: String, date: Instant): LiveActivityGalleryScene {
            val source = sources(date)
            val day = source.lessonDay(today)!!
            val content = if (date >= day.lastEnd) LiveActivityPlanner.finalLessonContent(source.style)
            else LiveActivityPlanner.runningLessonContent(day, source.style, date)
            return LiveActivityGalleryScene(id, title, date, LiveActivityGalleryScene.Content.Lesson(content.state))
        }
        fun exam(id: String, title: String, hour: Int, minute: Int): LiveActivityGalleryScene {
            val date = context.date(examDay, SampleScenarios.t(hour, minute))
            val source = sources(date)
            val exam = source.exams.first { it.day == examDay }
            val content = LiveActivityPlanner.runningExamContent(exam, source.style, date)
            return LiveActivityGalleryScene(id, title, date, LiveActivityGalleryScene.Content.Exam(exam.id, content.state))
        }
        return listOf(
            lesson("lesson", "Lesson in progress", SampleScenarios.referenceNow),
            lesson("break", "In a break", WidgetGallerySamples.breakTime(snapshot(SampleScenarios.referenceNow))),
            lesson("finished", "After the last lesson", context.date(today, SampleScenarios.t(17))),
            exam("examCountdown", "Exam day, before the exam", 8, 30), exam("examRunning", "Exam in progress", 10, 20),
        )
    }
}
