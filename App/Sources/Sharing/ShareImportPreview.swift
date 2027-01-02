// The import preview (PHASE7_PLAN decision 4): what arrives, then the choice. Shared text is the sender's data and is
// shown verbatim (never as a key or format). Field rule: rows without content are absent (no tasks → no tasks row,
// no conflicts → no conflicts section, a schedule without lesson periods → just its name).
// Buttons live in the bottom safe-area inset: "Add as New Timetable" (prominent, the default) and "Replace “…”"
// (destructive role → an alert that names what goes and where the backup copy is kept).
// APIs: View.safeAreaInset(edge:), Button(role: .destructive), View.alert(_:isPresented:actions:message:),
//       LabeledContent, Label(title:icon:).
// Phase 10 WP3 (B4): one import at a time. `isImporting` is set before the backup copy and the apply, both buttons
// are disabled while it is set, and a second tap (or the Replace alert confirming late) does nothing; it is cleared
// only when the import fails, so the sheet closing after a success cannot be followed by a duplicate.
import SwiftUI
import TimetableCore
import TimetableUI

struct ShareImportPreview: View {
    let resolved: ResolvedShare
    /// What the reader of a calendar left out or changed (STUDENT_TOOLS.md §4).
    var notices: [LocalizedText] = []
    /// A calendar link's "Keep Up to Date" switch (CALENDAR_LINKS.md §2); `nil` = not offered.
    var keepUpToDate: Binding<Bool>? = nil
    /// A calendar file's one-time events (STUDENT_TOOLS.md §4.1); `nil` = none, no section.
    var singles: Binding<CalendarSingleChoices>? = nil
    /// The chosen result's counts for a calendar file (also when it cannot be imported); `nil` = the summary's.
    var calendarCounts: CalendarCounts? = nil
    /// Catalog key of why the current choices cannot be imported (the buttons are off); `nil` = they can.
    var blockedKey: String? = nil
    /// The preview of the latest choices is still being worked out: the buttons wait.
    var isUpdating = false
    let profile: UserProfile?
    /// Called after a successful import (`true`) — the caller closes the sheet.
    let onFinish: (Bool) -> Void

    struct CalendarCounts {
        let lessons: Int
        let exams: Int
    }

    @Environment(AppModel.self) private var model
    @Environment(AppNavigation.self) private var navigation: AppNavigation?
    @Environment(\.dynamicTypeSize) private var typeSize
    @State private var confirmingReplace = false
    @State private var problemKey: String?
    @State private var isImporting = false

    private var summary: ShareImportSummary { resolved.summary }
    private var lessonCount: Int { calendarCounts?.lessons ?? summary.lessonCount }
    private var examCount: Int { calendarCounts?.exams ?? (summary.includesTasks ? summary.examCount : 0) }
    /// A calendar result with exams and no lessons goes into the active timetable, not into an empty new one (§4.1).
    private var examsTarget: Timetable? {
        guard calendarCounts != nil, let target = replaceTarget,
              case .examsInto = CalendarImportDestination(lessonCount: lessonCount, examCount: examCount, activeTimetable: target.id) else { return nil }
        return target
    }

    /// Exams of the result that `examsTarget` already has (same title, date and start): skipped.
    private var examsAlreadyThere: Int {
        guard let target = examsTarget, let database = model.database else { return 0 }
        var ids = SequentialIDGenerator(namespace: 0xE5), clock = HybridLogicalClock(node: 0xE5)
        return ICSImportResult.exams(resolved.payload.exams, into: target.id, of: database, ids: &ids, clock: &clock, now: model.now).skipped
    }
    private var canImport: Bool { blockedKey == nil && !isUpdating }

    /// The timetable "Replace" would remove (the active one); `nil` when there is none (first launch, onboarding).
    private var replaceTarget: Timetable? { model.activeTimetable }

    private var canAdd: Bool {
        guard let database = model.database else { return true }
        return TimetableManagement.canAdd(to: database, limit: model.entitlements.limit(.maxTimetables))
    }

