// One-time events of a calendar file (STUDENT_TOOLS.md §4.1, "Pick in the preview"): under the weekly lessons of the import
// preview, one row per event with Exam / Single Lesson / Leave Out (the suggestion preselected). Nothing becomes an exam the
// student has not seen here. State and rules: `CalendarSingleChoices` (TimetableUI) and `ICSImportResult.payload(choices:)`.
// HIG: menus.md (a pull-down menu for a choice of few), lists-and-tables.md, accessibility.md (one element per row, adjustable).
// APIs: Menu, View.accessibilityAdjustableAction(_:), View.accessibilityActions(_:), AnyLayout.
import SwiftUI
import TimetableCore
import TimetableUI

/// `ShareImportPreview` for a calendar file: the preview follows the student's choices, worked out off the main actor.
struct CalendarImportPreview: View {
    let calendar: CalendarImport
    @Bindable var flow: PhotoImportModel
    var keepUpToDate: Binding<Bool>?
    let profile: UserProfile?
    let onFinish: (Bool) -> Void

    var body: some View {
        let preview = flow.calendarPreview ?? calendar.suggested
        let isCurrent = preview.choices == flow.calendarChoices.choices
        ShareImportPreview(resolved: preview.resolved ?? calendar.resolved, notices: calendar.notices, keepUpToDate: keepUpToDate,
                           singles: flow.calendarChoices.events.isEmpty ? nil : $flow.calendarChoices,
                           calendarCounts: .init(lessons: preview.lessonCount, exams: preview.examCount),
                           blockedKey: preview.problemKey, isUpdating: !isCurrent, profile: profile, onFinish: onFinish)
            .task(id: flow.calendarChoices.choices) {
                let choices = flow.calendarChoices.choices
                guard flow.calendarPreview?.choices != choices else { return }
                let next = await CalendarImport.preview(of: calendar, choices: choices)
                guard !Task.isCancelled else { return }   // a newer choice is being worked out
                flow.calendarPreview = next
            }
    }
}

/// The section: a bulk choice, the rows (a limit, then "Show All"), a line that explains it.
struct CalendarSinglesSection: View {
    @Binding var choices: CalendarSingleChoices
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Section {
            if choices.events.count > 1 {
                // One group per suggestion: a bulk choice never reaches the events suggested otherwise.
                Menu {
                    ForEach(choices.groups, id: \.self) { group in
                        Section {
                            ForEach(ICSSingleChoice.allCases, id: \.self) { choice in
                                Button { choices.chooseAll(choice, suggested: group) } label: {
                                    option(choice, isChosen: choices.commonChoice(suggested: group) == choice)
                                }
                            }
                        } header: {
                            Text(group == .exam ? "import.calendar.single.group.exam" : "import.calendar.single.group.lesson")
                        }
                    }
                } label: {
                    Label { Text("import.calendar.single.chooseAll") } icon: { Image(systemName: "checklist") }
                }
            }
            ForEach(choices.visibleIndices, id: \.self) { index in row(index) }
            if choices.hiddenCount > 0 {
                Button { choices.showAll() } label: {
                    Text(verbatim: model.renderer.format(key: "import.calendar.single.showAll", arguments: [.integer(Int64(choices.events.count))]))
                }
            }
        } header: {
            Text("import.calendar.single.header")
        } footer: {
            Text("import.calendar.single.footer")
        }
    }

    private func row(_ index: Int) -> some View {
        let event = choices.events[index], choice = choices.choices[index]
        let isLarge = typeSize.isAccessibilitySize
        let layout = isLarge ? AnyLayout(VStackLayout(alignment: .leading, spacing: 8)) : AnyLayout(HStackLayout(spacing: 12))
        return layout {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: event.subject)
                    .fixedSize(horizontal: false, vertical: true)
                Text(verbatim: when(event))
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .monospacedDigit()
                    .fixedSize(horizontal: false, vertical: true)
            }
            if !isLarge { Spacer(minLength: 0) }
            Menu {
                ForEach(event.choices, id: \.self) { option in
                    Button { choices.choose(option, at: index) } label: { self.option(option, isChosen: option == choice) }
                }
            } label: {
                Text(LocalizedStringKey(choice.l10nKey))
            }
            .fixedSize()
        }
        // One VoiceOver element: name and date, the choice as its value, swipe up or down to change it.
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: model.renderer.format(key: "import.calendar.single.row",
                                                                 arguments: [.text(event.subject), .text(when(event))])))
        .accessibilityValue(Text(LocalizedStringKey(choice.l10nKey)))
        .accessibilityAdjustableAction { direction in
            switch direction {
            case .increment: choices.step(at: index, by: 1)
            case .decrement: choices.step(at: index, by: -1)
            @unknown default: break
            }
        }
        .accessibilityActions {
            ForEach(event.choices, id: \.self) { option in
                Button { choices.choose(option, at: index) } label: { Text(LocalizedStringKey(option.l10nKey)) }
            }
        }
    }

    @ViewBuilder private func option(_ choice: ICSSingleChoice, isChosen: Bool) -> some View {
        if isChosen {
            Label { Text(LocalizedStringKey(choice.l10nKey)) } icon: { Image(systemName: "checkmark") }
        } else {
            Text(LocalizedStringKey(choice.l10nKey))
        }
    }

    /// "Mon, Feb 1 · 09:00–11:00" (the year only when it is not this one), or "… · All Day" for an exam day without a time.
    private func when(_ event: ICSSingleEvent) -> String {
        let date = model.formatter.contextualDate(event.date, today: model.today, style: .abbreviated)
        guard let start = event.start, let end = event.end else {
            return model.renderer.format(key: "import.calendar.single.whenAllDay", arguments: [.text(date)])
        }
        return model.renderer.format(key: "import.calendar.single.when", arguments: [.text(date), .text(model.formatter.timeRange(start, end))])
    }
}
