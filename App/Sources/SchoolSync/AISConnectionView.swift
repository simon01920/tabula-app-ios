// Settings › School Connection › AIS (SCHOOL_SYNC_AIS, Beta): the university (never the product), then one sign-in for the
// timetable and, at AiS2 universities, grades and exam dates. Problems come first with their way out (Sign In, Connect the New
// Study, the odd-week question, the Report, Keep Syncing There); details are behind "How It Works". Field rule: a row with
// nothing to show is absent. Sign Out asks Keep or Delete (S22, S23) and works offline at once.
// HIG: pickers.md (navigation-link style for a long list of names), toggles.md, action-sheets.md, alerts.md.
import SwiftUI
import TimetableCore
import TimetableUI

struct AISConnectionView: View {
    @Environment(AppModel.self) private var model
    @Environment(AISSync.self) private var sync
    @State private var universityID: String
    @State private var sheet: Sheet?
    @State private var confirmingSignOut = false
    @State private var problemKey: String?

    enum Sheet: Identifiable {
        case connect, signInAgain, weeks, report(String)
        var id: String {
            switch self {
            case .connect: "connect"
            case .signInAgain: "again"
            case .weeks: "weeks"
            case .report(let text): "report|" + text
            }
        }
    }

    /// `chosen`: "Find your university" opens the page with that university picked.
    init(chosen: AISUniversity? = nil) {
        _universityID = State(initialValue: chosen?.id ?? "")
    }

    private var connected: AISUniversity? { sync.connection?.university }

    /// The connected university, else the picked one (the made-up ones of the debug routes too).
    private var university: AISUniversity? { connected ?? AISUniversity.known(universityID) }

    private var choices: [AISUniversity] {
        var list = AISUniversity.all
        if let university, !list.contains(university) { list.append(university) }
        return list.sorted { $0.name.compare($1.name, options: .caseInsensitive, locale: model.formatter.locale) == .orderedAscending }
    }

    var body: some View {
        Form {
            if let connection = sync.connection, let university = connected {
                connectedSections(connection, university)
            } else {
                Section {
                    Picker(selection: Binding(get: { university?.id ?? "" }, set: { universityID = $0 })) {
                        if university == nil { Text("mais.university.choose").tag("") }
                        ForEach(choices) { choice in
                            VStack(alignment: .leading, spacing: 2) {
                                Text(verbatim: choice.name)
                                Text(Self.offer(choice)).font(.subheadline).foregroundStyle(.secondary)
                            }
                            .tag(choice.id)
                        }
                    } label: {
                        Text("mais.university")
                    }
                    .pickerStyle(.navigationLink)
                }
                if let university {
                    Section {
                        if !university.isConfirmed {
                            Label { Text("ais.unconfirmed") } icon: { Image(AppSymbol.warning).foregroundStyle(Color.correction) }
                        }
                        Button { sheet = .connect } label: {
                            Label { Text("ais.signIn.button") } icon: { Image(systemName: "person.badge.key") }
                        }
                        .disabled(model.isReadOnly || model.database == nil)
                    } header: {
                        EduPageBetaLabel("ais.title")
                    } footer: {
                        Text(university.product == .uis ? "ais.uis.later" : "mais.readOnly")
                    }
                }
            }
            AISHowItWorks()
        }
        .readableWidth()
        .refreshable { if sync.connection != nil { problemKey = await sync.refresh(manual: true) } }
        .navigationTitle(Text("ais.name"))
        .sheet(item: $sheet) { item in
            switch item {
            case .connect:
                if let university { AISConnectSheet(university: university, again: false) { sheet = nil } }
            case .signInAgain:
                if let connected { AISConnectSheet(university: connected, again: true) { sheet = nil } }
            case .weeks:
                NavigationStack {
                    Form {
                        AISWeeksQuestion(today: model.today) { weeks in
                            sheet = nil
                            Task { problemKey = await sync.answerWeeks(weeks) }
                        }
                    }
                    .navigationTitle(Text("ais.weeks.title"))
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar { ToolbarItem(placement: .cancellationAction) { Button { sheet = nil } label: { Text("editor.common.cancel") } } }
                }
            case .report(let text):
                AISReportSheet(text: text)
            }
        }
        .confirmationDialog(Text("ais.signOut.title"), isPresented: $confirmingSignOut, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.signOut(deleteData: false) } } label: { Text("ais.signOut.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.signOut(deleteData: true) } } label: { Text("ais.signOut.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("ais.signOut.message")
        }
        .alert(Text("ais.name"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(verbatim: model.renderer.string(forKey: problemKey)) }
        }
        .onAppear { sync.locateElsewhere() }
        .closesForDeepLink { sheet = nil }
    }

