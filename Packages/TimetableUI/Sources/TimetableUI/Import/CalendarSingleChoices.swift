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

    /// The same choice for every event that offers it; the others keep theirs.
    public mutating func chooseAll(_ choice: ICSSingleChoice) {
        for index in events.indices { choose(choice, at: index) }
    }

    /// VoiceOver's adjustable action: the next (`+1`) or previous (`-1`) offered choice, stopping at the ends.
    public mutating func step(at index: Int, by offset: Int) {
        guard events.indices.contains(index) else { return }
        let offered = events[index].choices
        let position = offered.firstIndex(of: choices[index]) ?? 0
        choose(offered[min(max(position + offset, 0), offered.count - 1)], at: index)
    }

    public func count(of choice: ICSSingleChoice) -> Int { choices.count { $0 == choice } }

    /// The choice all events share; `nil` when they differ or there are none (the bulk menu then ticks nothing).
    public var commonChoice: ICSSingleChoice? {
        guard let first = choices.first, choices.allSatisfy({ $0 == first }) else { return nil }
        return first
    }
}
