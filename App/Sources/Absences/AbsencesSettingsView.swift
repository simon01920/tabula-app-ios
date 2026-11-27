// Settings › Absences (route `settings.absences`; A2, human decisions 2026-11-27). One Form:
//   1. "Track missed lessons" (off hides every absence view; records and settings are kept);
//   2. the summary of the active timetable for the period: overall "N missed lessons" first in overall mode, then one
//      row per course (subject × lesson type) sorted by urgency, each opening its page (own allowance, missed lessons,
//      Add Missed Lesson); the period is always named in the footer;
//   3. counting: Per course / Overall, and the period (current term, school year, one term, a custom range);
//   4. per course only: the default allowance (0 allowed, "Not set"), whether lectures are mandatory (not → lectures are
//      not tracked), and a separate allowance for lectures; footer: a personal tracking setting, not a school rule.
// Every change goes through `AbsenceSettingsAccess.update`, which marks the preferences as user-set (A1), so a later
// school-type change keeps them. No dashboard and no percentages: this is a record of missed lessons.
// HIG: settings.md (app settings in the app), toggles.md, pickers.md (menu picker for a short list), lists-and-tables.md.
// APIs: Form, Section, Toggle, Picker(selection:content:label:) (.menu), DatePicker(selection:in:displayedComponents:),
//       NavigationLink(destination:label:).
import SwiftUI
import TimetableCore
import TimetableUI

struct AbsencesSettingsView: View {
    @Environment(AppModel.self) private var model

    var body: some View {
        let settings = AbsenceSettingsAccess.current(model)
        Form {
            Section {
                Toggle(isOn: binding(\.isEnabled)) { Text("settings.absences.enabled") }
                    .frame(minHeight: 44)
            } footer: {
                Text("settings.absences.enabled.footer")
            }
            if settings.isEnabled {
                if let timetable = model.activeTimetable, let database = model.database {
                    summarySections(database: database, timetableID: timetable.id)
                }
                countingSection(settings)
                if settings.mode.effective == .perCourse {
                    AbsenceAllowanceSection(settings: settings) { edit in AbsenceSettingsAccess.update(model, edit) }
                }
            }
        }
        .disabled(model.isReadOnly)
        .readableWidth()
        .navigationTitle(Text("settings.absences.title"))
        .navigationBarTitleDisplayMode(.inline)
    }

    private func binding<Value: Sendable>(_ keyPath: WritableKeyPath<AbsenceSettings, Value> & Sendable) -> Binding<Value> {
        Binding(get: { AbsenceSettingsAccess.current(model)[keyPath: keyPath] },
                set: { value in AbsenceSettingsAccess.update(model) { $0[keyPath: keyPath] = value } })
    }

    // MARK: Summary

    @ViewBuilder
    private func summarySections(database: TabulaDatabase, timetableID: Timetable.ID) -> some View {
        let summary = AbsenceCounter.summary(of: timetableID, in: database, today: model.today,
                                             context: model.calendarContext)
        let subjects = Dictionary(database.subjects.filter { !$0.isDeleted }.map { ($0.id, $0) },
                                  uniquingKeysWith: { first, _ in first })
        let overall = summary.settings.mode.effective == .overall
        let groups = overall
            ? summary.groups.sorted { ($0.count, $1.group) > ($1.count, $0.group) }
            : AbsencePresentation.sortedByUrgency(summary.groups, subjects: subjects, locale: model.formatter.locale)
        Section {
            if overall {
                Text(verbatim: AbsencePresentation.total(summary.total, renderer: model.renderer))
                    .font(.body.weight(.semibold))
                    .frame(minHeight: 44, alignment: .leading)
            }
            ForEach(groups, id: \.group) { count in
                NavigationLink {
                    AbsenceGroupView(group: count.group, timetableID: timetableID)
                } label: {
                    AbsenceStatusRow(count: count.count, allowance: overall ? nil : count.allowance,
                                     title: AbsencePresentation.groupName(
                        count.group, subjects: subjects, renderer: model.renderer))
                }
            }
        } header: {
            Text(overall ? "settings.absences.summary.overall" : "settings.absences.summary.courses")
        } footer: {
            let terms = database.terms.filter { $0.timetableID == timetableID }
            Text(verbatim: AbsencePresentation.periodFooter(
                AbsencePresentation.periodName(summary.settings.period, range: summary.period, terms: terms,
                                               today: model.today, renderer: model.renderer),
                renderer: model.renderer))
        }
    }

    // MARK: Counting

    private func countingSection(_ settings: AbsenceSettings) -> some View {
        Section {
            Picker(selection: Binding(get: { settings.mode.effective }, set: { mode in
                AbsenceSettingsAccess.update(model) { $0.mode = mode }
            })) {
                Text("settings.absences.mode.perCourse").tag(AbsenceMode.perCourse)
                Text("settings.absences.mode.overall").tag(AbsenceMode.overall)
            } label: {
                Text("settings.absences.mode")
            }
            .frame(minHeight: 44)
            AbsencePeriodPicker(period: settings.period) { period in
                AbsenceSettingsAccess.update(model) { $0.period = period }
            }
        } header: {
            Text("settings.absences.counting")
        }
    }
}

