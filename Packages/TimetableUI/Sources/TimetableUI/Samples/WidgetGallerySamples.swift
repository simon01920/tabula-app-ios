// Fixed scenes for the DEBUG `widgets.gallery` route (PHASE4_PLAN §0.10): widget snapshots of the seeded secondary
// timetable at fixed instants, so CI screenshots always show the same states. Pure, Linux-tested (each scene's
// state is asserted), shared by the app's gallery and the tests.
//
//   lesson   Tue 2026-10-13 10:20 (the scenarios' reference instant: a lesson in progress)
//   break    Tue 2026-10-13, two minutes before the end of the day's first gap between lessons
//   after    Tue 2026-10-13 17:00 (lessons over, tomorrow's first lesson next)
//   holiday  Thu 2026-10-29 09:00 (autumn holidays, next lesson after the break)
// Stage B1 adds (`extraScenes`):
//   exam-day Thu 2026-10-22 08:30 (the chemistry test starts at 10:00: live countdown)
//   empty    Tue 2026-10-13 10:20 on the blank profile (no tasks, no exam: "All done", "No upcoming exams")
import Foundation
import TimetableCore

/// One gallery scene.
public struct WidgetGalleryScene: Sendable, Identifiable {
    /// Stable id ("lesson", "break", "after", "holiday").
    public let id: String
    /// Developer label (DEBUG gallery only, not localised).
    public let title: String
    /// The snapshot as the app would have written it at `date`.
    public let snapshot: WidgetSnapshot
    /// The fixed "now".
    public let date: Date

    /// The zone the scene's times are meant in (the snapshot's zone; the seeded scenarios' zone if unknown).
    public var timeZone: TimeZone { TimeZone(identifier: snapshot.timeZoneID) ?? SampleScenarios.timeZone }

    /// "During a lesson · Oct 13, 2026 at 10:20 AM": the gallery caption, in the scene's zone (not UTC).
    public func caption(locale: Locale) -> String {
        WidgetGallerySamples.caption(title: title, date: date, timeZone: timeZone, locale: locale)
    }
}

public enum WidgetGallerySamples {
    /// A gallery caption: `title` + the instant formatted in `timeZone` (the device zone of a CI run is UTC).
    public static func caption(title: String, date: Date, timeZone: TimeZone, locale: Locale) -> String {
        let style = Date.FormatStyle(date: .abbreviated, time: .shortened, locale: locale, timeZone: timeZone)
        return "\(title) \u{B7} \(date.formatted(style))"
    }

    /// The calendar context of the seeded scenarios.
    public static var context: CalendarContext {
        CalendarContext(timeZone: SampleScenarios.timeZone, firstWeekday: .monday)
    }

    /// The scenes, built for `locale` / `languageCode` (the app's) with the Pro tier; the seeded text in `dataLanguage`
    /// (ScenarioLocalization; default: the scenarios' own Slovak).
    public static func scenes(locale: Locale, languageCode: String?, tier: Tier = .pro,
                              dataLanguage: String? = "sk") -> [WidgetGalleryScene] {
        let database = ScenarioLocalization.localized(SampleScenarios.secondary().database, language: dataLanguage)
        let context = context
        func snapshot(at date: Date) -> WidgetSnapshot {
            WidgetSnapshotBuilder.make(database: database, now: date, context: context, tier: tier, locale: locale,
                                       languageCode: languageCode)
        }
        let today = SampleScenarios.today
        let lessonTime = SampleScenarios.referenceNow
        let reference = snapshot(at: lessonTime)
        let breakTime = firstGapEnd(in: reference, on: today, context: context).map { $0.addingTimeInterval(-120) }
            ?? context.date(today, LocalTime(hour: 9, minute: 43)!)
        let after = context.date(today, LocalTime(hour: 17, minute: 0)!)
        let holiday = context.date(LocalDate(year: 2026, month: 10, day: 29)!, LocalTime(hour: 9, minute: 0)!)
        return [
            WidgetGalleryScene(id: "lesson", title: "During a lesson", snapshot: reference, date: lessonTime),
            WidgetGalleryScene(id: "break", title: "In a break", snapshot: snapshot(at: breakTime), date: breakTime),
            WidgetGalleryScene(id: "after", title: "After school", snapshot: snapshot(at: after), date: after),
            WidgetGalleryScene(id: "holiday", title: "Holiday", snapshot: snapshot(at: holiday), date: holiday),
        ]
    }

