// Revision (STUDENT_TOOLS §3): the section of an upcoming exam's detail and the "Plan Revision" sheet with its live
// preview. Sessions are tasks, so ticking one goes through the normal completion mutation (reminders follow).
// Logic: `StudyPlanDraft` / `StudySessions` (TimetableUI) and `StudyPlanner` (core), all Linux-tested.
// APIs: Stepper(value:in:label:), Picker, Toggle, swipeActions, safeAreaInset(edge:content:).
import SwiftUI
import TimetableCore
import TimetableUI

/// The stored sessions with their tick, and "Plan Revision" / "Change Plan".
struct RevisionSection: View {
    let exam: Exam
    let plan: () -> Void
    @Environment(AppModel.self) private var model

    var body: some View {
        if let database = model.database {
            let rows = StudySessions.rows(of: exam.id, in: database, now: model.calendarContext.local(from: model.now),
                                          renderer: model.renderer)
            if exam.date > model.today || !rows.isEmpty {
                Section {
                    ForEach(rows) { row in
                        HStack(alignment: .center, spacing: 8) {
                            TaskCompletionControl(isCompleted: row.isCompleted, subject: nil) { toggle(row.taskID) }
                            StudySessionText(row: row)
                        }
                        .disabled(model.isReadOnly)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(Text(verbatim: row.accessibilityLabel))
                        .accessibilityAddTraits(.isButton)
                        .accessibilityAction { toggle(row.taskID) }
                    }
                    Button(action: plan) {
                        Label {
                            Text(catalogKey: rows.contains { !$0.isCompleted } ? "exams.revision.change" : "exams.revision.plan")
                        } icon: {
                            Image(AppSymbol.study)
                        }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                    }
                    .disabled(model.isReadOnly || exam.date <= model.today)
                } header: {
                    Text("exams.revision.title")
                } footer: {
                    if rows.isEmpty { Text("exams.revision.empty") }
                }
            }
        }
    }

    private func toggle(_ id: TaskItem.ID?) {
        guard !model.isReadOnly, let task = model.database?.tasks.first(where: { $0.id == id && !$0.isDeleted }) else { return }
        if task.isCompleted {
            model.apply(.upsert(TaskEdits.reopened(task)))
        } else {
            model.apply(.completeTask(task.id, at: model.now))
        }
    }
}

/// Topic, then date and time range. Overdue has its icon, not only the colour.
private struct StudySessionText: View {
    let row: StudySessions.Row

    var body: some View {
        VStack(alignment: .leading, spacing: 2) {
            Text(verbatim: row.title)
                .strikethrough(row.isCompleted)
                .foregroundStyle(row.isCompleted ? Color.secondary : Color.primary)
            Label {
                // Two texts, so a large size wraps between them.
                AdaptiveStack(horizontalAlignment: .firstTextBaseline, spacing: 8) {
                    Text(verbatim: row.dateText)
                    Text(verbatim: row.timeText).monospacedDigit()
                }
            } icon: {
                Image(row.isOverdue ? AppSymbol.overdue : AppSymbol.time)
            }
            .font(.subheadline)
            .foregroundStyle(row.isOverdue ? Color.correction : Color.secondary)
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
    }
}

/// "Plan Revision": options, live preview (swipe removes a session) and "Add N Sessions".
struct StudyPlanSheet: View {
    let examID: Exam.ID
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    /// Built once (the free time is resolved in its initialiser).
    @State private var draft: StudyPlanDraft?
    /// Sessions swiped away; a changed option starts over.
    @State private var removed: Set<StudySession> = []
    @State private var failure: ApplyResult?

    private var exam: Exam? { model.database?.exams.first { $0.id == examID && !$0.isDeleted } }

    var body: some View {
        NavigationStack {
            Group {
                if let draft {
                    form(draft)
                } else if exam == nil {
                    ContentUnavailableView {
                        Label { Text("exams.detail.missing") } icon: { Image(systemName: "graduationcap") }
                    }
                } else {
                    ProgressView()
                }
            }
            .navigationTitle(Text(catalogKey: draft?.replacesPlan == true ? "exams.revision.change" : "exams.revision.plan"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Text("editor.common.cancel") }
                }
            }
        }
        .onAppear(perform: makeDraft)
    }

