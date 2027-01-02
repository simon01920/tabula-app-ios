import Foundation

/// Finds the weekly pattern in dated occurrences and writes it as a timetable that resolves to exactly them.
///
/// The occurrences of one lesson (same subject, type, room, weekday and times) become date ranges. A range may only skip a
/// week when that week's day is in a "No school" break, and a break only covers days without any lesson in the file; so
/// nothing appears that the file does not have, and nothing disappears.
enum ICSTimetable {
    private struct Slot: Hashable {
        var weekday: Weekday
        var start: LocalTime
        var end: LocalTime
        var subject: Int
        var type: LessonType?
        var room: String?
    }

    private struct Run {
        var slot: Slot
        var range: LocalDateRange
        var cycleWeek: Int?
    }

    private struct Plan {
        var rotation = RotationScheme.none
        var runs: [Run] = []
        var breaks: [LocalDateRange] = []
    }

    /// `occurrences` ascending by date, not empty.
    static func payload(_ occurrences: [ICSOccurrence], name: String, breakName: String) -> SharePayloadV1 {
        var subjectIndex: [String: Int] = [:]
        var subjects: [ShareSubject] = []
        let colors = PalettePack.classic.colors
        var slots: [Slot] = []
        var dates: [Slot: [LocalDate]] = [:]
        var lengths: [Int: Int] = [:]
        for item in occurrences {
            let subject = subjectIndex[item.subject] ?? subjects.count
            if subject == subjects.count {
                let color = colors[subject % colors.count]
                subjectIndex[item.subject] = subject
                subjects.append(ShareSubject(name: item.subject, color: color.value, colorName: .key(color.nameKey), sortIndex: subject))
            }
            let slot = Slot(weekday: item.date.weekday, start: item.start, end: item.end, subject: subject,
                            type: item.lessonType, room: item.room)
            if dates[slot] == nil { slots.append(slot) }
            dates[slot, default: []].append(item.date)
            lengths[item.start.minutes(to: item.end), default: 0] += 1
        }

        let groups = slots.map { ($0, dates[$0]!) }
        let schoolDays = Set(occurrences.map(\.date))
        var best = plan(groups, schoolDays: schoolDays, rotation: .none)
        // Odd/even weeks by the printed ISO number, or strictly every second week (they differ after a 53-week year).
        let first = occurrences[0].date
        let parity = RotationScheme.weekCycle(WeekCycle(length: 2, anchor: .isoWeekParity(policy: .strict, offset: 0)))
        let week = RotationResolver(scheme: parity, firstWeekday: .monday).cycleWeek(on: first)!
        for rotation in [parity, .weekCycle(WeekCycle(length: 2, anchor: .referenceWeek(date: first, cycleWeek: week)))] {
            let resolver = RotationResolver(scheme: rotation, firstWeekday: .monday)
            guard groups.contains(where: { $0.1.count >= 3 && Set($0.1.map { resolver.cycleWeek(on: $0) }).count == 1 }) else { continue }
            let candidate = plan(groups, schoolDays: schoolDays, rotation: rotation)
            if candidate.runs.count + candidate.breaks.count < best.runs.count + best.breaks.count { best = candidate }
        }

        let lessons = best.runs.sorted {
            ($0.slot.weekday, $0.slot.start, $0.slot.end, $0.range.start, $0.slot.subject)
                < ($1.slot.weekday, $1.slot.start, $1.slot.end, $1.range.start, $1.slot.subject)
        }.map { run in
            ShareLesson(subject: run.slot.subject, day: .weekday(run.slot.weekday), cycleWeeks: run.cycleWeek.map { [$0] },
                        slot: .time(start: run.slot.start, end: run.slot.end), validity: .range(run.range), room: run.slot.room,
                        lessonType: run.slot.type)
        }
        var fields: Set<LessonField> = []
        if slots.contains(where: { $0.room != nil }) { fields.insert(.room) }
        if slots.contains(where: { $0.type != nil }) { fields.insert(.lessonType) }
        return SharePayloadV1(
            timetable: ShareTimetable(name: name, enabledDays: Weekday.workweek.union(slots.map(\.weekday)), rotation: best.rotation,
                                      timeStructure: .freeForm(defaultDurationMinutes: lengths.max { ($0.value, -$0.key) < ($1.value, -$1.key) }!.key),
                                      fieldVisibility: fields),
            subjects: subjects, lessons: lessons,
            breaks: best.breaks.map { ShareBreak(name: ICSExpansion.clean(breakName), range: $0, kind: .noSchool) })
    }

    /// A timetable without lessons: the file has only exam days, or the student kept only exams.
    static func withoutLessons(name: String, timeStructure: ShareTimeStructure) -> SharePayloadV1 {
        SharePayloadV1(timetable: ShareTimetable(name: name, timeStructure: timeStructure))
    }

    private static func plan(_ groups: [(Slot, [LocalDate])], schoolDays: Set<LocalDate>, rotation: RotationScheme) -> Plan {
        let resolver = RotationResolver(scheme: rotation, firstWeekday: .monday)
        func cycleWeek(_ date: LocalDate) -> Int? { resolver.cycleWeek(on: date) }

        // Days on which a regular lesson is missing and nothing else takes place.
        var missing: Set<LocalDate> = []
        for (_, dates) in groups where dates.count >= 3 {
            let weeks = Set(dates.map(cycleWeek))
            let expected = stride(from: dates[0], through: dates[dates.count - 1], by: 7)
                .filter { weeks.count > 1 || cycleWeek($0) == weeks.first! }
            // A few scattered dates are no weekly lesson.
            guard dates.count * 3 > expected.count * 2 else { continue }
            missing.formUnion(expected.filter { !schoolDays.contains($0) })
        }
        var breaks: [LocalDateRange] = []
        for day in missing.sorted() {
            if let last = breaks.last, last.end.days(to: day) <= 7,
               !LocalDateRange(start: last.end, end: day).days.contains(where: schoolDays.contains) {
                breaks[breaks.count - 1].end = day
            } else {
                breaks.append(LocalDateRange(day: day))
            }
        }
        breaks = Array(breaks.prefix(ShareLimits.maxBreaks))
        let free = Set(breaks.flatMap { Array($0.days) })

        var plan = Plan(rotation: rotation, breaks: breaks)
        for (slot, dates) in groups {
            /// The last index of the run from `first`: every week in between has the lesson or is in a break.
            func reach(from first: Int, cycleWeek week: Int?) -> Int {
                var last = first
                while last + 1 < dates.count, week == nil || cycleWeek(dates[last + 1]) == week,
                      stride(from: dates[last].adding(days: 7), to: dates[last + 1], by: 7)
                        .allSatisfy({ free.contains($0) || (week != nil && cycleWeek($0) != week) }) {
                    last += 1
                }
                return last
            }
            var first = 0
            while first < dates.count {
                let week = cycleWeek(dates[first])
                let every = reach(from: first, cycleWeek: nil)
                let alternating = week == nil ? first : reach(from: first, cycleWeek: week)
                let last = max(every, alternating)
                plan.runs.append(Run(slot: slot, range: LocalDateRange(start: dates[first], end: dates[last]),
                                     cycleWeek: alternating > every ? week : nil))
                first = last + 1
            }
        }
        return plan
    }
}
