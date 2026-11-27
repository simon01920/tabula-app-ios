// Absence tracking in the app (A2, human decisions 2026-11-27): a record of missed lessons, never attendance; an
// unmarked lesson means "nothing recorded". Counting, defaults and the records are A1's (TimetableCore
// `AbsenceCounter`, `AbsenceRecorder`, `AbsenceSettings`); the phrases are `AbsencePresentation` (TimetableUI).
//
//   LessonAbsenceSection  the lesson detail's "Absences" section: the mark switch ("Mark Absent: Matematika, Tue 14 Oct")
//                         on a started, not cancelled occurrence (an existing mark stays switchable, also on a cancelled
//                         one, with a note), and the group's one-line summary linking to its page.
//   AbsenceStatusRow      symbol (reached / over only) + the summary line; the words carry the state, never colour.
//   AllowanceStepper      a stepper whose lowest step is "Not set" (optional), used by Settings, a course page and
//                         onboarding.
// Off (Settings › Absences) hides all of it; records and settings stay.
// HIG: toggles.md (a switch for a state that is on or off), steppers (value shown next to the control),
//      accessibility.md (never colour alone, 44 pt targets).
// APIs: Toggle(isOn:label:), Stepper(value:in:label:), LabeledContent(content:label:), NavigationLink(destination:label:),
//       accessibilityValue(_:).
import SwiftUI
import TimetableCore
import TimetableUI

/// The absence settings in effect and a writer that marks them as the user's own choice.
@MainActor
enum AbsenceSettingsAccess {
    static func current(_ model: AppModel) -> AbsenceSettings { model.settings.absenceSettings }

    /// Applies `edit` to the effective settings and stores the result as user-set (a later school-type change keeps it).
    static func update(_ model: AppModel, _ edit: @escaping @Sendable (inout AbsenceSettings) -> Void) {
        model.apply(.settings { settings in
            var absences = settings.absenceSettings
            edit(&absences)
            settings.setAbsenceSettings(absences)
        })
    }
}

/// The lesson detail's absence section (nothing when tracking is off, for one-off lessons, and for untracked lesson
/// types without a mark).
struct LessonAbsenceSection: View {
    let lesson: ResolvedLesson
    @Environment(AppModel.self) private var model
    @State private var rejection: AbsenceRecorder.Rejection?

    var body: some View {
        if let database = model.database, database.settings.absenceSettings.isEnabled,
           case .lesson(let lessonID) = lesson.source {
            content(database: database, lessonID: lessonID)
        }
    }

    @ViewBuilder
    private func content(database: TabulaDatabase, lessonID: Lesson.ID) -> some View {
        let settings = database.settings.absenceSettings
        let marked = AbsenceCounter.record(lessonID: lessonID, date: lesson.date, in: database) != nil
        let stored = database.lessons.first { $0.id == lessonID && !$0.isDeleted }
        let group = AbsenceGroup(subjectID: stored?.subjectID ?? lesson.subject.id,
                                 lessonType: stored?.lessonType ?? lesson.lessonType)
        let summary = AbsenceCounter.summary(of: lesson.timetableID, in: database, today: model.today,
                                             context: model.calendarContext)
        let count = summary.count(for: group)
        let subject = database.subjects.first { $0.id == group.subjectID && !$0.isDeleted }
        let tracked = settings.allowance(for: group.lessonType, subject: subject) != .untracked
        let canMark = tracked && AbsenceRecorder.canMark(lesson, now: model.now)
        if marked || tracked {
            Section {
                if marked || canMark {
                    Toggle(isOn: Binding(get: { marked }, set: { setMarked($0, lessonID: lessonID) })) {
                        Label {
                            Text(verbatim: markTitle)
                        } icon: {
                            Image(AppSymbol.absent)
                        }
                    }
                    .frame(minHeight: 44)
                    .disabled(model.isReadOnly)
                    .absenceRejectionAlert($rejection)   // on the row: a Section modifier repeats per row
                }
                summaryRow(summary: summary, count: count, group: group)
            } header: {
                Text("absences.detail.header")
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    if marked && lesson.status == .cancelled { Text("absences.detail.cancelledNote") }
                    Text(verbatim: periodFooter(summary, database: database))
                }
            }
        }
    }

    @ViewBuilder
    private func summaryRow(summary: AbsenceSummary, count: AbsenceGroupCount?, group: AbsenceGroup) -> some View {
        if summary.settings.mode.effective == .overall {
            NavigationLink {
                AbsencesSettingsView()
            } label: {
                Text(verbatim: AbsencePresentation.total(summary.total, renderer: model.renderer))
            }
        } else if let count {
            NavigationLink {
                AbsenceGroupView(group: group, timetableID: lesson.timetableID)
            } label: {
                AbsenceStatusRow(count: count.count, allowance: count.allowance)
            }
        }
    }

    /// "Mark Absent: Matematika, Tue 14 Oct": names the lesson and the date.
    private var markTitle: String {
        model.renderer.format(key: "absences.detail.mark", arguments: [
            .text(lesson.subject.name),
            .text(model.formatter.contextualDate(lesson.date, today: model.today, style: .abbreviated))])
    }

    private func periodFooter(_ summary: AbsenceSummary, database: TabulaDatabase) -> String {
        let terms = database.terms.filter { $0.timetableID == lesson.timetableID }
        let name = AbsencePresentation.periodName(summary.settings.period, range: summary.period, terms: terms,
                                                  today: model.today, renderer: model.renderer)
        return AbsencePresentation.periodFooter(name, renderer: model.renderer)
    }

    private func setMarked(_ marked: Bool, lessonID: Lesson.ID) {
        if marked {
            let result = model.apply(.markAbsence(lessonID: lessonID, date: lesson.date, context: model.calendarContext))
            if case .failed(.absenceRejected(let reason)) = result { rejection = reason }
        } else {
            model.apply(.clearAbsence(lessonID: lessonID, date: lesson.date))
        }
    }
}

