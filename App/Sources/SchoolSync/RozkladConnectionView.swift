// Settings › School Connection › ПС-Розклад: university, group, hidden subgroups, last update, the status (holidays) or a problem
// and what to do, the rename question (never a silent switch), Refresh Now (and pull), Choose Group, Remove (Keep Lessons /
// Delete, as Bakaláři). No sign-in: the timetable is public. Field rule: a row with nothing to show is absent.
// HIG: action-sheets.md (Keep / Delete / Cancel), alerts.md. APIs: View.refreshable(action:),
//   View.confirmationDialog(_:isPresented:titleVisibility:actions:message:), LabeledContent(content:label:).
import SwiftUI
import TimetableCore
import TimetableUI

struct RozkladConnectionView: View {
    @Environment(AppModel.self) private var model
    @Environment(RozkladSync.self) private var sync
    @State private var choosingGroup = false
    @State private var connecting = false
    @State private var confirmingRemove = false
    @State private var problemKey: String?
    /// "Import a Photo or Calendar File" in the sheet: the photo import opens once the sheet is gone.
    @State private var photoAfterSheet = false
    @State private var importingPhoto = false

    var body: some View {
        Form {
            if let connection = sync.connection {
                Section {
                    rows(connection)
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("rozklad.settings.footer")
                        Text(verbatim: model.renderer.string(forKey: RozkladTimetable.notAffiliatedKey))
                    }
                }
                if connection.status.problem == .groupRenamed, let name = connection.renamedTo { renameQuestion(connection, name: name) }
                Section { actions }
            } else {
                ContentUnavailableView {
                    Label { Text("rozklad.name") } icon: { Image(systemName: "building.columns.circle") }
                } description: {
                    Text("rozklad.settings.empty.footer")
                } actions: {
                    Button { connecting = true } label: { Text("rozklad.settings.connect") }
                        .buttonStyle(.bordered)
                        .disabled(model.isReadOnly || model.database == nil)
                }
            }
        }
        .readableWidth()
        .refreshable { if sync.connection != nil { problemKey = await sync.refresh(manual: true) } }
        .navigationTitle(Text("rozklad.name"))
        .sheet(isPresented: $choosingGroup, onDismiss: openPhotoIfAsked) {
            if let connection = sync.connection {
                RozkladConnectView(start: .chooseGroup(connection)) { finish in
                    photoAfterSheet = finish == .photoInstead
                    choosingGroup = false
                }
            }
        }
        .sheet(isPresented: $connecting, onDismiss: openPhotoIfAsked) {
            RozkladConnectView { finish in
                photoAfterSheet = finish == .photoInstead
                connecting = false
            }
        }
        .sheet(isPresented: $importingPhoto) { PhotoImportView() }
        .confirmationDialog(Text("rozklad.remove.title"), isPresented: $confirmingRemove, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.remove(deleteLessons: false) } } label: { Text("calendarLink.remove.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.remove(deleteLessons: true) } } label: { Text("rozklad.remove.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("rozklad.remove.message")
        }
        .alert(Text("rozklad.name"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(verbatim: model.renderer.string(forKey: problemKey)) }
        }
        .closesForDeepLink { choosingGroup = false; connecting = false; importingPhoto = false }
    }

    private func openPhotoIfAsked() {
        if photoAfterSheet { photoAfterSheet = false; importingPhoto = true }
    }

    @ViewBuilder private func rows(_ connection: RozkladConnection) -> some View {
        LabeledContent { Text(verbatim: connection.university.host) } label: { Text("rozklad.settings.university") }
        LabeledContent { Text(verbatim: connection.selection.groupName) } label: { Text("rozklad.group.title") }
        let hidden = connection.selection.hiddenGroups.sorted()
        if !hidden.isEmpty {
            LabeledContent { Text(verbatim: model.formatter.list(hidden)).multilineTextAlignment(.trailing) } label: { Text("rozklad.subgroups.hidden") }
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
        } else if connection.noLessonsInPeriod {
            Label {
                Text(verbatim: model.renderer.string(forKey: RozkladTimetable.noLessonsInPeriodKey)).fixedSize(horizontal: false, vertical: true)
            } icon: {
                Image(AppSymbol.info)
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

    /// The server names the group differently now: the user says whether it is still theirs (nothing changed until then).
    @ViewBuilder private func renameQuestion(_ connection: RozkladConnection, name: String) -> some View {
        Section {
            Button { Task { problemKey = await sync.acceptRename() } } label: {
                Label {
                    Text(verbatim: model.renderer.format(key: "rozklad.rename.use", arguments: [.text(name)]))
                } icon: { Image(systemName: "checkmark.circle") }
            }
            .disabled(sync.isRefreshing || model.isReadOnly)
            Button { choosingGroup = true } label: {
                Label { Text("rozklad.rename.other") } icon: { Image(systemName: "list.bullet") }
            }
        } header: {
            Text("rozklad.rename.title")
        } footer: {
            Text(verbatim: model.renderer.format(key: "rozklad.rename.footer", arguments: [.text(connection.selection.groupName), .text(name)]))
        }
    }

    @ViewBuilder private var actions: some View {
        Button { choosingGroup = true } label: {
            Label { Text("rozklad.settings.chooseGroup") } icon: { Image(systemName: "person.3") }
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
