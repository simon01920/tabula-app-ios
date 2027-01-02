// One-time events of a calendar file (STUDENT_TOOLS.md §4.1, "Pick in the preview"): under the weekly lessons of the import
// preview, one row per event with Exam / Single Lesson / Leave Out (the suggestion preselected). Nothing becomes an exam the
// student has not seen here. State and rules: `CalendarSingleChoices` (TimetableUI) and `ICSImportResult.payload(choices:)`.
// HIG: menus.md (a pull-down menu for a choice of few), lists-and-tables.md, accessibility.md (one element per row, adjustable).
// APIs: Menu, View.accessibilityAdjustableAction(_:), View.accessibilityActions(_:), AnyLayout.
import SwiftUI
import TimetableCore
import TimetableUI

/// `ShareImportPreview` for a calendar file: the preview follows the student's choices.
struct CalendarImportPreview: View {
    let calendar: CalendarImport
    var keepUpToDate: Binding<Bool>?
    let profile: UserProfile?
    let onFinish: (Bool) -> Void

    @State private var choices: CalendarSingleChoices
    /// The timetable for `choices`, or the catalog key of why it cannot be imported (all left out, over a limit).
    @State private var resolved: Result<ResolvedShare, CalendarImport.Problem>

    init(calendar: CalendarImport, keepUpToDate: Binding<Bool>?, profile: UserProfile?, onFinish: @escaping (Bool) -> Void) {
        self.calendar = calendar
        self.keepUpToDate = keepUpToDate
        self.profile = profile
        self.onFinish = onFinish
        let choices = CalendarSingleChoices(events: calendar.result.singles)
        _choices = State(initialValue: choices)
        _resolved = State(initialValue: Self.resolve(calendar, choices.choices))
    }

    var body: some View {
        ShareImportPreview(resolved: (try? resolved.get()) ?? calendar.resolved, notices: calendar.notices, keepUpToDate: keepUpToDate,
                           singles: choices.events.isEmpty ? nil : $choices, blockedKey: blockedKey, profile: profile, onFinish: onFinish)
            .onChange(of: choices.choices) { _, new in resolved = Self.resolve(calendar, new) }
    }

    private var blockedKey: String? {
        if case .failure(let problem) = resolved { return problem.key }
        return nil
    }

    private static func resolve(_ calendar: CalendarImport, _ choices: [ICSSingleChoice]) -> Result<ResolvedShare, CalendarImport.Problem> {
        do {
            return .success(try calendar.resolved(choices: choices))
        } catch let error as ICSImportError {
            return .failure(CalendarImport.Problem(key: error.l10nKey))
        } catch {
            return .failure(CalendarImport.Problem(key: ICSImportError.damaged.l10nKey))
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
                Menu {
                    ForEach(ICSSingleChoice.allCases, id: \.self) { choice in
                        Button { choices.chooseAll(choice) } label: { option(choice, isChosen: choices.commonChoice == choice) }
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