    @ViewBuilder private func connectedSections(_ connection: AISConnection, _ university: AISUniversity) -> some View {
        let status = connection.status
        if let problem = status.problem {
            // First what needs the student, with its way out.
            Section {
                Label { Text(verbatim: model.renderer.string(forKey: problem.l10nKey)) } icon: {
                    Image(AppSymbol.warning).foregroundStyle(Color.correction)
                }
                wayOut(problem, connection, university)
            }
        } else if !sync.hasSession {
            Section {
                Button { sheet = .signInAgain } label: {
                    Label { Text("edupage.signIn.button") } icon: { Image(systemName: "person.badge.key") }
                }
            } footer: {
                Text("ais.signIn.needed")
            }
        }
        if status.failures >= CalendarLinkPolicy.maxFailures {
            Section { Label { Text("calendarLink.settings.paused") } icon: { Image(AppSymbol.info) } }
        }
        Section {
            LabeledContent { Text(verbatim: university.name) } label: { Text("mais.university") }
            LabeledContent {
                Text(verbatim: [connection.studyName, AISConnection.masked(connection.person)].compactMap(\.self).joined(separator: " · "))
            } label: {
                Text("edupage.settings.account")
            }
            if let into = connection.student.flatMap({ part in model.database?.timetables.first { $0.id == part.into && !$0.isDeleted } }),
               into.id != connection.timetableID(university) {
                LabeledContent { Text(verbatim: into.name) } label: { Text("mais.student.into") }
            }
            ForEach(AISPart.offered(by: university.product).filter { $0 == .timetable ? connection.timetable != nil : connection.student != nil },
                    id: \.self) { part in
                Toggle(isOn: Binding(get: { connection.parts.contains(part) }, set: { sync.setPart(part, on: $0) })) {
                    Text(LocalizedStringKey(part.l10nKey))
                }
            }
            Toggle(isOn: Binding(get: { connection.staySignedIn }, set: { problemKey = sync.setStaySignedIn($0) })) { Text("edupage.signIn.stay") }
            if connection.student?.previous?.subjects.isEmpty == false {
                NavigationLink { AISSubjectsSettings() } label: {
                    Label { Text("mais.subjects.title") } icon: { Image(systemName: "list.bullet") }
                }
            }
            if let last = status.lastSuccess {
                LabeledContent { Text(verbatim: updated(last)) } label: { Text("calendarLink.settings.updated") }
            }
        } header: {
            EduPageBetaLabel("ais.title")
        } footer: {
            Text(university.product == .uis ? "ais.uis.later" : "mais.readOnly")
        }
        Section {
            Button { Task { problemKey = await sync.refresh(manual: true) } } label: {
                LabeledContent {
                    if sync.isRefreshing { ProgressView() }
                } label: {
                    Label { Text("calendarLink.settings.refresh") } icon: { Image(systemName: "arrow.clockwise") }
                }
            }
            .disabled(sync.isRefreshing || model.isReadOnly)
            Button(role: .destructive) { confirmingSignOut = true } label: {
                Label { Text("edupage.signOut.button") } icon: { Image(systemName: "person.crop.circle.badge.xmark") }
            }
        }
    }

