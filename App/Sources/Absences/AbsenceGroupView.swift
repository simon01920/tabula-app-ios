// One course's absence page (route `absences.summary`): the course is a subject × lesson type ("Matematika · Seminar";
// no type = the subject alone). Its summary line with the period, its own allowance (per-course mode), the missed
// lessons of the period (tap → the lesson detail with the mark switch; swipe → Remove) and "Add Missed Lesson",
// which records an earlier occurrence (AddMissedLessonSheet).
// Pushed from Settings › Absences and from the lesson detail; the sheets are hosted on the List, outside its sections
// (RISKS #99).
// APIs: List, Section(content:header:footer:), Toggle(isOn:label:), swipeActions(edge:allowsFullSwipe:content:),
//       Button(role:action:label:), sheet(item:) / sheet(isPresented:), navigationTitle(_:).
import SwiftUI
import TimetableCore
import TimetableUI

struct AbsenceGroupView: View {
    let group: AbsenceGroup
    let timetableID: Timetable.ID
    @Environment(AppModel.self) private var model
    @State private var adding = false
    @State private var detail: LessonDetailTarget?

    var body: some View {
        if let database = model.database {
            content(database)
        }
    }

    private func content(_ database: TabulaDatabase) -> some View {
        let summary = AbsenceCounter.summary(of: timetableID, in: database, today: model.today,
                                             context: model.calendarContext)
        let subjects = AbsencePresentation.subjectsByID(database.subjects)
        let records = AbsenceCounter.records(of: timetableID, in: database, period: summary.period)
            .filter { AbsenceCounter.group(of: $0, in: database) == group }
            .reversed()
        let perCourse = summary.settings.mode.effective == .perCourse
        let count = summary.count(for: group)
        return List {
            Section {
                // Overall mode, or an untracked type with old marks: the count alone.
                AbsenceStatusRow(count: count?.count ?? records.count, allowance: perCourse ? count?.allowance : nil)
            } footer: {
                Text(verbatim: periodFooter(summary, database: database))
            }
            if perCourse, let subject = subjects[group.subjectID] {
                ownAllowanceSection(subject: subject, settings: summary.settings)
            }
            if !records.isEmpty {
                Section {
                    ForEach(Array(records)) { record in
                        recordRow(record, database: database)
                    }
                } header: {
                    Text("absences.summary.missed")
                }
            }
            Section {
                Button { adding = true } label: {
                    Label { Text("absences.summary.add") } icon: { Image(systemName: "plus.circle.fill") }
                        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
                }
                .disabled(model.isReadOnly)
            }
        }
        .readableWidth()
        .navigationTitle(Text(verbatim: AbsencePresentation.groupName(group, subjects: subjects, renderer: model.renderer)))
        .navigationBarTitleDisplayMode(.inline)
        .sheet(isPresented: $adding) { AddMissedLessonSheet(group: group, timetableID: timetableID) }
        .sheet(item: $detail) { LessonDetailView(target: $0) }
    }

    private func recordRow(_ record: Absence, database: TabulaDatabase) -> some View {
        let lesson = model.resolver(for: timetableID)?.day(record.date).entries.first { $0.id == record.occurrenceID }
        let date = model.formatter.contextualDate(record.date, today: model.today, style: .abbreviated)
        return Button {
            detail = LessonDetailTarget(timetableID: timetableID, lessonID: record.lessonID, date: record.date)
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: date).foregroundStyle(.primary)
                if let lesson {
                    Text(verbatim: model.formatter.timeRange(lesson.startTime, lesson.endTime))
                        .font(.subheadline)
                        .monospacedDigit()
                        .foregroundStyle(.secondary)
                    if lesson.status == .cancelled {
                        Text("absences.detail.cancelledShort").font(.subheadline).foregroundStyle(.secondary)
                    }
                }
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .tint(.primary)   // a row, not a tinted text button (seen in CI screenshots)
        .accessibilityElement(children: .combine)
        .swipeActions(edge: .trailing, allowsFullSwipe: true) {
            Button(role: .destructive) {
                model.apply(.clearAbsence(lessonID: record.lessonID, date: record.date))
            } label: {
                Label { Text("absences.summary.remove") } icon: { Image(AppSymbol.delete) }
            }
        }
        .accessibilityAction(named: Text("absences.summary.remove")) {
            model.apply(.clearAbsence(lessonID: record.lessonID, date: record.date))
        }
    }

