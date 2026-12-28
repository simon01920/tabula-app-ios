import Foundation

/// When lessons take place, as instants: "Quiet During Lessons" of the reminder planner and Android's Do Not Disturb
/// (STUDENT_TOOLS §2).
public enum LessonIntervals {
    /// The `[start, end)` intervals of the lessons that are not cancelled, ascending; overlapping and back-to-back lessons
    /// are one interval.
    public static func merged(_ lessons: [ResolvedLesson]) -> [DateInterval] {
        var result: [DateInterval] = []
        for lesson in lessons.filter({ $0.status != .cancelled && $0.end > $0.start }).sorted(by: { $0.start < $1.start }) {
            if let last = result.last, lesson.start <= last.end {
                result[result.count - 1].end = max(last.end, lesson.end)
            } else {
                result.append(DateInterval(start: lesson.start, end: lesson.end))
            }
        }
        return result
    }

    /// The merged intervals of every timetable in `resolvers` (`ScheduleResolver.all`: the live ones) that touch `window`.
    /// Intervals are whole lessons, not cut at the window's edges.
    public static func merged(resolvers: [ScheduleResolver], in window: DateInterval) -> [DateInterval] {
        merged(resolvers.flatMap { $0.occurrences(in: window) })
    }
}