extension View {
    /// "Couldn't Mark Absent" with the reason (`MutationError.absenceRejected`).
    func absenceRejectionAlert(_ rejection: Binding<AbsenceRecorder.Rejection?>) -> some View {
        alert(Text("absences.error.title"), isPresented: Binding(get: { rejection.wrappedValue != nil },
                                                                 set: { if !$0 { rejection.wrappedValue = nil } })) {
            Button { } label: { Text("absences.error.ok") }
        } message: {
            if let reason = rejection.wrappedValue { Text(LocalizedStringKey(AbsencePresentation.rejectionKey(reason))) }
        }
    }
}

/// A group's state: the reached / over symbol (none below the allowance) and the summary line.
struct AbsenceStatusRow: View {
    let count: Int
    /// `nil`: no allowance applies (overall mode or none set): the count alone.
    let allowance: Int?
    var title: String?
    @Environment(AppModel.self) private var model

    var body: some View {
        let line = AbsencePresentation.line(count: count, allowance: allowance, renderer: model.renderer)
        let state = AbsenceState(count: count, allowance: allowance)
        let status = HStack(alignment: .firstTextBaseline, spacing: 6) {
            if let symbol = AbsencePresentation.symbol(state) {
                Image(symbol)
                    .foregroundStyle(state == .reached ? Color.primary : Color.correction)
                    .accessibilityHidden(true)   // the line says "allowance reached" / "1 over"
            }
            Text(verbatim: line).monospacedDigit().fixedSize(horizontal: false, vertical: true)
        }
        VStack(alignment: .leading, spacing: 2) {
            if let title {
                Text(verbatim: title).fixedSize(horizontal: false, vertical: true)
                status.font(.subheadline).foregroundStyle(.secondary)
            } else {
                status
            }
        }
        .frame(maxWidth: .infinity, minHeight: 44, alignment: .leading)
        .accessibilityElement(children: .combine)
    }
}

/// A stepper over an optional allowance: with `allowsUnset`, the step below 0 is "Not set".
struct AllowanceStepper: View {
    let titleKey: LocalizedStringKey
    @Binding var value: Int?
    var allowsUnset = true

    private var lowest: Int { allowsUnset ? -1 : 0 }

    var body: some View {
        Stepper(value: Binding(get: { value ?? lowest },
                               set: { value = $0 < 0 ? nil : $0 }),
                in: lowest...AbsenceCounter.maxAllowance) {
            LabeledContent {
                valueText.monospacedDigit()
            } label: {
                Text(titleKey).fixedSize(horizontal: false, vertical: true)
            }
        }
        .frame(minHeight: 44)
        .accessibilityValue(valueText)
    }

    private var valueText: Text {
        if let value { Text(verbatim: value.formatted()) } else { Text("absences.allowance.notSet") }
    }
}

extension LessonDetailTarget {
    /// The detail of a marked occurrence (`lessonID` on `date`).
    init(timetableID: Timetable.ID, lessonID: Lesson.ID, date: LocalDate) {
        self.timetableID = timetableID
        occurrenceID = .lesson(lessonID, on: date)
        self.date = date
    }
}
