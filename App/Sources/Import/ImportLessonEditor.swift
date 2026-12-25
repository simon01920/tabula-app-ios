// Editing one imported lesson before approval (Phase 9 I2): what was read (verbatim), why it needs checking, the
// fields (every field is offered, D10), "Apply to all identical cells" when the same text appears elsewhere, Looks
// Right (keeps the reading and clears the flag) and Remove Lesson (e.g. a header read as a lesson). Day and periods (or
// times, for a calendar week) can be corrected too. The review screen applies the result through `ImportReview`.
// HIG: sheets.md (Cancel + Done), entering-data.md, text-fields.md.
import SwiftUI
import TimetableCore
import TimetableUI

struct ImportLessonEditor: View {
    enum Change {
        case values([(ImportField, String?)], applyToIdentical: Bool)
        case slot(day: Weekday, period: Int, span: Int)
        case times(day: Weekday, start: LocalTime, end: LocalTime)
        case confirm(applyToIdentical: Bool)
        case remove(applyToIdentical: Bool)
    }

    let lesson: ImportLesson
    /// The periods to choose from; empty when lessons carry their own times.
    let periods: [ImportPeriod]
    /// Lessons read from cells with the same text, this one included.
    let identicalCount: Int
    let onChange: (Change) -> Void

    static let editableFields: [ImportField] = [.subject, .room, .teacher, .building, .notes]

    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var values: [ImportField: String] = [:]
    @State private var applyToIdentical = true
    @State private var day: Weekday
    /// First and last period number.
    @State private var first: Int
    @State private var last: Int
    @State private var start: LocalTime
    @State private var end: LocalTime

    init(lesson: ImportLesson, periods: [ImportPeriod], identicalCount: Int, onChange: @escaping (Change) -> Void) {
        self.lesson = lesson
        self.periods = periods
        self.identicalCount = identicalCount
        self.onChange = onChange
        _day = State(initialValue: lesson.day)
        _first = State(initialValue: lesson.period)
        let index = periods.firstIndex { $0.number == lesson.period } ?? 0
        _last = State(initialValue: periods.isEmpty ? lesson.period : periods[min(index + lesson.span, periods.count) - 1].number)
        _start = State(initialValue: lesson.times?.start ?? .midnight)
        _end = State(initialValue: lesson.times?.end ?? .midnight)
    }

    var body: some View {
        NavigationStack {
            Form {
                if !lesson.sourceText.isEmpty {
                    Section {
                        Text(verbatim: lesson.sourceText)
                            .font(.body.monospaced())
                            .textSelection(.enabled)
                            .fixedSize(horizontal: false, vertical: true)
                    } header: {
                        Text("import.edit.readAs")
                    }
                }

                if lesson.needsReview, !lesson.reasons.isEmpty {
                    Section {
                        ForEach(lesson.reasons.sorted(), id: \.self) { reason in
                            Label { Text(LocalizedStringKey(reason.l10nKey)) } icon: {
                                Image(AppSymbol.warning).foregroundStyle(Color.changed)
                            }
                        }
                    } header: {
                        Text("import.edit.why")
                    }
                }

                Section {
                    ForEach(Self.editableFields, id: \.self) { field in
                        TextField(text: binding(field)) { Text(LocalizedStringKey(field.l10nKey)) }
                            .textInputAutocapitalization(field == .room ? .characters : .sentences)
                            .autocorrectionDisabled()
                            .accessibilityLabel(Text(LocalizedStringKey(field.l10nKey)))
                    }
                } header: {
                    Text("import.edit.fields")
                }

                slotSection

                if identicalCount > 1 {
                    Section {
                        Toggle(isOn: $applyToIdentical) {
                            Text(verbatim: model.renderer.format(key: "import.edit.applyToIdentical",
                                                                 arguments: [.integer(Int64(identicalCount))]))
                        }
                    } footer: {
                        Text("import.edit.applyToIdentical.footer")
                    }
                }

                Section {
                    if lesson.needsReview {
                        Button {
                            onChange(.confirm(applyToIdentical: identicalCount > 1 && applyToIdentical))
                            dismiss()
                        } label: {
                            Label { Text("import.edit.looksRight") } icon: { Image(systemName: "checkmark.circle") }
                        }
                    }
                    Button(role: .destructive) {
                        onChange(.remove(applyToIdentical: identicalCount > 1 && applyToIdentical))
                        dismiss()
                    } label: {
                        Label { Text("import.edit.remove") } icon: { Image(AppSymbol.delete) }
                    }
                }
            }
            .navigationTitle(Text("import.edit.title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Text("editor.common.cancel") }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button(action: save) { Text("editor.common.done") }
                        .disabled((values[.subject] ?? "").trimmingCharacters(in: .whitespaces).isEmpty || (periods.isEmpty && end <= start))
                }
            }
        }
        .onAppear {
            for field in Self.editableFields { values[field] = lesson[field] ?? "" }
        }
    }

    private var slotSection: some View {
        Section {
            Picker(selection: $day) {
                ForEach(Weekday.week(startingAt: model.calendarContext.firstWeekday), id: \.self) { Text(verbatim: model.formatter.weekdayName($0)).tag($0) }
            } label: {
                Text("editor.lesson.day")
            }
            if periods.isEmpty {
                TimeRow(titleKey: "editor.slot.start", time: $start)
                TimeRow(titleKey: "editor.slot.end", time: $end)
            } else {
                periodPicker("editor.slot.start", $first, periods, time: \.start)
                periodPicker("editor.slot.end", $last, periods.filter { $0.number >= first }, time: \.end)
            }
        } header: {
            Text("editor.slot.header")
        }
        .onChange(of: first) { if last < first { last = first } }
    }

    private func periodPicker(_ label: LocalizedStringKey, _ selection: Binding<Int>, _ options: [ImportPeriod],
                              time: @escaping (ImportPeriod) -> LocalTime) -> some View {
        Picker(selection: selection) {
            ForEach(options) { period in
                Text(verbatim: model.renderer.format(key: "editor.period.withTimes", arguments: [
                    .text(period.number.formatted(.number.locale(model.formatter.locale))), .text(model.formatter.time(time(period))),
                ])).tag(period.number)
            }
        } label: {
            Text(label)
        }
    }

    private func binding(_ field: ImportField) -> Binding<String> {
        Binding(get: { values[field] ?? "" }, set: { values[field] = $0 })
    }

    private func save() {
        let changed = Self.editableFields.compactMap { field -> (ImportField, String?)? in
            let value = (values[field] ?? "").trimmingCharacters(in: .whitespacesAndNewlines)
            return value == (lesson[field] ?? "") ? nil : (field, value.isEmpty ? nil : value)
        }
        if periods.isEmpty {
            if day != lesson.day || lesson.times != ImportTimes(start: start, end: end) { onChange(.times(day: day, start: start, end: end)) }
        } else {
            let span = max(1, periods.count { (first...max(first, last)).contains($0.number) })
            if day != lesson.day || first != lesson.period || span != lesson.span { onChange(.slot(day: day, period: first, span: span)) }
        }
        if !changed.isEmpty { onChange(.values(changed, applyToIdentical: identicalCount > 1 && applyToIdentical)) }
        dismiss()
    }
}
