// Settings › School Connection › MAIS (SCHOOL_SYNC_MAIS): one page, two independent things. A: the timetable without sign-in,
// where the university publishes it. B (Beta): grades and exam dates after sign-in, at every MAIS university with a known
// sign-in page. The page says plainly which university offers what; details are behind "How It Works". Field rule: a row with
// nothing to show is absent. Sign Out and Remove ask Keep or Delete (S22, S23) and work offline at once.
// HIG: pickers.md (navigation-link style for a long list of names), toggles.md, action-sheets.md, alerts.md.
import SwiftUI
import TimetableCore
import TimetableUI

struct MAISConnectionView: View {
    @Environment(AppModel.self) private var model
    @Environment(MAISSync.self) private var sync
    @State private var universityID: String
    @State private var sheet: Sheet?
    @State private var confirmingSignOut = false
    @State private var confirmingRemove = false
    @State private var problemKey: String?

    enum Sheet: String, Identifiable {
        case timetable, signIn, signInAgain
        var id: String { rawValue }
    }

    /// `chosen`: "Find your university" opens the page with that university picked.
    init(chosen: MAISUniversity? = nil) {
        _universityID = State(initialValue: chosen?.id ?? "")
    }

    /// The picked university, else the connected one, else none yet. The made-up one of the debug routes is found too.
    private var university: MAISUniversity? {
        let known = MAISUniversity.all + [sync.connection.timetable?.university, sync.connection.student?.university].compactMap(\.self)
        if let picked = known.first(where: { $0.id == universityID }) { return picked }
        return sync.connection.timetable?.university ?? sync.connection.student?.university
    }

    private var choices: [MAISUniversity] {
        var list = MAISUniversity.all.filter { $0.hasPublicTimetable || $0.student != nil }
        for connected in [sync.connection.timetable?.university, sync.connection.student?.university].compactMap(\.self)
        where !list.contains(connected) { list.append(connected) }
        return list.sorted { $0.name.compare($1.name, options: .caseInsensitive, locale: model.formatter.locale) == .orderedAscending }
    }

    /// The university picker is shown while one part is free; then the name is not repeated in the sections.
    private var showsPicker: Bool { sync.connection.timetable == nil || sync.connection.student == nil }
    private var showsUniversityRows: Bool { !showsPicker }

    var body: some View {
        Form {
            if showsPicker {
                Section {
                    Picker(selection: Binding(get: { university?.id ?? "" }, set: { universityID = $0 })) {
                        if university == nil { Text("mais.university.choose").tag("") }
                        ForEach(choices) { choice in
                            VStack(alignment: .leading, spacing: 2) {
                                Text(verbatim: choice.name)
                                Text(MAISOffer.key(choice)).font(.subheadline).foregroundStyle(.secondary)
                            }
                            .tag(choice.id)
                        }
                    } label: {
                        Text("mais.university")
                    }
                    .pickerStyle(.navigationLink)   // the chosen row shows the name and what it offers: no footer repeating it
                }
            }
            if let university { timetableSection(university) }
            if let university { studentSection(university) }
            if !sync.connection.isEmpty {
                Section {
                    Button { Task { problemKey = await sync.refresh(manual: true) } } label: {
                        LabeledContent {
                            if sync.isRefreshing { ProgressView() }
                        } label: {
                            Label { Text("calendarLink.settings.refresh") } icon: { Image(systemName: "arrow.clockwise") }
                        }
                    }
                    .disabled(sync.isRefreshing || model.isReadOnly)
                }
            }
            MAISHowItWorks()
        }
        .readableWidth()
        .refreshable { if !sync.connection.isEmpty { problemKey = await sync.refresh(manual: true) } }
        .navigationTitle(Text("mais.name"))
        .sheet(item: $sheet) { sheet in
            if let university = sheet == .timetable ? university : sync.connection.student?.university ?? university {
                switch sheet {
                case .timetable: MAISTimetableSheet(university: university) { self.sheet = nil }
                case .signIn: MAISStudentSheet(university: university, again: false) { self.sheet = nil }
                case .signInAgain: MAISStudentSheet(university: university, again: true) { self.sheet = nil }
                }
            }
        }
        .confirmationDialog(Text("mais.signOut.title"), isPresented: $confirmingSignOut, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.signOut(deleteData: false) } } label: { Text("mais.signOut.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.signOut(deleteData: true) } } label: { Text("mais.signOut.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("mais.signOut.message")
        }
        .confirmationDialog(Text("mais.remove.title"), isPresented: $confirmingRemove, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.removeTimetable(deleteLessons: false) } } label: { Text("calendarLink.remove.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.removeTimetable(deleteLessons: true) } } label: { Text("mais.remove.delete") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("mais.remove.message")
        }
        .alert(Text("mais.name"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(verbatim: model.renderer.string(forKey: problemKey)) }
        }
        .onAppear { sync.locateElsewhere() }
        .closesForDeepLink { sheet = nil }
    }

