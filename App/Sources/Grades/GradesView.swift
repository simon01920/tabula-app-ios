// The grade pages of the Exams tab (STUDENT_TOOLS §5): the first row of the tab, the averages of the active timetable and
// one subject's grades. No scale has a "best" direction, so nothing here is coloured by the value.
// All numbers and VoiceOver sentences come from `GradesModel` / `SubjectGradesModel` (TimetableUI, Linux-tested).
import SwiftUI
import TimetableCore
import TimetableUI

/// The first row of the Exams tab: "Grades" with the overall average.
struct GradesLinkRow: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let average = model.database.flatMap { database in
            model.activeTimetable.flatMap {
                GradesModel.make(database: database, timetableID: $0.id, today: model.today, renderer: model.renderer).overallText
            }
        }
        NavigationLink(value: ExamsPage.grades) {
            LabeledContent {
                if let average { Text(verbatim: average).monospacedDigit() }
            } label: {
                Label { Text("grades.title") } icon: { Image(AppSymbol.grade) }
            }
            .frame(minHeight: 44)
        }
        .accessibilityLabel(Text("grades.title"))
        .accessibilityValue(Text(verbatim: average.map {
            model.renderer.format(key: "a11y.grades.average", arguments: [.text($0)])
        } ?? ""))
    }
}

/// Overall average, period and the subjects with their average and count.
struct GradesView: View {
    let present: (ExamsSheet) -> Void
    @Environment(AppModel.self) private var model
    /// The view choice (not stored); `nil` = the initial period.
    @State private var period: GradePeriod?

    var body: some View {
        content
            .readableWidth()
            .navigationTitle(Text("grades.title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button { add() } label: {
                        Label { Text("grades.add") } icon: { Image(systemName: "plus") }
                    }
                    .disabled(model.activeTimetable == nil || model.isReadOnly)
                }
            }
    }

    private func add() { present(.grade(.new(subject: nil, exam: nil))) }

    @ViewBuilder
    private var content: some View {
        if let database = model.database, let timetable = model.activeTimetable {
            let grades = GradesModel.make(database: database, timetableID: timetable.id, period: period, today: model.today,
                                          renderer: model.renderer)
            if grades.showsList {
                list(grades)
            } else {
                empty
            }
        } else {
            empty
        }
    }

    private var empty: some View {
        ContentUnavailableView {
            Label { Text("grades.empty.title") } icon: { Image(AppSymbol.grade) }
        } description: {
            Text("grades.empty.message")
        } actions: {
            Button(action: add) { Text("grades.add").frame(minHeight: 44).onInkLabel() }
                .buttonStyle(.borderedProminent)
                .disabled(model.activeTimetable == nil || model.isReadOnly)
        }
    }

    private func list(_ grades: GradesModel) -> some View {
        List {
            Section {
                if let overall = grades.overallText {
                    LabeledContent {
                        Text(verbatim: overall).font(.title2.weight(.semibold)).monospacedDigit().foregroundStyle(.primary)
                    } label: {
                        Text("grades.overall")
                    }
                    .frame(minHeight: 44)
                }
                if let weighted = grades.creditAverageText {
                    LabeledContent {
                        Text(verbatim: weighted).font(.title3.weight(.semibold)).monospacedDigit().foregroundStyle(.primary)
                    } label: {
                        Text("grades.credits.average")
                    }
                    .frame(minHeight: 44)
                }
                if grades.periods.count > 1 {
                    Picker(selection: Binding(get: { grades.period }, set: { period = $0 })) {
                        ForEach(grades.periods, id: \.self) {
                            Text(LocalizedStringKey(GradesModel.periodKey($0))).tag($0)
                        }
                    } label: {
                        Text("grades.period")
                    }
                    .frame(minHeight: 44)
                }
            } footer: {
                if grades.overallText != nil {
                    Text(LocalizedStringKey(grades.credits == nil ? "grades.overall.footer" : "grades.overall.footer.withCredits"))
                }
            }
            if let credits = grades.credits {
                Section {
                    VStack(alignment: .leading, spacing: 8) {
                        LabeledContent {
                            Text(verbatim: credits.valueText).monospacedDigit().foregroundStyle(.primary)
                        } label: {
                            Text("grades.credits.earned")
                        }
                        // The text carries the meaning; the bar only repeats it.
                        ProgressView(value: credits.fraction).accessibilityHidden(true)
                    }
                    .padding(.vertical, 4)
                    .accessibilityElement(children: .combine)
                } footer: {
                    if grades.creditAverageLeavesOut { Text("grades.credits.leftOut") }
                }
            }
            Section {
                if grades.rows.isEmpty {
                    Text("grades.empty.period").foregroundStyle(.secondary)
                }
                ForEach(grades.rows) { row in
                    NavigationLink(value: ExamsPage.gradeSubject(row.id, grades.period)) {
                        subjectRow(row)
                    }
                }
            } header: {
                Text("grades.subjects")
            }
        }
    }

    private func subjectRow(_ row: GradesModel.SubjectRow) -> some View {
        AdaptiveStack(spacing: 12) {
            SubjectBadge(subject: row.subject, size: 36)
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: row.subject.name)
                Text(verbatim: row.countText).font(.footnote).foregroundStyle(.secondary)
                if let credits = row.creditsText {
                    CreditsLine(text: credits, earned: row.creditsEarned)
                }
            }
            .frame(maxWidth: .infinity, alignment: .leading)
            Text(verbatim: row.averageText).font(.title3.weight(.semibold)).monospacedDigit()
        }
        .frame(minHeight: 44)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: row.accessibilityLabel))
    }
}

