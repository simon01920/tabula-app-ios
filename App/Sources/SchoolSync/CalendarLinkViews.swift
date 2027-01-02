// Screens of calendar links that refresh by themselves (docs/specs/CALENDAR_LINKS.md §2, §3, §5, §7): the Keep Up to Date switch,
// the connection preview, "Find your university", Settings › School Connection and the question about a much smaller answer.
// Standard Form controls only (Liquid Glass comes from the system). Field rule: a row with nothing to show is absent. The link is
// never shown, only its host.
// HIG: toggles.md (a switch for a lasting state), searching.md, alerts.md (Apply Anyway names the action), action-sheets.md
// (Remove: Keep / Delete / Cancel), privacy.md (say where the link is kept).
// APIs: Toggle(isOn:label:), Picker(selection:content:label:), View.searchable(text:prompt:), ContentUnavailableView.search(text:),
//   View.refreshable(action:), View.confirmationDialog(_:isPresented:titleVisibility:actions:message:), Link(destination:label:),
//   Locale.localizedString(forRegionCode:), View.task(id:priority:_:), View.onChange(of:initial:_:) (iOS 17),
//   UIAlertController(title:message:preferredStyle:), UIViewController.present(_:animated:completion:), presentedViewController,
//   UIWindowScene.keyWindow (iOS 15), View.accessibilityLabel(_:).
import SwiftUI
import TimetableCore
import TimetableUI
import UIKit

// MARK: - Keep Up to Date

/// The switch next to the one-time import (off by default).
struct CalendarLinkKeepSection: View {
    @Binding var isOn: Bool

    var body: some View {
        Section {
            Toggle(isOn: $isOn) { Text("calendarLink.keep.toggle") }
        } footer: {
            Text("calendarLink.keep.footer")
        }
    }
}

// MARK: - Connection preview

/// "Keep Up to Date" is on: group, what arrives, then Add as New or Replace with `applySchoolSync`.
struct CalendarLinkConnectView: View {
    let link: CalendarImport.Link
    let name: String
    @Binding var keepUpToDate: Bool
    let onFinish: (Bool) -> Void

    @Environment(AppModel.self) private var model
    @Environment(CalendarLinkSync.self) private var sync
    /// The link's hash (`CalendarLinkConnection.scope(for:)`): the same link on a reinstall or a second phone finds its timetable.
    private var scope: String { CalendarLinkConnection.scope(for: link.url) ?? "" }
    @State private var group: String?
    @State private var result: ICSSchoolCalendarResult?
    @State private var readFailed = false
    @State private var confirmingReplace = false
    @State private var problemKey: String?
    @State private var isConnecting = false

    private var replaceTarget: Timetable? { model.activeTimetable }

    private var canAdd: Bool {
        guard let database = model.database else { return false }
        return TimetableManagement.canAdd(to: database, limit: model.entitlements.limit(.maxTimetables))
    }

    private var snapshot: SchoolSnapshot? { result.flatMap { $0.isEmpty ? nil : $0.snapshot } }