    // MARK: A

    @ViewBuilder private func timetableSection(_ university: MAISUniversity) -> some View {
        Section {
            if let part = sync.connection.timetable {
                problem(part.status)
                if showsUniversityRows {
                    LabeledContent { Text(verbatim: part.university.name) } label: { Text("mais.university") }
                }
                if !part.labels.isEmpty {
                    LabeledContent { Text(verbatim: part.labels.joined(separator: ", ")) } label: { Text("mais.timetable.choice") }
                }
                lastUpdate(part.status)
                Button(role: .destructive) { confirmingRemove = true } label: {
                    Label { Text("calendarLink.settings.remove") } icon: { Image(systemName: "minus.circle") }
                }
            } else if university.hasPublicTimetable {
                Button { sheet = .timetable } label: {
                    Label { Text("mais.timetable.connect") } icon: { Image(systemName: "calendar") }
                }
                .disabled(model.isReadOnly || model.database == nil)
            } else {
                Text("mais.error.noTimetable").foregroundStyle(.secondary)
            }
        } header: {
            Text("mais.timetable.title")
        }
    }

    // MARK: B

    @ViewBuilder private func studentSection(_ university: MAISUniversity) -> some View {
        Section {
            if let part = sync.connection.student {
                // First what needs the student, with its way out: below the switches nobody would see it.
                problem(part.status)
                if [.connectedElsewhere, .timetableDeleted].contains(part.status.problem), let there = sync.elsewhere,
                   let name = model.database?.timetables.first(where: { $0.id == there && !$0.isDeleted })?.name {
                    Button { Task { problemKey = await sync.keepSyncing(in: there) } } label: {
                        Label {
                            Text(verbatim: model.renderer.format(key: "mais.keepSyncing", arguments: [.text(name)]))
                        } icon: { Image(systemName: "arrow.triangle.2.circlepath") }
                    }
                }
                if part.status.problem == .sessionExpired || part.status.problem == .notYourData || !sync.hasSession {
                    Button { sheet = .signInAgain } label: {
                        Label { Text("edupage.signIn.button") } icon: { Image(systemName: "person.badge.key") }
                    }
                }
                LabeledContent { Text(verbatim: part.owner) } label: { Text("edupage.settings.account") }
                if showsUniversityRows, part.university != sync.connection.timetable?.university {
                    LabeledContent { Text(verbatim: part.university.name) } label: { Text("mais.university") }
                }
                if let into = model.database?.timetables.first(where: { $0.id == part.into && !$0.isDeleted }) {
                    LabeledContent { Text(verbatim: into.name) } label: { Text("mais.student.into") }
                }
                ForEach(MAISConnection.Part.allCases, id: \.self) { item in
                    Toggle(isOn: Binding(get: { part.parts.contains(item) }, set: { sync.setPart(item, on: $0) })) {
                        Text(LocalizedStringKey(item.l10nKey))
                    }
                }
                Toggle(isOn: Binding(get: { part.staySignedIn }, set: { problemKey = sync.setStaySignedIn($0) })) { Text("edupage.signIn.stay") }
                if part.previous?.subjects.isEmpty == false {
                    NavigationLink { MAISSubjectsSettings() } label: {
                        Label { Text("mais.subjects.title") } icon: { Image(systemName: "list.bullet") }
                    }
                }
                lastUpdate(part.status)
                ForEach(Array(sync.studentNotices.enumerated()), id: \.offset) { _, notice in
                    Label { Text(verbatim: model.renderer.string(notice)) } icon: { Image(AppSymbol.info) }
                }
                Button(role: .destructive) { confirmingSignOut = true } label: {
                    Label { Text("edupage.signOut.button") } icon: { Image(systemName: "person.crop.circle.badge.xmark") }
                }
            } else if university.student != nil {
                Button { sheet = .signIn } label: {
                    Label { Text("mais.signIn.button") } icon: { Image(systemName: "person.badge.key") }
                }
                .disabled(model.isReadOnly || model.database == nil)
            } else {
                Text("mais.error.notSupportedYet").foregroundStyle(.secondary)
            }
        } header: {
            EduPageBetaLabel("mais.student.title")
        } footer: {
            Text(sync.connection.student == nil ? "mais.readOnly" : "mais.student.into.footer")
        }
    }

    @ViewBuilder private func lastUpdate(_ status: MAISConnection.Status) -> some View {
        if let last = status.lastSuccess {
            LabeledContent { Text(verbatim: updated(last)) } label: { Text("calendarLink.settings.updated") }
        }
    }

    @ViewBuilder private func problem(_ status: MAISConnection.Status) -> some View {
        if let problem = status.problem {
            Label { Text(verbatim: model.renderer.string(forKey: problem.l10nKey)) } icon: {
                Image(AppSymbol.warning).foregroundStyle(Color.correction)
            }
        }
        if status.failures >= CalendarLinkPolicy.maxFailures {
            Label { Text("calendarLink.settings.paused") } icon: { Image(AppSymbol.info) }
        }
    }

