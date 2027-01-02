// State of the "One-Time Events" section of the calendar import preview (STUDENT_TOOLS.md §4.1). Pure, Linux-tested: the
// view shows `visibleIndices`, changes choices through this model and hands `choices` to `ICSImportResult.payload(choices:)`.
import Foundation
import TimetableCore

public struct CalendarSingleChoices: Hashable, Sendable {
    /// Rows shown before "Show All", so a file with hundreds of one-time events keeps the preview usable.
    public static let visibleLimit = 20

    public let events: [ICSSingleEvent]
    /// One per event, the suggestion first.
    public private(set) var choices: [ICSSingleChoice]
    public private(set) var isShowingAll = false

    public init(events: [ICSSingleEvent]) {
        self.events = events
        choices = events.map(\.suggestion)
        isShowingAll = events.count <= Self.visibleLimit
    }

    /// Rows to show now.
    public var visibleIndices: Range<Int> { 0..<(isShowingAll ? events.count : min(events.count, Self.visibleLimit)) }
    /// Rows behind "Show All"; 0 = no such button.
    public var hiddenCount: Int { events.count - visibleIndices.count }

    public mutating func showAll() { isShowingAll = true }

    /// A choice the event does not offer (a lesson on a day without a time) is ignored.
    public mutating func choose(_ choice: ICSSingleChoice, at index: Int) {
        guard events.indices.contains(index), events[index].choices.contains(choice) else { return }
        choices[index] = choice
    }

    /// The groups of "Choose for All", by suggestion (Exam, then Single Lesson), each only when it has events. A bulk choice
    /// never reaches the other group, so "all exams" cannot turn a weekly course listed for its name into exams.
    public var groups: [ICSSingleChoice] { [.exam, .lesson].filter { group in events.contains { $0.suggestion == group } } }

    /// The same choice for every event suggested as `suggested` that offers it; the others keep theirs.
    public mutating func chooseAll(_ choice: ICSSingleChoice, suggested: ICSSingleChoice) {
        for index in events.indices where events[index].suggestion == suggested { choose(choice, at: index) }
    }

    /// VoiceOver's adjustable action: the next (`+1`) or previous (`-1`) offered choice, stopping at the ends.
    public mutating func step(at index: Int, by offset: Int) {
        guard events.indices.contains(index) else { return }
        let offered = events[index].choices
        let position = offered.firstIndex(of: choices[index]) ?? 0
        choose(offered[min(max(position + offset, 0), offered.count - 1)], at: index)
    }

    public func count(of choice: ICSSingleChoice) -> Int { choices.count { $0 == choice } }

    /// The choice all events suggested as `suggested` share; `nil` when they differ or there are none (nothing ticked).
    public func commonChoice(suggested: ICSSingleChoice) -> ICSSingleChoice? {
        let group = events.indices.filter { events[$0].suggestion == suggested }.map { choices[$0] }
        guard let first = group.first, group.allSatisfy({ $0 == first }) else { return nil }
        return first
    }
}

/// Where the preview's result goes (STUDENT_TOOLS.md §4.1): exams without lessons go into the active timetable (no empty new
/// timetable, no Replace, no free-limit question); anything else, or no timetable yet, is a new timetable.
public enum CalendarImportDestination: Equatable, Sendable {
    case newTimetable
    case examsInto(Timetable.ID)

    public init(lessonCount: Int, examCount: Int, activeTimetable: Timetable.ID?) {
        if lessonCount == 0, examCount > 0, let activeTimetable { self = .examsInto(activeTimetable) } else { self = .newTimetable }
    }
}