    var body: some View {
        Form {
            CalendarLinkKeepSection(isOn: $keepUpToDate)
            if !link.calendar.groups.isEmpty {
                Section {
                    Picker(selection: $group) {
                        Text("calendarLink.connect.allGroups").tag(String?.none)
                        ForEach(link.calendar.groups, id: \.self) { Text(verbatim: $0).tag(Optional($0)) }
                    } label: {
                        Text("calendarLink.connect.group")
                    }
                } footer: {
                    Text("calendarLink.connect.group.footer")
                }
            }
            Section {
                Text(verbatim: name)
                    .font(.title2.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                if let host = link.url.host() {
                    LabeledContent { Text(verbatim: host) } label: { Text("calendarLink.connect.from") }
                }
                if let snapshot {
                    if let lessons = snapshot.timetable?.lessons.count, lessons > 0 {
                        Label { Text(verbatim: count("share.preview.lessons", lessons)) } icon: { Image(AppSymbol.time) }
                    }
                    if let exams = snapshot.exams?.items.count, exams > 0 {
                        Label { Text(verbatim: count("share.preview.exams", exams)) } icon: { Image(AppSymbol.exam) }
                    }
                } else if result != nil || readFailed {
                    Text("calendarLink.connect.empty")
                }
            } footer: {
                VStack(alignment: .leading, spacing: 4) {
                    Text("calendarLink.connect.footer")
                    #if TABULA_CLOUDKIT
                    Text("calendarLink.connect.footer.sync")   // only where iCloud sync exists
                    #endif
                }
            }
            if let texts = result?.texts, !texts.isEmpty {
                Section {
                    ForEach(texts, id: \.self) { message in
                        Label { Text(verbatim: model.renderer.string(message)) } icon: { Image(AppSymbol.info) }
                    }
                } header: {
                    Text("share.preview.attention")
                }
            }
            if let subjects = snapshot?.subjects, !subjects.isEmpty {
                Section {
                    ForEach(subjects, id: \.externalID) { Text(verbatim: $0.name) }
                } header: {
                    Text(verbatim: count("share.preview.subjects", subjects.count))
                }
            }
        }
        .overlay { if result == nil && !readFailed { ProgressView().controlSize(.large) } }
        .safeAreaInset(edge: .bottom) { actions }
        .task(id: group) {
            result = nil
            readFailed = false
            let read = await Self.read(link.calendar, scope: scope, name: name, group: group, database: model.database?.forReader(scope: scope),
                                       timeZone: model.calendarContext.timeZone, today: model.today)
            result = read
            readFailed = read == nil
        }
        .alert(Text(verbatim: replaceText("share.preview.replace.title")), isPresented: $confirmingReplace) {
            Button(role: .destructive) { connect(replacing: replaceTarget?.id) } label: { Text("share.preview.replace.confirm") }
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
            Button { connect(replacing: nil) } label: {
                Text("share.preview.add")
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .onInkLabel()
            }
            .buttonStyle(.borderedProminent)
            .disabled(snapshot == nil || !canAdd || model.isReadOnly || isConnecting)
            if let target = replaceTarget {
                Button(role: .destructive) { confirmingReplace = true } label: {
                    Text(verbatim: model.renderer.format(key: "share.preview.replace", arguments: [.text(target.name)]))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(snapshot == nil || model.isReadOnly || isConnecting)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }

    private func connect(replacing: Timetable.ID?) {
        guard !isConnecting, let snapshot else { return }
        isConnecting = true
        Task {
            if let key = await sync.connect(link: link.url, snapshot: snapshot, previous: result?.plannerPrevious, group: group,
                                            replacing: replacing) {
                problemKey = key
                isConnecting = false
            } else {
                onFinish(true)   // stays `isConnecting`: the sheet is closing
            }
        }
    }

    @concurrent
    private static func read(_ calendar: ICSSchoolCalendar, scope: String, name: String, group: String?, database: TabulaDatabase?,
                             timeZone: TimeZone,
                             today: LocalDate) async -> ICSSchoolCalendarResult? {
        // No saved snapshot yet: the database lets a reinstall recognise the lessons it already has.
        try? CalendarLinkFeed.snapshot(calendar, scope: scope, name: name, group: group, timeZone: timeZone, today: today,
                                       database: database)
    }

    private func count(_ key: String, _ value: Int) -> String {
        model.renderer.format(key: key, arguments: [.integer(Int64(value))])
    }

    /// The Replace message, plus what goes with it: grades and absences of subjects the calendar has no namesake for.
    private var replaceMessage: String {
        let message = replaceText("share.preview.replace.message")
        guard let id = replaceTarget?.id, let database = model.database, let snapshot else { return message }
        let impact = DatabaseMutation.schoolSyncReplaceImpact(snapshot, replacing: id, in: database)
        return ([message]
            + (impact.absences == 0 ? [] : [count("share.preview.replace.absences", impact.absences)])
            + (impact.grades == 0 ? [] : [count("share.preview.replace.grades", impact.grades)])).joined(separator: "\n\n")
    }

    private func replaceText(_ key: String) -> String {
        model.renderer.format(key: key, arguments: [.text(replaceTarget?.name ?? "")])
    }
}

// MARK: - Find your university

/// Country first, then its universities by name; a search looks in every country.
struct CalendarLinkGuideView: View {
    @Environment(AppModel.self) private var model
    @State private var query = ""
    @State private var country: CalendarLinkGuide.Country?

    private var isSearching: Bool { !query.trimmingCharacters(in: .whitespaces).isEmpty }

    /// The user's choice, until then the suggestion.
    private var chosen: CalendarLinkGuide.Country {
        country ?? .suggested(region: Locale.current.region?.identifier, language: model.formatter.locale.language.languageCode?.identifier)
    }

    var body: some View {
        let found = (isSearching ? CalendarLinkGuide.Country.allCases : [chosen])
            .map { (country: $0, universities: CalendarLinkGuide.universities(in: $0, matching: query)) }
            .filter { !$0.universities.isEmpty }
        let direct = (isSearching ? CalendarLinkGuide.Country.allCases : [chosen]).flatMap { CalendarLinkGuide.connectors(in: $0, matching: query) }
        List {
            if !isSearching {
                Section {
                    Picker(selection: Binding(get: { chosen }, set: { country = $0 })) {
                        ForEach(CalendarLinkGuide.Country.allCases, id: \.self) { Text(verbatim: name($0)).tag($0) }
                    } label: {
                        Text("holidays.country")
                    }
                    .pickerStyle(.menu)
                    .font(.title3.weight(.semibold))
                    .frame(minHeight: 52)
                } footer: {
                    Text("calendarLink.guide.others")
                }
            }
            if !direct.isEmpty {
                // Universities Tabula connects to itself: the row opens that connection with the university chosen.
                Section {
                    ForEach(direct) { connector in
                        NavigationLink { connection(connector) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(verbatim: connector.name)
                                Text(LocalizedStringKey(connector.offerKey))
                                    .font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                    }
                } header: {
                    Text("mais.guide.header")
                }
            }
            ForEach(found, id: \.country) { group in
                Section {
                    ForEach(group.universities) { university in
                        NavigationLink { CalendarLinkGuideDetail(guide: university.guide) } label: {
                            VStack(alignment: .leading, spacing: 2) {
                                Text(verbatim: university.name)
                                Text(verbatim: university.detail).font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                    }
                } header: {
                    if isSearching { Text(verbatim: name(group.country)) }
                }
            }
        }
        .overlay { if found.isEmpty && direct.isEmpty { ContentUnavailableView.search(text: query) } }
        .searchable(text: $query, prompt: Text("calendarLink.guide.search"))
        .navigationTitle(Text("calendarLink.guide.title"))
        .navigationBarTitleDisplayMode(.inline)
    }

    @ViewBuilder private func connection(_ connector: CalendarLinkGuide.Connector) -> some View {
        switch connector.system {
        case .mais: MAISConnectionView(chosen: MAISUniversity.all.first { $0.id == connector.universityID })
        case .ais: AISConnectionView(chosen: AISUniversity.named(connector.universityID))
        case .bakalari: BakalariConnectionView()
        case .rozklad: RozkladConnectionView()
        case .optivum: OptivumConnectionView()
        }
    }

    private func name(_ country: CalendarLinkGuide.Country) -> String {
        model.formatter.locale.localizedString(forRegionCode: country.rawValue) ?? country.rawValue
    }
}

struct CalendarLinkGuideDetail: View {
    let guide: CalendarLinkGuide
    @Environment(AppModel.self) private var model

    var body: some View {
        Form {
            Section {
                ForEach(Array(guide.stepKeys.enumerated()), id: \.offset) { index, key in
                    Label {
                        Text(LocalizedStringKey(key)).fixedSize(horizontal: false, vertical: true)
                    } icon: {
                        Text(verbatim: (index + 1).formatted(.number.locale(model.formatter.locale)))
                            .font(.body.weight(.semibold).monospacedDigit())
                            .foregroundStyle(.tint)
                    }
                    // VoiceOver skips a label's icon: the step number goes into the spoken text.
                    .accessibilityElement(children: .ignore)
                    .accessibilityLabel(Text(verbatim: model.renderer.format(key: "calendarLink.guide.step.a11y", arguments: [
                        .integer(Int64(index + 1)), .text(model.renderer.string(forKey: key)),
                    ])))
                }
                if let note = guide.noteKey {
                    Label { Text(LocalizedStringKey(note)) } icon: { Image(AppSymbol.info) }
                }
                if let help = guide.help {
                    Link(destination: help) {
                        Label { Text("calendarLink.guide.help") } icon: { Image(systemName: "safari") }
                    }
                }
            } footer: {
                Text("calendarLink.guide.paste")
            }
            Section {
                ForEach(guide.universities, id: \.self) { Text(verbatim: $0) }
            }
        }
        .navigationTitle(Text(verbatim: guide.system))
        .navigationBarTitleDisplayMode(.inline)
    }
}

// MARK: - Settings › School Connection

struct SettingsSchoolConnectionView: View {
    @Environment(AppModel.self) private var model
    @Environment(CalendarLinkSync.self) private var sync
    @Environment(EduPageSync.self) private var edupage
    @Environment(MAISSync.self) private var mais
    @Environment(AISSync.self) private var ais
    @Environment(BakalariSync.self) private var bakalari
    @Environment(RozkladSync.self) private var rozklad
    @Environment(OptivumSync.self) private var optivum
    @State private var adding = false
    @State private var connectingEduPage = false
    @State private var connectingBakalari = false
    @State private var importingPhoto = false
    /// "Import a Photo Instead" in the EduPage sheet: the photo import opens once that sheet is gone.
    @State private var photoAfterEduPage = false
    @State private var replacingLink = false
    @State private var confirmingRemove = false
    @State private var problemKey: String?

    var body: some View {
        Form {
            Section {
                if let connection = edupage.connection {
                    NavigationLink { EduPageConnectionView() } label: {
                        LabeledContent {
                            Text(verbatim: connection.selection.className)
                        } label: {
                            Label { Text(verbatim: connection.school.host) } icon: { Image(systemName: "graduationcap") }
                        }
                    }
                } else {
                    Button { connectingEduPage = true } label: {
                        Label { Text("edupage.settings.connect") } icon: { Image(systemName: "graduationcap") }
                    }
                    .disabled(model.isReadOnly || model.database == nil)
                }
            } header: {
                Text("edupage.name")
            } footer: {
                if edupage.connection == nil { Text("edupage.settings.empty.footer") }
            }
            Section {
                if let connection = bakalari.connection {
                    NavigationLink { BakalariConnectionView() } label: {
                        LabeledContent {
                            Text(verbatim: connection.selection.className)
                        } label: {
                            Label { Text(verbatim: connection.schoolName) } icon: { Image(systemName: "graduationcap.circle") }
                        }
                    }
                } else {
                    Button { connectingBakalari = true } label: {
                        Label { Text("bakalari.settings.connect") } icon: { Image(systemName: "graduationcap.circle") }
                    }
                    .disabled(model.isReadOnly || model.database == nil)
                }
            } header: {
                Text("bakalari.name")
            } footer: {
                if bakalari.connection == nil { Text("bakalari.settings.empty.footer") }
            }
            Section {
                // One ПС-Розклад connection per device: its own page connects, shows and removes it.
                NavigationLink { RozkladConnectionView() } label: {
                    if let connection = rozklad.connection {
                        LabeledContent {
                            Text(verbatim: connection.selection.groupName)
                        } label: {
                            Label { Text(verbatim: connection.university.host) } icon: { Image(systemName: "building.columns.circle") }
                        }
                    } else {
                        Label { Text("rozklad.settings.connect") } icon: { Image(systemName: "building.columns.circle") }
                    }
                }
            } header: {
                Text("rozklad.name")
            } footer: {
                if rozklad.connection == nil { Text("rozklad.settings.empty.footer") }
            }
            Section {
                // One Optivum connection per device: its own page connects, shows and removes it.
                NavigationLink { OptivumConnectionView() } label: {
                    if let connection = optivum.connection {
                        LabeledContent {
                            Text(verbatim: connection.selection.className)
                        } label: {
                            Label { Text(verbatim: connection.school.host) } icon: { Image(systemName: "tablecells") }
                        }
                    } else {
                        Label { Text("optivum.settings.connect") } icon: { Image(systemName: "tablecells") }
                    }
                }
            } header: {
                Text("optivum.name")
            } footer: {
                if optivum.connection == nil { Text("optivum.settings.empty.footer") }
            }
            Section {
                NavigationLink { MAISConnectionView() } label: {
                    if let name = (mais.connection.timetable?.university ?? mais.connection.student?.university)?.name {
                        Label { Text(verbatim: name) } icon: { Image(systemName: "building.columns") }
                    } else {
                        Label { Text("mais.settings.connect") } icon: { Image(systemName: "building.columns") }
                    }
                }
            } header: {
                Text("mais.name")
            } footer: {
                if mais.connection.isEmpty { Text("mais.settings.empty.footer") }
            }
            Section {
                NavigationLink { AISConnectionView() } label: {
                    if let name = ais.connection?.university?.name {
                        Label { Text(verbatim: name) } icon: { Image(systemName: "building.columns.fill") }
                    } else {
                        Label { Text("ais.settings.connect") } icon: { Image(systemName: "building.columns.fill") }
                    }
                }
            } header: {
                Text("ais.name")
            } footer: {
                if ais.connection == nil { Text("ais.settings.empty.footer") }
            }
            Section {
                if let connection = sync.connection {
                    rows(connection)
                } else {
                    Button { adding = true } label: {
                        Label { Text("calendarLink.settings.add") } icon: { Image(systemName: "link.badge.plus") }
                    }
                    .disabled(model.isReadOnly || model.database == nil)
                }
            } header: {
                Text("import.calendar.link")
            } footer: {
                Text(sync.connection == nil ? "calendarLink.settings.empty.footer" : "calendarLink.settings.footer")
            }
        }
        .readableWidth()
        .refreshable { if sync.connection != nil { await sync.refresh(manual: true) } }
        .navigationTitle(Text("settings.schoolConnection.title"))
        .sheet(isPresented: $adding) { PhotoImportView(enteringLink: true, keepsUpToDate: true) }
        .sheet(isPresented: $connectingEduPage, onDismiss: { if photoAfterEduPage { photoAfterEduPage = false; importingPhoto = true } }) {
            EduPageConnectView { finish in
                photoAfterEduPage = finish == .photoInstead
                connectingEduPage = false
            }
        }
        .sheet(isPresented: $connectingBakalari, onDismiss: { if photoAfterEduPage { photoAfterEduPage = false; importingPhoto = true } }) {
            BakalariConnectView { finish in
                photoAfterEduPage = finish == .photoInstead
                connectingBakalari = false
            }
        }
        .sheet(isPresented: $importingPhoto) { PhotoImportView() }
        .sheet(isPresented: $replacingLink) { CalendarLinkReplaceSheet() }
        .confirmationDialog(Text("calendarLink.remove.title"), isPresented: $confirmingRemove, titleVisibility: .visible) {
            Button { Task { problemKey = await sync.remove(deleteLessons: false) } } label: { Text("calendarLink.remove.keep") }
            Button(role: .destructive) { Task { problemKey = await sync.remove(deleteLessons: true) } } label: {
                Text("calendarLink.remove.delete")
            }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("calendarLink.remove.message")
        }
        .alert(Text("share.import.error.title"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(LocalizedStringKey(problemKey)) }
        }
        .closesForDeepLink {
            adding = false
            replacingLink = false
            connectingEduPage = false
            connectingBakalari = false
            importingPhoto = false
        }
    }

    @ViewBuilder private func rows(_ connection: CalendarLinkConnection) -> some View {
        LabeledContent { Text(verbatim: connection.host) } label: { Text("calendarLink.connect.from") }
        if let group = connection.group {
            LabeledContent { Text(verbatim: group) } label: { Text("calendarLink.connect.group") }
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
        Button { Task { await sync.refresh(manual: true) } } label: {
            LabeledContent {
                if sync.isRefreshing { ProgressView() }
            } label: {
                Label { Text("calendarLink.settings.refresh") } icon: { Image(systemName: "arrow.clockwise") }
            }
        }
        .disabled(sync.isRefreshing || model.isReadOnly)
        Button { replacingLink = true } label: {
            Label { Text("calendarLink.settings.replaceLink") } icon: { Image(systemName: "link") }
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

// MARK: - Replace Link

/// A new link for the connection: loaded and read first; closes only when it worked, errors show here (above the sheet).
struct CalendarLinkReplaceSheet: View {
    @Environment(CalendarLinkSync.self) private var sync
    @Environment(\.dismiss) private var dismiss
    @State private var problemKey: String?

    var body: some View {
        NavigationStack {
            CalendarLinkView(isLoading: sync.isRefreshing) { result in
                switch result {
                case .success(let url):
                    Task {
                        problemKey = await sync.replaceLink(url)
                        if problemKey == nil { dismiss() }
                    }
                case .failure(let problem):
                    problemKey = problem.l10nKey
                }
            }
            .toolbar {
                ToolbarItem(placement: .cancellationAction) {
                    Button { dismiss() } label: { Text("editor.common.cancel") }
                }
            }
        }
        .alert(Text("share.import.error.title"), isPresented: Binding(get: { problemKey != nil }, set: { if !$0 { problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problemKey { Text(LocalizedStringKey(problemKey)) }
        }
        // A much smaller answer found here is asked once the sheet is gone (else it would close with it).
        .onAppear { sync.holdsQuestion = true }
        .onDisappear { sync.holdsQuestion = false }
    }
}

// MARK: - A much smaller answer

/// A school connection that may hold a much smaller answer waiting for the user (calendar links, EduPage).
@MainActor
protocol PendingSchoolAnswer: AnyObject, Sendable {
    var hasPending: Bool { get }
    /// A sheet that is about to close is up: the question waits until it is gone.
    var holdsQuestion: Bool { get }
    /// The question's title (the message is the shared `schoolSync.error.suspiciousAnswer`).
    var pendingTitleKey: String { get }
    /// Returns the catalog key of what went wrong, or `nil`.
    func applyPending() async -> String?
    func dismissPending()
}

/// Asks before a much smaller calendar replaces the lessons (SCHOOL_SYNC §2, the existing question). A UIKit alert on the
/// topmost presented screen, so it also appears above an open sheet; when it cannot be shown now (the app is not active,
/// another alert is up), the question waits and is asked at the next activation.
struct CalendarLinkPendingQuestion: ViewModifier {
    let sync: any PendingSchoolAnswer
    let model: AppModel
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content
            .onChange(of: sync.hasPending, initial: true) { _, waiting in if waiting { ask() } }
            .onChange(of: phase) { _, phase in if phase == .active { ask() } }
            .onChange(of: sync.holdsQuestion) { _, held in if !held { ask() } }
    }

    private func ask() {
        guard sync.hasPending, !sync.holdsQuestion, phase == .active, let top = Self.topViewController(),
              !(top is UIAlertController) else { return }
        // A screen still opening or closing cannot present: ask when its transition is over.
        if let transition = top.transitionCoordinator {
            transition.animate(alongsideTransition: nil) { _ in MainActor.assumeIsolated { ask() } }
            return
        }
        let alert = UIAlertController(title: model.renderer.string(forKey: sync.pendingTitleKey),
                                      message: model.renderer.string(forKey: SchoolSyncError.suspiciousAnswer.l10nKey),
                                      preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: model.renderer.string(forKey: "calendarLink.suspicious.notNow"), style: .cancel) { _ in
            MainActor.assumeIsolated { sync.dismissPending() }   // UIKit calls handlers on the main thread
        })
        alert.addAction(UIAlertAction(title: model.renderer.string(forKey: "calendarLink.suspicious.apply"), style: .destructive) { _ in
            Task { @MainActor in
                if let key = await sync.applyPending() { tell(key) }   // never silent
            }
        })
        top.present(alert, animated: true)
    }

    /// A plain message about what happened to Apply Anyway.
    private func tell(_ key: String) {
        guard let top = Self.topViewController(), !(top is UIAlertController) else { return }
        let alert = UIAlertController(title: model.renderer.string(forKey: "share.import.error.title"),
                                      message: model.renderer.string(forKey: key), preferredStyle: .alert)
        alert.addAction(UIAlertAction(title: model.renderer.string(forKey: "editor.warnings.ok"), style: .default))
        top.present(alert, animated: true)
    }

    private static func topViewController() -> UIViewController? {
        let scene = UIApplication.shared.connectedScenes.compactMap { $0 as? UIWindowScene }.first { $0.activationState == .foregroundActive }
        var top = scene?.keyWindow?.rootViewController
        while let next = top?.presentedViewController, !next.isBeingDismissed { top = next }
        return top
    }
}