    /// The Stage B1 scenes (see the header), built for `locale` / `languageCode` with `tier`.
    public static func extraScenes(locale: Locale, languageCode: String?, tier: Tier = .pro,
                                   dataLanguage: String? = "sk") -> [WidgetGalleryScene] {
        let context = context
        func snapshot(_ database: TabulaDatabase, at date: Date) -> WidgetSnapshot {
            WidgetSnapshotBuilder.make(database: database, now: date, context: context, tier: tier, locale: locale,
                                       languageCode: languageCode)
        }
        let examDay = context.date(LocalDate(year: 2026, month: 10, day: 22)!, LocalTime(hour: 8, minute: 30)!)
        let reference = SampleScenarios.referenceNow
        return [
            WidgetGalleryScene(id: "exam-day", title: "Exam day",
                               snapshot: snapshot(ScenarioLocalization.localized(SampleScenarios.secondary().database,
                                                                                 language: dataLanguage), at: examDay),
                               date: examDay),
            WidgetGalleryScene(id: "empty", title: "Nothing open",
                               snapshot: snapshot(ScenarioLocalization.localized(SampleScenarios.blank(), language: dataLanguage),
                                                  at: reference),
                               date: reference),
        ]
    }

    /// A tiny snapshot for the system widget gallery preview / placeholder (the extension must not build the seeded
    /// database: widget extensions have a small memory limit). Around `now` in `timeZone`: a lesson that started
    /// 15 minutes ago (45 minutes long) and the next one 10 minutes after it, so live timers run instead of showing 0:00.
    /// Subject names come from `name` (the catalog's `sample.subject.*` keys in the app's language); the two sample tasks
    /// (due today and tomorrow) and the exam in five days use `sample.task.homework` / `sample.exam.title`.
    public static func previewSnapshot(now: Date, timeZone: TimeZone, localeID: String, languageCode: String?,
                                       name: (String) -> String) -> WidgetSnapshot {
        let context = CalendarContext(timeZone: timeZone, firstWeekday: .monday)
        let local = context.local(from: now)
        let minute = local.time.minuteOfDay
        func time(_ value: Int) -> LocalTime { LocalTime(minuteOfDay: min(max(0, value), LocalTime.minutesPerDay - 1))! }
        let math = SubjectSummary(id: Subject.ID(UUID(uuidString: "7AB0D000-0000-4000-8000-000000000001")!),
                                  name: name("sample.subject.mathematics"), color: ColorValue(red: 47, green: 111, blue: 222),
                                  symbol: .emoji("📐"))
        let biology = SubjectSummary(id: Subject.ID(UUID(uuidString: "7AB0D000-0000-4000-8000-000000000002")!),
                                     name: name("sample.subject.biology"), color: ColorValue(red: 46, green: 160, blue: 90),
                                     symbol: .emoji("🌿"))
        var lessons = [WidgetSnapshot.Lesson(id: "preview:1", subject: math, date: local.date, startTime: time(minute - 15),
                                             endTime: time(minute + 30), room: "12")]
        if minute + 40 < LocalTime.minutesPerDay - 1 {
            lessons.append(WidgetSnapshot.Lesson(id: "preview:2", subject: biology, date: local.date,
                                                 startTime: time(minute + 40), endTime: time(minute + 85), room: "7"))
        }
        let tasks = [
            WidgetSnapshot.DueTask(id: UUID(uuidString: "7AB0D000-0000-4000-8000-000000000011")!,
                                   title: name("sample.task.homework"), subject: math, dueDate: local.date,
                                   dueTime: nil, priority: .normal),
            WidgetSnapshot.DueTask(id: UUID(uuidString: "7AB0D000-0000-4000-8000-000000000012")!,
                                   title: name("sample.task.homework"), subject: biology, dueDate: local.date.adding(days: 1),
                                   dueTime: nil, priority: .normal),
        ]
        let exam = WidgetSnapshot.UpcomingExam(
            id: UUID(uuidString: "7AB0D000-0000-4000-8000-000000000021")!, title: name("sample.exam.title"),
            subject: biology, date: local.date.adding(days: 5), start: LocalTime(hour: 9, minute: 0),
            end: LocalTime(hour: 9, minute: 45), room: "7")
        return WidgetSnapshot(generatedAt: now, timeZoneID: timeZone.identifier, followsDeviceTimeZone: true,
                              localeID: localeID, languageCode: languageCode, hourCycle: .auto, tier: .pro,
                              hasTimetable: true,
                              days: [WidgetSnapshot.Day(date: local.date, kind: .school, lessons: lessons),
                                     WidgetSnapshot.Day(date: local.date.adding(days: 1), kind: .free)],
                              followingLesson: nil, tasks: tasks, overdueTaskCount: 0, nextExam: exam)
    }

    /// End of the first gap between two lessons that take place on `date` (start of the lesson after it).
    static func firstGapEnd(in snapshot: WidgetSnapshot, on date: LocalDate, context: CalendarContext) -> Date? {
        guard let day = snapshot.day(date) else { return nil }
        let lessons = WidgetTimelinePlanner.active(day, context)
        var latestEnd: Date?
        for lesson in lessons {
            let start = lesson.start(in: context)
            if let end = latestEnd, end < start { return start }
            latestEnd = max(latestEnd ?? lesson.end(in: context), lesson.end(in: context))
        }
        return nil
    }
}