    private func makeDraft() {
        guard draft == nil, let database = model.database, let exam else { return }
        draft = StudyPlanDraft(exam: exam, database: database,
                               resolvers: ScheduleResolver.all(database: database, context: model.calendarContext),
                               now: model.calendarContext.local(from: model.now))
    }

    private func option<Value>(_ keyPath: WritableKeyPath<StudyPlanOptions, Value>, of draft: StudyPlanDraft) -> Binding<Value> {
        Binding(get: { draft.options[keyPath: keyPath] },
                set: { self.draft?.options[keyPath: keyPath] = $0; removed = [] })
    }

    private func count(_ key: String, _ value: Int) -> String {
        model.renderer.format(key: key, arguments: [.integer(Int64(value))])
    }

    private func form(_ draft: StudyPlanDraft) -> some View {
        let plan = draft.plan
        let preview = Array(zip(plan.sessions, StudySessions.rows(of: plan, renderer: model.renderer)))
            .filter { !removed.contains($0.0) }
        return Form {
            if let failure { ApplyResultSection(result: failure) }
            Section {
                Stepper(value: option(\.sessionCount, of: draft), in: StudyPlanOptions.sessionCounts) {
                    Text(verbatim: count("exams.revision.sessions", draft.options.sessionCount))
                }
                Picker(selection: option(\.minutes, of: draft)) {
                    ForEach(StudyPlanOptions.minuteChoices, id: \.self) {
                        Text(verbatim: count("exams.revision.minutes", $0)).tag($0)
                    }
                } label: {
                    Text("exams.revision.length")
                }
            }
            Section {
                Toggle(isOn: option(\.usesFreePeriods, of: draft)) { Text("exams.revision.freePeriods") }
                Toggle(isOn: option(\.usesAfterSchool, of: draft)) { Text("exams.revision.afterSchool") }
                Toggle(isOn: option(\.usesDaysOff, of: draft)) { Text("exams.revision.daysOff") }
                TimeRow(titleKey: "exams.revision.latestEnd", time: option(\.latestEnd, of: draft))
            } header: {
                Text("exams.revision.when")
            }
            Section {
                if plan.sessions.isEmpty {
                    Text("exams.revision.noTime").foregroundStyle(.secondary)
                }
                ForEach(preview, id: \.0) { session, row in
                    StudySessionText(row: row)
                        .accessibilityElement(children: .ignore)
                        .accessibilityLabel(Text(verbatim: row.accessibilityLabel))
                        .accessibilityAction(named: Text("exams.revision.remove")) { removed.insert(session) }
                        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
                            Button(role: .destructive) { removed.insert(session) } label: {
                                Label { Text("exams.revision.remove") } icon: { Image(AppSymbol.delete) }
                            }
                        }
                }
                // Said plainly: some requested sessions found no place.
                if plan.unplacedCount > 0 && !plan.sessions.isEmpty {
                    Label {
                        Text(verbatim: count("exams.revision.unplaced", plan.unplacedCount))
                    } icon: {
                        Image(AppSymbol.warning)
                    }
                    .font(.footnote)
                }
            } header: {
                Text("exams.revision.preview")
            } footer: {
                Text("exams.revision.footer")
            }
        }
        .safeAreaInset(edge: .bottom) {
            Button { add(preview.map(\.0)) } label: {
                Text(verbatim: count("exams.revision.add", preview.count))
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .onInkLabel()
            }
            .buttonStyle(.borderedProminent)
            .disabled(preview.isEmpty || model.isReadOnly)
            .padding(.horizontal)
            .padding(.bottom, 8)
        }
    }

    private func add(_ sessions: [StudySession]) {
        let result = model.apply(.setStudyPlan(examID, sessions: sessions), origin: .userSave)
        if case .applied = result { dismiss() } else { failure = result }
    }
}