    /// The one action that fixes `problem`, right under it.
    @ViewBuilder private func wayOut(_ problem: AISProblem, _ connection: AISConnection, _ university: AISUniversity) -> some View {
        switch problem {
        case .sessionExpired:
            Button { sheet = .signInAgain } label: { Label { Text("edupage.signIn.button") } icon: { Image(systemName: "person.badge.key") } }
        case .wrongPerson:
            Button { sheet = .connect } label: { Label { Text("ais.newStudy") } icon: { Image(systemName: "plus.circle") } }
        case .weekParityNeeded:
            Button { sheet = .weeks } label: { Label { Text("ais.weeks.answer") } icon: { Image(systemName: "calendar") } }
        case .unexpectedAnswer:
            Button { sheet = .report(AISReport.text(university, fields: connection.reportFields)) } label: {
                Label { Text("ais.report.button") } icon: { Image(systemName: "square.and.arrow.up") }
            }
        case .connectedElsewhere, .timetableDeleted:
            if let there = sync.elsewhere, let name = model.database?.timetables.first(where: { $0.id == there && !$0.isDeleted })?.name {
                Button { Task { problemKey = await sync.keepSyncing(in: there) } } label: {
                    Label { Text(verbatim: model.renderer.format(key: "mais.keepSyncing", arguments: [.text(name)])) } icon: {
                        Image(systemName: "arrow.triangle.2.circlepath")
                    }
                }
            }
        default:
            EmptyView()
        }
    }

    private func updated(_ date: Date) -> String {
        let day = model.formatter.contextualDate(model.calendarContext.localDate(of: date), today: model.today)
        return model.renderer.format(key: "calendarLink.settings.updatedAt", arguments: [.text(day), .text(model.formatter.time(date))])
    }

    /// What a university offers, in one short line (the same words as "Find Your University").
    static func offer(_ university: AISUniversity) -> LocalizedStringKey {
        LocalizedStringKey(university.product == .uis ? "ais.offer.uis" : "ais.offer.ais2")
    }
}

/// The details nobody has to read.
struct AISHowItWorks: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Section {
            DisclosureGroup {
                ForEach(["ais.how.signIn", "ais.how.readOnly", "ais.how.beta", "ais.how.kept", "ais.notAffiliated"], id: \.self) { key in
                    Text(verbatim: app.renderer.string(forKey: key))
                        .font(.footnote)
                        .foregroundStyle(Color.pencil)
                        .fixedSize(horizontal: false, vertical: true)
                }
            } label: {
                Label { Text("edupage.school.howItWorks") } icon: { Image(AppSymbol.info) }
            }
        }
    }
}

/// Settings › AIS › Subjects: every school subject and where its grades go, changeable.
private struct AISSubjectsSettings: View {
    @Environment(AppModel.self) private var model
    @Environment(AISSync.self) private var sync
    @Environment(\.dismiss) private var dismiss
    @State private var choices: [String: MAISSubjectChoice] = [:]
    @State private var problemKey: String?

    var body: some View {
        Form {
            if let part = sync.connection?.student, let previous = part.previous {
                MAISSubjectRows(school: previous.subjects + part.unmatched.filter { subject in
                    !previous.subjects.contains { $0.externalID == subject.externalID }
                }, unmatched: Set(part.unmatched.map(\.externalID)),
                   own: MAISSubjectChoice.ownSubjects(in: model.database, timetable: part.into, school: previous.subjects + part.unmatched,
                                                      scope: previous.scope, source: previous.source),
                   choices: $choices)
            }
        }
        .navigationTitle(Text("mais.subjects.title"))
        .onAppear {
            if let part = sync.connection?.student, let previous = part.previous {
                choices = MAISSubjectChoice.initial(matches: part.matches, skipped: part.skipped, scope: previous.scope, source: previous.source)
            }
        }
        .mainAction("editor.common.save", isWorking: sync.isRefreshing) {
            Task {
                guard let previous = sync.connection?.student?.previous else { return }
                problemKey = await sync.setSubjects(matches: MAISSubjectChoice.matches(choices, scope: previous.scope, source: previous.source),
                                                    skipped: MAISSubjectChoice.skipped(choices))
                if problemKey == nil { dismiss() }
            }
        }
        .alert(Text("ais.name"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(verbatim: model.renderer.string(forKey: problemKey)) }
        }
    }
}