    /// The course's own allowance (overrides the type and app-wide defaults).
    private func ownAllowanceSection(subject: Subject, settings: AbsenceSettings) -> some View {
        let own = subject.absenceAllowance(for: group.lessonType)
        return Section {
            Toggle(isOn: Binding(get: { own != nil }, set: { on in
                setOwn(on ? (inherited(settings, subject: subject) ?? 2) : nil, subject: subject)
            })) {
                Text("absences.summary.ownAllowance")
            }
            .frame(minHeight: 44)
            if own != nil {
                AllowanceStepper(titleKey: "absences.summary.allowance",
                                 value: Binding(get: { own }, set: { setOwn($0 ?? 0, subject: subject) }),
                                 allowsUnset: false)
            }
        } footer: {
            Text("absences.allowance.note")
        }
        .disabled(model.isReadOnly)
    }

    /// The allowance this course would get without its own (type default, else app-wide).
    private func inherited(_ settings: AbsenceSettings, subject: Subject) -> Int? {
        var copy = subject
        copy.setAbsenceAllowance(nil, for: group.lessonType)
        if case .limit(let value) = settings.allowance(for: group.lessonType, subject: copy) { return value }
        return nil
    }

    private func setOwn(_ value: Int?, subject: Subject) {
        guard var current = model.database?.subjects.first(where: { $0.id == subject.id && !$0.isDeleted }) else { return }
        current.setAbsenceAllowance(value, for: group.lessonType)
        model.apply(.upsert(current))
    }

    private func periodFooter(_ summary: AbsenceSummary, database: TabulaDatabase) -> String {
        let terms = database.terms.filter { $0.timetableID == timetableID }
        let name = AbsencePresentation.periodName(summary.settings.period, range: summary.period, terms: terms,
                                                  today: model.today, renderer: model.renderer)
        return AbsencePresentation.periodFooter(name, renderer: model.renderer)
    }
}