    private var title: String {
        guard let emoji = summary.emoji, !emoji.isEmpty else { return summary.name }
        return model.renderer.format(key: "timetable.title.withEmoji", arguments: [.text(emoji), .text(summary.name)])
    }

    var body: some View {
        Form {
            if let keepUpToDate { CalendarLinkKeepSection(isOn: keepUpToDate) }
            Section {
                Text(verbatim: title)
                    .font(.title2.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                Label {
                    Text(verbatim: count("share.preview.lessons", lessonCount))
                } icon: { Image(AppSymbol.time) }
                if summary.includesTasks, summary.taskCount > 0 {
                    Label { Text(verbatim: count("share.preview.tasks", summary.taskCount)) } icon: { Image(AppSymbol.task) }
                }
                if examCount > 0 {
                    // A calendar's exams are counted with the word of its menu ("4 skúšky", not "4 písomky").
                    Label { Text(verbatim: count(calendarCounts == nil ? "share.preview.exams" : "import.calendar.single.examCount", examCount)) }
                        icon: { Image(AppSymbol.exam) }
                }
                if let leftOut = singles?.wrappedValue.count(of: .leaveOut), leftOut > 0 {
                    Label { Text(verbatim: count("import.calendar.single.leftOut", leftOut)) } icon: { Image(systemName: "minus.circle") }
                }
            }

            if let singles { CalendarSinglesSection(choices: singles) }

            if summary.conflictCount > 0 || !summary.warnings.isEmpty || !notices.isEmpty || blockedKey != nil || examsTarget != nil {
                Section {
                    if let blockedKey {
                        Label { Text(LocalizedStringKey(blockedKey)) } icon: { Image(AppSymbol.warning).foregroundStyle(Color.correction) }
                    } else if let target = examsTarget {
                        Label { Text(verbatim: model.renderer.format(key: "import.calendar.single.onlyExams", arguments: [.text(target.name)])) }
                            icon: { Image(AppSymbol.info) }
                        if examsAlreadyThere > 0 {
                            Label { Text(verbatim: count("import.calendar.single.alreadyThere", examsAlreadyThere)) } icon: { Image(AppSymbol.info) }
                        }
                    }
                    if summary.conflictCount > 0, blockedKey == nil {
                        Label {
                            Text(verbatim: count("share.preview.conflicts", summary.conflictCount))
                        } icon: { Image(AppSymbol.warning).foregroundStyle(Color.correction) }
                    }
                    // Exams into the active timetable: the warnings describe a new timetable, which is not made.
                    ForEach(notices + (examsTarget == nil ? summary.warnings.map(\.message) : []), id: \.self) { message in
                        Label { Text(verbatim: model.renderer.string(message)) } icon: { Image(AppSymbol.info) }
                    }
                } header: {
                    Text("share.preview.attention")
                }
            }

            if !summary.subjectNames.isEmpty, blockedKey == nil {
                Section {
                    ForEach(Array(summary.subjectNames.enumerated()), id: \.offset) { _, name in
                        Text(verbatim: name)
                    }
                } header: {
                    Text(verbatim: count("share.preview.subjects", summary.subjectNames.count))
                }
            }

            ForEach(Array(summary.bellSchedules.enumerated()), id: \.offset) { _, schedule in
                Section {
                    ForEach(Array(schedule.periods.enumerated()), id: \.offset) { index, period in
                        LabeledContent {
                            Text(verbatim: model.formatter.timeRange(period.start, period.end)).monospacedDigit()
                        } label: {
                            Text(verbatim: (index + 1).formatted(.number.locale(model.formatter.locale)))
                        }
                    }
                } header: {
                    Text(verbatim: model.renderer.format(key: "share.preview.bellSchedule", arguments: [.text(schedule.name)]))
                }
            }
            // At accessibility sizes the pinned buttons would cover most of the screen: they scroll with the content.
            if typeSize.isAccessibilitySize {
                Section { actions.listRowInsets(EdgeInsets()).listRowBackground(Color.clear) }
            }
        }
        .safeAreaInset(edge: .bottom) { if !typeSize.isAccessibilitySize { actions.background(.bar) } }
        .alert(Text(verbatim: replaceText("share.preview.replace.title")), isPresented: $confirmingReplace) {
            Button(role: .destructive) { importShared(replacing: replaceTarget?.id) } label: {
                Text("share.preview.replace.confirm")
            }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text(verbatim: replaceMessage)
        }
        .alert(Text("share.import.error.title"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(LocalizedStringKey(problemKey)) }
        }
    }

    private var actions: some View {
        VStack(spacing: 10) {
            if let target = examsTarget {
                Button { addExams(to: target.id) } label: {
                    Text(verbatim: model.renderer.format(key: "import.calendar.single.addExams", arguments: [.text(target.name)]))
                        .frame(maxWidth: .infinity, minHeight: 44)
                        .onInkLabel()
                }
                .buttonStyle(.borderedProminent)
                .disabled(model.isReadOnly || isImporting || !canImport || examsAlreadyThere == examCount)
            } else {
                newAndReplace
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
    }

    @ViewBuilder private var newAndReplace: some View {
            Button { importShared(replacing: nil) } label: {
                Text("share.preview.add")
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .onInkLabel()
            }
            .buttonStyle(.borderedProminent)
            .disabled(!canAdd || model.isReadOnly || isImporting || !canImport)
            if let target = replaceTarget {
                Button(role: .destructive) { confirmingReplace = true } label: {
                    Text(verbatim: model.renderer.format(key: "share.preview.replace", arguments: [.text(target.name)]))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(model.isReadOnly || isImporting || !canImport)
            }
            if !canAdd, let target = replaceTarget {
                Text(verbatim: model.renderer.format(key: "share.preview.freeLimit", arguments: [.text(target.name)]))
                    .font(.footnote)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
    }

    // MARK: Import

    /// Exams without lessons into the active timetable: one mutation, nothing else changes (§4.1).
    private func addExams(to id: Timetable.ID) {
        guard !isImporting, canImport else { return }
        isImporting = true
        switch model.apply(.addCalendarExams(resolved.payload.exams, to: id)) {
        case .applied:
            onFinish(true)
            navigation?.selectedTab = .exams   // where the added exams are (after `onFinish`, which selects Timetable)
        case .rejected, .readOnly, .failed:
            problemKey = "share.preview.error.apply"
            isImporting = false
        }
    }

    private func importShared(replacing: Timetable.ID?) {
        guard !isImporting, canImport, examsTarget == nil else { return }   // B4: a second tap must not add a second copy
        isImporting = true
        if replacing != nil {
            // The automatic copy comes first; no copy → nothing is replaced (same rule as Settings › Backup).
            guard let current = model.database,
                  (try? BackupFolder.write(.make(from: current, createdAt: model.now), label: "pre-import",
                                           in: model.environment.backupDirectory)) != nil else {
                problemKey = "settings.backup.error.copyFailed"
                isImporting = false
                return
            }
        }
        let mutation = DatabaseMutation.importShared(resolved.payload, replacing: replacing, profile: profile,
                                                     startsFromScratch: model.database == nil)
        switch model.apply(mutation) {
        case .applied:
            onFinish(true)   // stays `isImporting`: the sheet is closing
        case .rejected, .readOnly, .failed:
            problemKey = "share.preview.error.apply"
            isImporting = false
        }
    }

    // MARK: Text

    private func count(_ key: String, _ value: Int) -> String {
        model.renderer.format(key: key, arguments: [.integer(Int64(value))])
    }

    /// The Replace message, plus a full sentence when the replaced timetable's recorded absences or grades go with it.
    private var replaceMessage: String {
        let message = replaceText("share.preview.replace.message")
        guard let id = replaceTarget?.id, let database = model.database else { return message }
        let impact = TimetableManagement.impact(of: id, in: database)
        return ([message]
            + (impact.absences == 0 ? [] : [count("share.preview.replace.absences", impact.absences)])
            + (impact.grades == 0 ? [] : [count("share.preview.replace.grades", impact.grades)])).joined(separator: "\n\n")
    }

    private func replaceText(_ key: String) -> String {
        model.renderer.format(key: key, arguments: [.text(replaceTarget?.name ?? "")])
    }
}