/// "6 credits" and, when earned, a seal with the word (never colour alone).
struct CreditsLine: View {
    let text: String
    let earned: Bool

    var body: some View {
        HStack(spacing: 6) {
            Text(verbatim: text)
            if earned {
                Label { Text("grades.credits.earnedMark") } icon: { Image(systemName: "checkmark.seal") }
                    .labelStyle(.titleAndIcon)
            }
        }
        .font(.footnote)
        .foregroundStyle(.secondary)
    }
}

/// One subject's grades by date: tap to edit, swipe to delete.
struct GradeSubjectView: View {
    let subjectID: Subject.ID
    let period: GradePeriod
    let present: (ExamsSheet) -> Void
    @Environment(AppModel.self) private var model

    private var subject: Subject? {
        model.database?.subjects.first { $0.id == subjectID && !$0.isDeleted }
    }

    var body: some View {
        let subject = subject
        Group {
            if let database = model.database, let subject {
                list(SubjectGradesModel.make(database: database, subject: subject, period: period, today: model.today,
                                             renderer: model.renderer))
            } else {
                ContentUnavailableView {
                    Label { Text("grades.empty.title") } icon: { Image(AppSymbol.grade) }
                }
            }
        }
        .readableWidth()
        .navigationTitle(Text(verbatim: subject?.name ?? ""))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .primaryAction) {
                Button { present(.grade(.new(subject: subjectID, exam: nil))) } label: {
                    Label { Text("grades.add") } icon: { Image(systemName: "plus") }
                }
                .disabled(subject == nil || model.isReadOnly)
            }
        }
    }

    private func list(_ grades: SubjectGradesModel) -> some View {
        List {
            if let average = grades.averageText {
                Section {
                    LabeledContent {
                        Text(verbatim: average).font(.title2.weight(.semibold)).monospacedDigit().foregroundStyle(.primary)
                    } label: {
                        Text("grades.average")
                    }
                    .frame(minHeight: 44)
                }
            }
            if let credits = grades.creditsText {
                Section {
                    Button { present(.subject(subjectID)) } label: {
                        LabeledContent {
                            CreditsLine(text: credits, earned: grades.creditsEarned)
                        } label: {
                            Text("editor.subject.credits").foregroundStyle(.primary)
                        }
                        .frame(minHeight: 44)
                        .contentShape(Rectangle())
                    }
                    .disabled(model.isReadOnly)
                    .accessibilityHint(Text("grades.credits.editHint"))
                }
            }
            Section {
                if grades.rows.isEmpty {
                    Text("grades.empty.period").foregroundStyle(.secondary)
                }
                ForEach(grades.rows) { row in
                    gradeRow(row)
                }
            }
        }
    }

    private func gradeRow(_ row: SubjectGradesModel.Row) -> some View {
        Button { present(.grade(.existing(row.id))) } label: {
            AdaptiveStack(spacing: 12) {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: row.title)
                    Text(verbatim: row.dateText).font(.footnote).foregroundStyle(.secondary)
                    if let weight = row.weightText {
                        Text(verbatim: weight).font(.footnote).foregroundStyle(.secondary)
                    }
                }
                .frame(maxWidth: .infinity, alignment: .leading)
                Text(verbatim: row.valueText).font(.title3.weight(.semibold)).monospacedDigit()
            }
            .frame(minHeight: 44)
            .contentShape(Rectangle())
        }
        .tint(.primary)
        .accessibilityElement(children: .ignore)
        .accessibilityLabel(Text(verbatim: row.accessibilityLabel))
        .accessibilityAddTraits(.isButton)
        .accessibilityAction { present(.grade(.existing(row.id))) }
        .accessibilityAction(named: Text("editor.common.delete")) { delete(row.id) }
        .swipeActions(edge: .trailing, allowsFullSwipe: false) {
            Button(role: .destructive) { delete(row.id) } label: {
                Label { Text("editor.common.delete") } icon: { Image(AppSymbol.delete) }
            }
        }
    }

    private func delete(_ id: Grade.ID) { model.apply(.delete(id)) }
}