    private func updated(_ date: Date) -> String {
        let day = model.formatter.contextualDate(model.calendarContext.localDate(of: date), today: model.today)
        return model.renderer.format(key: "calendarLink.settings.updatedAt", arguments: [.text(day), .text(model.formatter.time(date))])
    }
}

/// What a university offers, in one short line (the same words as "Find Your University").
enum MAISOffer {
    static func key(_ university: MAISUniversity) -> LocalizedStringKey {
        LocalizedStringKey(university.hasPublicTimetable ? (university.student != nil ? "mais.offer.both" : "mais.offer.timetable")
                                                         : "mais.offer.grades")
    }
}

/// The details nobody has to read: where the sign-in happens, read only, what is kept, not affiliated.
struct MAISHowItWorks: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Section {
            DisclosureGroup {
                ForEach(["mais.how.signIn", "mais.how.readOnly", "mais.how.kept", "mais.notAffiliated"], id: \.self) { key in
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

/// Settings › MAIS › Subjects: every school subject and where its grades go, changeable.
private struct MAISSubjectsSettings: View {
    @Environment(AppModel.self) private var model
    @Environment(MAISSync.self) private var sync
    @Environment(\.dismiss) private var dismiss
    @State private var choices: [String: MAISSubjectChoice] = [:]
    @State private var problemKey: String?

    var body: some View {
        Form {
            if let part = sync.connection.student, let previous = part.previous {
                MAISSubjectRows(school: previous.subjects + part.unmatched.filter { subject in
                    !previous.subjects.contains { $0.externalID == subject.externalID }
                }, unmatched: Set(part.unmatched.map(\.externalID)), own: ownSubjects(part), choices: $choices)
            }
        }
        .navigationTitle(Text("mais.subjects.title"))
        .onAppear { if let part = sync.connection.student { choices = MAISSubjectChoice.initial(matches: part.matches, skipped: part.skipped, scope: part.scope,
                                                                                                                    own: ownSubjects(part)) } }
        .mainAction("editor.common.save", isWorking: sync.isRefreshing) {
            Task {
                guard let scope = sync.connection.student?.scope else { return }
                problemKey = await sync.setSubjects(matches: MAISSubjectChoice.matches(choices, scope: scope), skipped: MAISSubjectChoice.skipped(choices))
                if problemKey == nil { dismiss() }   // saved: back to the MAIS page (L10)
            }
        }
        .alert(Text("mais.name"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(verbatim: model.renderer.string(forKey: problemKey)) }
        }
    }

    private func ownSubjects(_ part: MAISConnection.StudentPart) -> [Subject] {
        MAISSubjectChoice.ownSubjects(in: model.database, timetable: part.into, school: (part.previous?.subjects ?? []) + part.unmatched,
                                      scope: part.scope)
    }
}

/// Found in your timetable / not found: each school subject with a menu to pick one of the student's subjects, Add as New or Skip.
struct MAISSubjectRows: View {
    let school: [SchoolSubject]
    let unmatched: Set<String>
    let own: [Subject]
    @Binding var choices: [String: MAISSubjectChoice]

    var body: some View {
        let found = school.filter { !unmatched.contains($0.externalID) && choices[$0.externalID] != nil }
        let rest = school.filter { !found.contains($0) }
        if !found.isEmpty {
            Section { ForEach(found, id: \.externalID, content: row) } header: { Text("mais.subjects.found") } footer: { Text("mais.subjects.found.footer") }
        }
        if !rest.isEmpty {
            Section { ForEach(rest, id: \.externalID, content: row) } header: { Text("mais.subjects.question") }
        }
    }

    private func row(_ subject: SchoolSubject) -> some View {
        // A choice of a subject that is no longer there (deleted) shows as Add as New, never as a blank value.
        Picker(selection: Binding(get: { shown(choices[subject.externalID]) }, set: { choices[subject.externalID] = $0 })) {
            ForEach(own) { Text(verbatim: $0.name).tag(MAISSubjectChoice.mine($0.id)) }
            Text("mais.subjects.new").tag(MAISSubjectChoice.new)
            Text("mais.subjects.skip").tag(MAISSubjectChoice.skip)
        } label: {
            VStack(alignment: .leading, spacing: 2) {
                Text(verbatim: subject.name)
                if let code = subject.shortName ?? Self.code(subject.externalID) {
                    Text(verbatim: code).font(.footnote).foregroundStyle(.secondary)
                }
            }
        }
        .pickerStyle(.menu)
    }

    private func shown(_ choice: MAISSubjectChoice?) -> MAISSubjectChoice {
        if case .mine(let id)? = choice, !own.contains(where: { $0.id == id }) { return .new }
        return choice ?? .new
    }

    /// "code:KM/ALG1/24" → "KM/ALG1/24".
    static func code(_ external: String) -> String? {
        external.hasPrefix("code:") ? String(external.dropFirst(5)) : nil
    }
}