/// The period rows: a menu picker (current term, school year, each term of the active timetable, custom range) and, for
/// a custom range, its two dates.
struct AbsencePeriodPicker: View {
    let period: AbsencePeriod
    let set: (AbsencePeriod) -> Void
    @Environment(AppModel.self) private var model

    /// The picker's options; `.range` carries the shown range so switching to it keeps sensible dates.
    private enum Choice: Hashable {
        case currentTerm, schoolYear, term(Term.ID), custom
    }

    private var terms: [Term] {
        guard let id = model.activeTimetable?.id else { return [] }
        return (model.database?.terms ?? []).filter { $0.timetableID == id && !$0.isDeleted }
            .sorted { ($0.range.start, $0.id) < ($1.range.start, $1.id) }
    }

    private var choice: Choice {
        switch period {
        case .currentTerm: return .currentTerm
        case .schoolYear, .unknown: return .schoolYear
        case .term(let id): return terms.contains { $0.id == id } ? .term(id) : .currentTerm
        case .range: return .custom
        }
    }

    private var shownRange: LocalDateRange { period.dateRange(today: model.today, terms: terms) }

    var body: some View {
        Picker(selection: Binding(get: { choice }, set: { choice in
            switch choice {
            case .currentTerm: set(.currentTerm)
            case .schoolYear: set(.schoolYear)
            case .term(let id): set(.term(id))
            case .custom: set(.range(shownRange))
            }
        })) {
            Text("settings.absences.period.currentTerm").tag(Choice.currentTerm)
            Text("settings.absences.period.schoolYear").tag(Choice.schoolYear)
            ForEach(terms) { term in
                Text(verbatim: term.name).tag(Choice.term(term.id))
            }
            Text("settings.absences.period.custom").tag(Choice.custom)
        } label: {
            Text("settings.absences.period")
        }
        .frame(minHeight: 44)
        if case .range(let range) = period {
            dateRow("settings.absences.period.from", range.start, in: LocalDate.earliest...range.end) {
                set(.range(LocalDateRange(start: $0, end: range.end)))
            }
            dateRow("settings.absences.period.to", range.end, in: range.start...LocalDate.latest) {
                set(.range(LocalDateRange(start: range.start, end: $0)))
            }
        }
    }

    private func dateRow(_ key: LocalizedStringKey, _ value: LocalDate, in bounds: ClosedRange<LocalDate>,
                         set: @escaping (LocalDate) -> Void) -> some View {
        DatePicker(selection: Binding(get: { LocalDateBridge.instant(value) },
                                      set: { set(LocalDateBridge.date($0, fallback: value)) }),
                   in: LocalDateBridge.instant(bounds.lowerBound)...LocalDateBridge.instant(bounds.upperBound),
                   displayedComponents: .date) {
            Text(key)
        }
        .environment(\.timeZone, LocalDateBridge.timeZone)
        .environment(\.calendar, LocalDateBridge.calendar(locale: model.formatter.locale,
                                                          firstWeekday: model.calendarContext.firstWeekday))
    }
}

/// The allowance section of Settings: the shared rows plus the note that it is the student's own setting.
struct AbsenceAllowanceSection: View {
    let settings: AbsenceSettings
    let update: (@escaping @Sendable (inout AbsenceSettings) -> Void) -> Void

    var body: some View {
        Section {
            AbsenceAllowanceRows(settings: settings, update: update)
        } header: {
            Text("absences.allowance.header")
        } footer: {
            Text("absences.allowance.note")
        }
    }
}

/// The allowance rows shared by Settings and onboarding: the default per course, whether lectures are mandatory (not →
/// lectures are not tracked, said in a line below), and a separate allowance for lectures.
struct AbsenceAllowanceRows: View {
    let settings: AbsenceSettings
    let update: (@escaping @Sendable (inout AbsenceSettings) -> Void) -> Void

    private var lecturesTracked: Bool { settings.isTracked(.lecture) }
    private var lecturesDiffer: Bool { lecturesTracked && settings.typeAllowance(for: .lecture) != nil }

    var body: some View {
        AllowanceStepper(titleKey: "absences.allowance.perCourse",
                         value: Binding(get: { settings.defaultAllowance },
                                        set: { value in update { $0.defaultAllowance = value } }))
        Toggle(isOn: Binding(get: { lecturesTracked }, set: { tracked in
            update { $0.setTracked(tracked, for: .lecture) }
        })) {
            Text("absences.lectures.mandatory").fixedSize(horizontal: false, vertical: true)
        }
        .frame(minHeight: 44)
        if lecturesTracked {
            Toggle(isOn: Binding(get: { lecturesDiffer }, set: { differ in
                update { settings in
                    settings.setTypeAllowance(differ ? (settings.defaultAllowance ?? 2) : nil, for: .lecture)
                }
            })) {
                Text("absences.lectures.differ").fixedSize(horizontal: false, vertical: true)
            }
            .frame(minHeight: 44)
            if lecturesDiffer {
                AllowanceStepper(titleKey: "absences.allowance.lectures",
                                 value: Binding(get: { settings.typeAllowance(for: .lecture) },
                                                set: { value in update { $0.setTypeAllowance(value ?? 0, for: .lecture) } }),
                                 allowsUnset: false)
            }
        } else {
            Text("absences.lectures.untracked")
                .font(.subheadline)
                .foregroundStyle(.secondary)
                .fixedSize(horizontal: false, vertical: true)
        }
    }
}