/// "Add Missed Lesson": pick a past date, then that day's real occurrences of this course (cancelled ones and those
/// not started yet are left out; already marked ones are shown as such). There is no undated absence on a course.
struct AddMissedLessonSheet: View {
    let group: AbsenceGroup
    let timetableID: Timetable.ID
    @Environment(AppModel.self) private var model
    @Environment(\.dismiss) private var dismiss
    @State private var date: LocalDate?
    @State private var selected: Set<OccurrenceID> = []
    @State private var rejection: AbsenceRecorder.Rejection?
    /// The counting period's first day, read once when the sheet appears.
    @State private var periodStart: LocalDate?

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    DatePicker(selection: Binding(
                        get: { LocalDateBridge.instant(shownDate) },
                        set: { date = LocalDateBridge.date($0, fallback: shownDate); selected = [] }
                    ), in: LocalDateBridge.instant(earliest)...LocalDateBridge.instant(model.today),
                       displayedComponents: .date) {
                        Text("absences.add.date")
                    }
                    .environment(\.timeZone, LocalDateBridge.timeZone)
                    .environment(\.calendar, LocalDateBridge.calendar(locale: model.formatter.locale,
                                                                      firstWeekday: model.calendarContext.firstWeekday))
                }
                Section {
                    let lessons = occurrences(on: shownDate)
                    if lessons.isEmpty {
                        Text("absences.add.none").foregroundStyle(.secondary)
                    }
                    ForEach(lessons, id: \.lesson.id) { item in
                        occurrenceRow(item.lesson, marked: item.marked)
                    }
                } header: {
                    Text("absences.add.lessons")
                }
            }
            .navigationTitle(Text("absences.summary.add"))
            .navigationBarTitleDisplayMode(.inline)
            .onAppear {
                guard date == nil else { return }
                periodStart = model.database.map {
                    AbsenceCounter.summary(of: timetableID, in: $0, today: model.today, context: model.calendarContext).period.start
                }
                date = initialDate()
            }
            .absenceRejectionAlert($rejection)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Text("editor.common.cancel") }
                }
                ToolbarItem(placement: .confirmationAction) {
                    Button { add() } label: { Text("absences.add.confirm") }
                        .disabled(selected.isEmpty || model.isReadOnly)
                }
            }
        }
    }

    private func occurrenceRow(_ lesson: ResolvedLesson, marked: Bool) -> some View {
        let isOn = marked || selected.contains(lesson.id)
        return Button {
            guard !marked else { return }
            if selected.contains(lesson.id) { selected.remove(lesson.id) } else { selected.insert(lesson.id) }
        } label: {
            HStack {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: model.formatter.timeRange(lesson.startTime, lesson.endTime))
                        .monospacedDigit()
                        .foregroundStyle(.primary)
                    if marked { Text("absences.add.alreadyMarked").font(.subheadline).foregroundStyle(.secondary) }
                }
                Spacer(minLength: 8)
                Image(isOn ? AppSymbol.completed : AppSymbol.notCompleted)
                    .foregroundStyle(isOn ? Color.ink : Color.secondary)
                    .accessibilityHidden(true)
            }
            .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
            .contentShape(Rectangle())
        }
        .tint(.primary)
        .disabled(marked)
        .accessibilityElement(children: .combine)
        .accessibilityAddTraits(isOn ? .isSelected : [])
    }

    /// The day's live occurrences of this course that can be marked, with their mark state.
    private func occurrences(on date: LocalDate) -> [(lesson: ResolvedLesson, marked: Bool)] {
        guard let database = model.database, let resolver = model.resolver(for: timetableID) else { return [] }
        let lessons = Dictionary(database.lessons.filter { !$0.isDeleted }.map { ($0.id, $0) },
                                 uniquingKeysWith: { first, _ in first })
        return resolver.day(date).entries.compactMap { entry in
            guard case .lesson(let id) = entry.source, let stored = lessons[id],
                  AbsenceGroup(subjectID: stored.subjectID, lessonType: stored.lessonType) == group else { return nil }
            let marked = AbsenceCounter.record(lessonID: id, date: date, in: database) != nil
            guard marked || AbsenceRecorder.canMark(entry, now: model.now) else { return nil }
            return (entry, marked)
        }
    }

    private var shownDate: LocalDate { date ?? model.today }

    /// The first pickable day: the period start (a period starting after today allows only today).
    private var earliest: LocalDate { min(periodStart ?? model.today, model.today) }

    /// The latest day (today back to the period start, at most 366 days) with an unmarked occurrence, else today.
    private func initialDate() -> LocalDate {
        let stop = max(earliest, model.today.adding(days: -366))
        var day = model.today
        while day >= stop {
            if occurrences(on: day).contains(where: { !$0.marked }) { return day }
            day = day.adding(days: -1)
        }
        return model.today
    }

    private func add() {
        let day = shownDate
        let steps = occurrences(on: day).filter { selected.contains($0.lesson.id) && !$0.marked }.compactMap { item in
            if case .lesson(let id) = item.lesson.source { return DatabaseMutation.markAbsence(lessonID: id, date: day, context: model.calendarContext) }
            return nil
        }
        guard !steps.isEmpty else { return }
        switch model.apply(.batch(steps, label: "absences.addMissed")) {
        case .applied: dismiss()
        case .failed(.absenceRejected(let reason)): rejection = reason
        default: break
        }
    }
}
