// Settings › School Connection › Bakaláři: school, class, groups, last update, a problem and what to do, Refresh Now (and pull),
// Choose Groups, Change Class, Remove (Keep Lessons / Delete, as EduPage). No sign-in: the timetable is public.
// Field rule: a row with nothing to show is absent.
// HIG: action-sheets.md (Keep / Delete / Cancel), alerts.md. APIs: View.refreshable(action:),
//   View.confirmationDialog(_:isPresented:titleVisibility:actions:message:), LabeledContent(content:label:).
import SwiftUI
import TimetableCore
import TimetableUI

struct BakalariConnectionView: View {
    @Environment(AppModel.self) private var model
    @Environment(BakalariSync.self) private var sync
    @State private var sheet: Sheet?
    /// The class chosen in "Which class are you in now?".
    @State private var answer: BakalariPage.SchoolClass?
    @State private var connecting = false
    @State private var confirmingRemove = false
    @State private var problemKey: String?

    enum Sheet: String, Identifiable {
        case changeClass, groups
        var id: String { rawValue }
    }

    var body: some View {
        Form {
            if let connection = sync.connection {
                Section {
                    rows(connection)
                } footer: {
                    VStack(alignment: .leading, spacing: 6) {
                        Text("bakalari.settings.footer")
                        Text("bakalari.notAffiliated")
                    }
                }
                if connection.status.problem == .classChanged { classQuestion(connection) }
                Section { actions(connection) }
            } else {
                ContentUnavailableView {
                    Label { Text("bakalari.name") } icon: { Image(systemName: "graduationcap.circle") }
                } description: {
                    Text("bakalari.settings.empty.footer")
                } actions: {
                    Button { connecting = true } label: { Text("bakalari.settings.connect") }
                        .buttonStyle(.bordered)
                        .disabled(model.isReadOnly || model.database == nil)
                }
            }
        }
        .readableWidth()
        .refreshable { if sync.connection != nil { problemKey = await sync.refresh(manual: true) } }
        .navigationTitle(Text("bakalari.name"))
        .sheet(item: $sheet) { sheet in
            if let connection = sync.connection {
                BakalariConnectView(start: sheet == .groups ? .groups(connection) : .changeClass(connection)) { _ in self.sheet = nil }
            }
        }
        .sheet(item: Binding(get: { answer.map { Answer(schoolClass: $0) } }, set: { answer = $0?.schoolClass })) { chosen in
            if let connection = sync.connection {
                BakalariConnectView(start: .answer(connection, classID: chosen.schoolClass.id)) { _ in answer = nil }
            }
        }
        .sheet(isPresented: $connecting) { BakalariConnectView { _ in connecting = false } }
        .confirmationDialog(Text("bakalari.remove.title"), isPresented: $confirmingRemove, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.remove(deleteLessons: false) } } label: { Text("calendarLink.remove.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.remove(deleteLessons: true) } } label: { Text("bakalari.remove.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("bakalari.remove.message")
        }
        .alert(Text("bakalari.name"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(verbatim: model.renderer.string(forKey: problemKey)) }
        }
        .closesForDeepLink { sheet = nil; connecting = false; answer = nil }
    }

    @ViewBuilder private func rows(_ connection: BakalariConnection) -> some View {
        LabeledContent { Text(verbatim: connection.schoolName) } label: { Text("edupage.settings.school") }
        LabeledContent { Text(verbatim: connection.selection.className) } label: { Text("edupage.class.title") }
        let groups = connection.selection.groups.values.sorted()
        if !groups.isEmpty {
            LabeledContent { Text(verbatim: model.formatter.list(groups)) } label: { Text("edupage.groups.title") }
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

    /// The class under the stored ID changed, or its ID is gone: the user says which class is theirs (nothing changed until then).
    @ViewBuilder private func classQuestion(_ connection: BakalariConnection) -> some View {
        Section {
            ForEach(connection.classSuggestions ?? [], id: \.self) { schoolClass in
                Button { answer = schoolClass } label: {
                    Label { Text(verbatim: schoolClass.name) } icon: { Image(systemName: "person.2") }
                }
            }
            Button { sheet = .changeClass } label: {
                Label { Text("bakalari.classQuestion.other") } icon: { Image(systemName: "list.bullet") }
            }
        } header: {
            Text("bakalari.classQuestion.title")
        } footer: {
            Text("bakalari.classQuestion.footer")
        }
    }

    private struct Answer: Identifiable {
        let schoolClass: BakalariPage.SchoolClass
        var id: String { schoolClass.id }
    }

    @ViewBuilder private func actions(_ connection: BakalariConnection) -> some View {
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

    private func updated(_ date: Date) -> String {
        let day = model.formatter.contextualDate(model.calendarContext.localDate(of: date), today: model.today)
        return model.renderer.format(key: "calendarLink.settings.updatedAt", arguments: [.text(day), .text(model.formatter.time(date))])
    }
}
