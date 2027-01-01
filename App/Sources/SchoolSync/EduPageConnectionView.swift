// Settings › School Connection › EduPage (SCHOOL_SYNC §6.5): school, class, groups, account, last update, what is synced, Refresh
// Now (and pull), Sign In / Sign Out, Change Class, Choose Groups, Remove. Field rule: a row with nothing to show is absent.
// Sign Out and Remove ask Keep or Delete (S22, S23) and work offline at once.
// HIG: toggles.md, action-sheets.md (Keep / Delete / Cancel), alerts.md. APIs: View.refreshable(action:),
//   View.confirmationDialog(_:isPresented:titleVisibility:actions:message:), LabeledContent(content:label:).
import SwiftUI
import TimetableCore
import TimetableUI

struct EduPageConnectionView: View {
    @Environment(AppModel.self) private var model
    @Environment(EduPageSync.self) private var sync
    @State private var sheet: Sheet?
    @State private var confirmingSignOut = false
    @State private var confirmingRemove = false
    @State private var problemKey: String?

    enum Sheet: String, Identifiable {
        case signIn, changeClass, groups
        var id: String { rawValue }
    }

    var body: some View {
        Form {
            if let connection = sync.connection {
                Section {
                    rows(connection)
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("edupage.settings.footer")
                        Text("edupage.notAffiliated")
                    }
                }
                Section {
                    EduPagePartToggles(parts: Binding(get: { connection.parts }, set: { parts in
                        for part in EduPageFlow.Part.allCases where parts.contains(part) != connection.parts.contains(part) {
                            sync.setPart(part, on: parts.contains(part))
                        }
                    }), signedIn: connection.account != nil, isParent: EduPageConnecting.isParent(connection.account))
                } header: {
                    Text("edupage.settings.synced")
                } footer: {
                    Text(connection.account == nil ? "edupage.settings.synced.footer" : "edupage.settings.synced.footer.signedIn")
                }
                Section { actions(connection) }
            } else {
                ContentUnavailableView { Label { Text("edupage.name") } icon: { Image(systemName: "graduationcap") } }
            }
        }
        .readableWidth()
        .refreshable { if sync.connection != nil { problemKey = await sync.refresh(manual: true) } }
        .navigationTitle(Text("edupage.name"))
        .sheet(item: $sheet) { sheet in
            if let connection = sync.connection {
                EduPageConnectView(start: start(sheet, connection)) { _ in self.sheet = nil }
            }
        }
        .confirmationDialog(Text("edupage.signOut.title"), isPresented: $confirmingSignOut, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.signOut(deleteData: false) } } label: { Text("edupage.signOut.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.signOut(deleteData: true) } } label: { Text("edupage.signOut.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("edupage.signOut.message")
        }
        .confirmationDialog(Text("edupage.remove.title"), isPresented: $confirmingRemove, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.remove(deleteLessons: false) } } label: { Text("calendarLink.remove.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.remove(deleteLessons: true) } } label: { Text("edupage.remove.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("edupage.remove.message")
        }
        .alert(Text("edupage.error.title"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(LocalizedStringKey(problemKey)) }
        }
        .closesForDeepLink { sheet = nil }
    }

    @ViewBuilder private func rows(_ connection: EduPageConnection) -> some View {
        LabeledContent { Text(verbatim: connection.school.host) } label: { Text("edupage.settings.school") }
        LabeledContent { Text(verbatim: connection.selection.className) } label: { Text("edupage.class.title") }
        let groups = connection.selection.groups.values.sorted()
        if !groups.isEmpty {
            LabeledContent { Text(verbatim: groups.joined(separator: ", ")) } label: { Text("edupage.groups.title") }
        }
        if let account = connection.account {
            LabeledContent {
                Text(verbatim: [account.firstName, account.lastName].filter { !$0.isEmpty }.joined(separator: " "))
            } label: {
                EduPageBetaLabel("edupage.settings.account")
            }
        }
        if let last = connection.lastSuccess {
            LabeledContent { Text(verbatim: updated(last)) } label: { Text("calendarLink.settings.updated") }
        }
        if let problem = connection.problem {
            Label { Text(LocalizedStringKey(problem.l10nKey)) } icon: { Image(AppSymbol.warning).foregroundStyle(Color.correction) }
        }
        if connection.failures >= CalendarLinkPolicy.maxFailures {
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

    @ViewBuilder private func actions(_ connection: EduPageConnection) -> some View {
        let needsSignIn = connection.account == nil
            || connection.problem.map { [.sessionExpired, .passwordRefused, .schoolPrivate, .signInForParts].contains($0) } == true
        if needsSignIn {
            Button { sheet = .signIn } label: {
                Label { EduPageBetaLabel("edupage.signIn.button") } icon: { Image(systemName: "person.badge.key") }
            }
        }
        if connection.account != nil {
            // L2: turning it off deletes the saved name and password at once; turning it on needs the password: Sign In.
            Toggle(isOn: Binding(get: { connection.staySignedIn }, set: { on in
                if on { sheet = .signIn } else { sync.stopStayingSignedIn() }
            })) {
                Text("edupage.signIn.stay")
            }
            Button { confirmingSignOut = true } label: {
                Label { Text("edupage.signOut.button") } icon: { Image(systemName: "person.crop.circle.badge.xmark") }
            }
        }
        Button { sheet = .groups } label: {
            Label { Text("edupage.settings.groups") } icon: { Image(systemName: "person.3") }
        }
        Button { sheet = .changeClass } label: {
            Label { Text("edupage.settings.changeClass") } icon: { Image(systemName: "arrow.left.arrow.right") }
        }
        Button(role: .destructive) { confirmingRemove = true } label: {
            Label { Text("calendarLink.settings.remove") } icon: { Image(systemName: "minus.circle") }
        }
    }

    private func start(_ sheet: Sheet, _ connection: EduPageConnection) -> EduPageConnectModel.Start {
        switch sheet {
        case .signIn: .signIn(connection)
        case .changeClass: .changeClass(connection, session: sync.session)
        case .groups: .groups(connection, session: sync.session)
        }
    }

    private func updated(_ date: Date) -> String {
        let day = model.formatter.contextualDate(model.calendarContext.localDate(of: date), today: model.today)
        return model.renderer.format(key: "calendarLink.settings.updatedAt", arguments: [.text(day), .text(model.formatter.time(date))])
    }
}
