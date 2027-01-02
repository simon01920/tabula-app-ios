// Settings › School Connection › Optivum: the plan's address, class, groups per subject, the plan's "valid from", last update,
// a new plan version, a problem or a question (class not found, groups changed: nothing changed until the user answers), Refresh
// Now (and pull), Choose Groups, Change Class, Remove (Keep Lessons / Delete, as Bakaláři). No sign-in: the plan is public.
// Field rule: a row with nothing to show is absent.
// HIG: action-sheets.md (Keep / Delete / Cancel), alerts.md. APIs: View.refreshable(action:),
//   View.confirmationDialog(_:isPresented:titleVisibility:actions:message:), LabeledContent(content:label:).
import SwiftUI
import TimetableCore
import TimetableUI

struct OptivumConnectionView: View {
    @Environment(AppModel.self) private var model
    @Environment(OptivumSync.self) private var sync
    @State private var sheet: Sheet?
    @State private var confirmingRemove = false
    @State private var problemKey: String?
    /// What the sheet asked for when it closed: the photo import or the EduPage sheet opens once it is gone.
    @State private var after: EduPageFinish?
    @State private var importingPhoto = false
    /// The EduPage school the Optivum sheet found: its sheet opens with it filled in.
    @State private var eduPageSchool: String?

    enum Sheet: String, Identifiable {
        case connect, changeClass, groups
        var id: String { rawValue }
    }

    var body: some View {
        Form {
            if let connection = sync.connection {
                Section {
                    rows(connection)
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("optivum.settings.footer")
                        Text(verbatim: model.renderer.string(forKey: OptivumNotice.notAffiliated.l10nKey))
                    }
                }
                if let problem = connection.status.problem, problem.isQuestion { question(problem) }
                Section { actions }
            } else {
                ContentUnavailableView {
                    Label { Text("optivum.name") } icon: { Image(systemName: "tablecells") }
                } description: {
                    Text("optivum.settings.empty.footer")
                } actions: {
                    Button { sheet = .connect } label: { Text("optivum.settings.connect") }
                        .buttonStyle(.bordered)
                        .disabled(model.isReadOnly || model.database == nil)
                }
            }
        }
        .readableWidth()
        .refreshable { if sync.connection != nil { problemKey = await sync.refresh(manual: true) } }
        .navigationTitle(Text("optivum.name"))
        .sheet(item: $sheet, onDismiss: openAfterSheet) { sheet in
            let start: OptivumConnectModel.Start? = switch sheet {
            case .connect: .new
            case .changeClass: sync.connection.map(OptivumConnectModel.Start.changeClass)
            case .groups: sync.connection.map(OptivumConnectModel.Start.groups)
            }
            if let start {
                OptivumConnectView(start: start) { finish in
                    after = finish
                    self.sheet = nil
                }
            }
        }
        .sheet(isPresented: $importingPhoto) { PhotoImportView() }
        .sheet(isPresented: Binding(get: { eduPageSchool != nil }, set: { if !$0 { eduPageSchool = nil } })) {
            EduPageConnectView(start: .school(eduPageSchool ?? "")) { _ in eduPageSchool = nil }
        }
        .confirmationDialog(Text("optivum.remove.title"), isPresented: $confirmingRemove, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.remove(deleteLessons: false) } } label: { Text("calendarLink.remove.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.remove(deleteLessons: true) } } label: { Text("optivum.remove.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("optivum.remove.message")
        }
        .alert(Text("optivum.name"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(verbatim: model.renderer.string(forKey: problemKey)) }
        }
        .closesForDeepLink { sheet = nil; importingPhoto = false; eduPageSchool = nil }
    }

    private func openAfterSheet() {
        switch after {
        case .photoInstead: importingPhoto = true
        case .eduPageInstead(let host): eduPageSchool = host
        default: break
        }
        after = nil
    }

    @ViewBuilder private func rows(_ connection: OptivumConnection) -> some View {
        LabeledContent { Text(verbatim: connection.school.host) } label: { Text("edupage.settings.school") }
        LabeledContent { Text(verbatim: connection.selection.className) } label: { Text("edupage.class.title") }
        // Per divided subject the group chosen; a subject answered "none" is absent.
        ForEach(connection.selection.groups.filter { !$0.value.isEmpty }.sorted { BakalariFinder.byName($0.key, $1.key) }, id: \.key) { subject, group in
            LabeledContent { Text(verbatim: group) } label: { Text(verbatim: subject) }
        }
        ForEach(OptivumPlanDates.lines(connection.plan, app: model), id: \.self) { line in
            Label { Text(verbatim: line).fixedSize(horizontal: false, vertical: true) } icon: { Image(AppSymbol.time) }
        }
        if connection.isNewPlan {
            Label { Text("optivum.settings.newPlan").fixedSize(horizontal: false, vertical: true) } icon: { Image(AppSymbol.changed) }
        }
        if let last = connection.status.lastSuccess {
            LabeledContent { Text(verbatim: updated(last)) } label: { Text("calendarLink.settings.updated") }
        }
        if let problem = connection.status.problem {
            Label {
                Text(verbatim: model.renderer.string(forKey: problem.l10nKey)).fixedSize(horizontal: false, vertical: true)
            } icon: {
                Image(AppSymbol.warning).foregroundStyle(Color.correction)
            }
        }
        if connection.status.failures >= CalendarLinkPolicy.maxFailures {
            Label { Text("calendarLink.settings.paused") } icon: { Image(AppSymbol.info) }
        }
        Button { Task { problemKey = await sync.refresh(manual: true) } } label: {
            LabeledContent {
                if sync.isRefreshing { ProgressView() }
            } label: {
                Label { Text("calendarLink.settings.refresh") } icon: { Image(systemName: "arrow.clockwise") }
            }
        }
        .disabled(sync.isRefreshing || model.isReadOnly)
    }

    /// The class is not in the list under its name (or twice), or the groups changed: the user answers (nothing changed until then).
    @ViewBuilder private func question(_ problem: OptivumConnection.Problem) -> some View {
        Section {
            if problem == .groupsChanged {
                Button { sheet = .groups } label: {
                    Label { Text("edupage.settings.groups") } icon: { Image(systemName: "person.3") }
                }
            }
            Button { sheet = .changeClass } label: {
                Label { Text("bakalari.classQuestion.other") } icon: { Image(systemName: "list.bullet") }
            }
        } header: {
            if problem == .groupsChanged { Text("optivum.groupsQuestion.title") } else { Text("bakalari.classQuestion.title") }
        } footer: {
            Text("optivum.question.footer")
        }
        .disabled(model.isReadOnly)
    }

    @ViewBuilder private var actions: some View {
        Button { sheet = .groups } label: {
            Label { Text("edupage.settings.groups") } icon: { Image(systemName: "person.3") }
        }
        .disabled(model.isReadOnly)
        Button { sheet = .changeClass } label: {
            Label { Text("edupage.settings.changeClass") } icon: { Image(systemName: "arrow.left.arrow.right") }
        }
        .disabled(model.isReadOnly)
        Button(role: .destructive) { confirmingRemove = true } label: {
            Label { Text("calendarLink.settings.remove") } icon: { Image(systemName: "minus.circle") }
        }
    }

    private func updated(_ date: Date) -> String {
        let day = model.formatter.contextualDate(model.calendarContext.localDate(of: date), today: model.today)
        return model.renderer.format(key: "calendarLink.settings.updatedAt", arguments: [.text(day), .text(model.formatter.time(date))])
    }
}
