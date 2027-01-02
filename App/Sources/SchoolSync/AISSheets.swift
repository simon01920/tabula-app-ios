// The AIS connect sheet (SCHOOL_SYNC_AIS): the university's own sign-in page in a web view → "Is this you?" (the masked student
// number; AiS2: the study, picked when there are several) → what is synced and where grades go → the odd-week question when
// lessons run in odd or even weeks → every subject once (grades into one of the student's timetables) → preview with counts and a
// plain warning for uncertain fields → Add as New / Replace (backup first) / Add. One page per step, pushed as the steps move on.
// An answer Tabula cannot read changes nothing and offers the Report (field names only, shown in full, shared by the student).
// S21: every page is covered in the app switcher. HIG: sheets.md, lists-and-tables.md, pickers.md, loading.md.
import SwiftUI
import TimetableCore
import TimetableUI

@MainActor
@Observable
final class AISConnectModel {
    enum Page: Hashable { case confirm, parts, weeks, subjects, preview }
    /// Where grades and exam dates go: the timetable connected now, or one of the student's.
    enum Into: Hashable { case this, own(Timetable.ID) }

    var steps: AISConnecting
    var path: [Page] = []
    private(set) var isWorking = false
    var isConnecting = false
    var problemKey: String?
    /// Field names of an answer Tabula could not read (the Report).
    var reportFields: [String] = []
    var report: String?
    var address: URL?
    /// A new value makes a new web view (a fresh, empty store: signed out).
    var webView = UUID()
    /// A check of the web view's session failed: its problem stays on the sign-in page until Sign In Again (no further check).
    var stopped: AISFailure?
    private(set) var stoppedKey: String?
    @ObservationIgnored private var lastFailure: AISFailure?
    @ObservationIgnored private var gate = AISSignInGate()
    var staySignedIn = false
    var parts: Set<AISPart>
    var into: Into
    var weeks: AISWeeks?
    private(set) var result: AISResult?
    var unmatched: Set<String> = []
    var choices: [String: MAISSubjectChoice] = [:]
    private(set) var planned: [String: MAISSubjectChoice] = [:]
    let today: LocalDate
    let again: Bool
    @ObservationIgnored private let serialize: (@escaping @MainActor () async -> Void) async -> Void
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var flowTask: Task<Void, Never>?
    /// Cookies of a page that finished while a check ran: checked when it ends, so a finished sign-in is never lost.
    @ObservationIgnored private var newerCookies: [MAISSignInPolicy.Cookie]?

    init(client: AISClient, again: Bool, today: LocalDate,
         serialize: @escaping (@escaping @MainActor () async -> Void) async -> Void) {
        steps = AISConnecting(client: client)
        parts = Set(AISPart.offered(by: client.university.product))
        into = .this
        self.again = again
        self.today = today
        self.serialize = serialize
    }

    var university: AISUniversity { steps.university }

    @discardableResult
    func perform(_ body: @escaping @MainActor (AISConnectModel) async throws -> Void) -> Task<Void, Never> {
        isWorking = true
        problemKey = nil
        reportFields = []
        lastFailure = nil
        let task = Task { @MainActor in
            await serialize { [self] in
                guard !Task.isCancelled else { return }
                do { try await body(self) } catch let failure as AISFailure {
                    if !Task.isCancelled { show(failure) }
                } catch { }
            }
            if !Task.isCancelled { isWorking = false }
        }
        self.task = task
        return task
    }

    func show(_ failure: AISFailure) {
        problemKey = failure.problem.l10nKey
        reportFields = failure.problem == .unexpectedAnswer ? failure.fields : []
        lastFailure = failure
    }

    func cancel() {
        task?.cancel()
        flowTask?.cancel()
        newerCookies = nil
        isWorking = false
    }

    /// The web view finished a page that may be signed in: prove the session (the newest cookies win), then "Is this you?", or for
    /// Sign In on a connection, a refresh. Any problem shows its message and a fresh, empty web view.
    @discardableResult
    func offer(_ cookies: [MAISSignInPolicy.Cookie], sync: AISSync, onFinish: @escaping () -> Void) -> Task<Void, Never>? {
        guard steps.studies.isEmpty else { return nil }
        if isWorking {
            newerCookies = cookies
            return nil
        }
        let flow = Task { @MainActor in
            await perform { model in
                var cookies = cookies
                while true {
                    var steps = model.steps
                    let found = try await steps.signedIn(cookies: cookies)
                    guard !Task.isCancelled else { return }
                    model.steps = steps
                    if found { break }
                    guard let newer = model.newerCookies else { return }   // not signed in yet: the web view stays
                    model.newerCookies = nil
                    cookies = newer
                }
                model.newerCookies = nil
            }.value
            guard !Task.isCancelled else { return }
            if problemKey != nil {
                stop(lastFailure ?? AISFailure(.unavailable))
                return
            }
            if steps.studies.isEmpty, let newer = newerCookies {
                newerCookies = nil
                await offer(newer, sync: sync, onFinish: onFinish)?.value
                return
            }
            guard !steps.studies.isEmpty, let session = await steps.client.cookie else { return }
            guard again else {
                path = [.confirm]
                return
            }
            isWorking = true
            let key = await sync.signedInAgain(session: session)
            guard !Task.isCancelled else { return }
            isWorking = false
            let problem = key.map { key in AISProblem.allCases.first { $0.l10nKey == key } ?? .refused }
            if let key, let problem, problem.needsSignIn || !sync.hasSession {
                problemKey = key
                stop(AISFailure(problem))
            } else {
                // The sign-in worked: the connection's page shows what is left (the odd week, the Report) with its way out.
                onFinish()
            }
        }
        flowTask = flow
        return flow
    }

    /// A finished page of the web view: prove it now? (`AISSignInGate`: never the opening page, never after a failure.)
    func pageFinished(_ url: URL?) -> Bool { gate.pageFinished(url, university: university) }

    /// The problem moves from the alert onto the sign-in page and stays there.
    private func stop(_ failure: AISFailure) {
        gate.failed()
        stoppedKey = problemKey ?? failure.problem.l10nKey
        stopped = failure
        problemKey = nil
        reportFields = []
    }

    func signInAgain() async {
        gate = AISSignInGate()
        stopped = nil
        stoppedKey = nil
        var steps = self.steps
        await steps.forget()
        self.steps = steps
        result = nil
        path = []
        newerCookies = nil
        webView = UUID()
    }

    /// Reads what is switched on (once), then decodes it.
    @discardableResult
    func read(database: TabulaDatabase?) -> Task<Void, Never> {
        perform { model in
            var steps = model.steps
            try await steps.read(model.parts, today: model.today)
            guard !Task.isCancelled else { return }
            model.steps = steps
            model.decode(database: database, from: .parts)
        }
    }

    /// The odd-week answer: decoded again without a request.
    func answer(_ weeks: AISWeeks, database: TabulaDatabase?) {
        self.weeks = weeks
        decode(database: database, from: .weeks)
    }

    /// The snapshots of the answers, then the next page: the odd-week question, the subjects (grades into one of the student's
    /// timetables) or the preview. `from`: the page that asked; a newer page is not pushed twice.
    func decode(database: TabulaDatabase?, from page: Page) {
        problemKey = nil
        reportFields = []
        let decoded: AISResult
        do {
            decoded = try steps.result(parts: parts, weeks: weeks?.anchor, today: today)
        } catch {
            if error.problem == .weekParityNeeded, page != .weeks {
                weeks = nil
                push(.weeks, after: page)
            } else {
                show(error)
            }
            return
        }
        if let term = decoded.weekTerm, weeks?.oddWeek != nil, weeks?.term == nil { weeks?.term = term }
        result = decoded
        if let snapshot = student, case .own(let own) = into, let database {
            let plan = try? SchoolSyncPlanner.plan(previous: nil, current: snapshot, database: database.forConnecting(snapshot), into: own,
                                                   confirmed: true, today: today)
            unmatched = Set(plan?.unmatchedSubjects.map(\.externalID) ?? [])
            choices = MAISSubjectChoice.initial(matches: plan?.subjectMatches ?? [:], skipped: [], scope: snapshot.scope, source: snapshot.source)
            planned = choices
            push(.subjects, after: page)
        } else {
            push(.preview, after: page)
        }
    }

    private func push(_ next: Page, after page: Page) {
        guard let index = path.firstIndex(of: page) else { return }   // the student went back past it
        path = Array(path.prefix(through: index)) + [next]
    }

    /// Grades and exam dates as they go in: switches and skipped subjects applied.
    var student: SchoolSnapshot? {
        result?.student.map { AISConnection.filtered($0, parts: parts, skipped: MAISSubjectChoice.skipped(choices)) }
    }

    /// Add as New / Replace / Add: kept here, so Cancel stops it before it applies; once applying began, Cancel is off.
    func connect(_ sync: AISSync, replacing: Timetable.ID?, onFinish: @escaping () -> Void) {
        guard !isConnecting, let result, let study = steps.study else { return }
        isConnecting = true
        let student = self.student
        let own: Timetable.ID? = if case .own(let id) = into { id } else { nil }
        flowTask = Task { @MainActor in
            guard let session = await steps.client.cookie else {
                isConnecting = false
                problemKey = AISProblem.sessionExpired.l10nKey
                return
            }
            let source = student?.source ?? ""
            let scope = student?.scope ?? ""
            let connected = AISSync.Connected(
                university: university, study: study, name: steps.name, staySignedIn: staySignedIn, parts: parts, weeks: weeks,
                timetable: parts.contains(.timetable) ? result.timetable : nil, replacing: replacing, student: student,
                into: own,
                matches: MAISSubjectChoice.matches(choices, scope: scope, source: source), skipped: MAISSubjectChoice.skipped(choices),
                corrected: Set(choices.keys.filter { choices[$0] != planned[$0] }), session: session)
            let key = await sync.connect(connected)
            isConnecting = false
            guard !Task.isCancelled else { return }
            if let key { problemKey = key } else { onFinish() }
        }
    }
}

struct AISConnectSheet: View {
    let university: AISUniversity
    let again: Bool
    let onFinish: () -> Void
    @Environment(AISSync.self) private var sync
    @Environment(AppModel.self) private var app
    @State private var model: AISConnectModel?
    private let client: AISClient?
    private let script: (@MainActor (AISConnectModel) async -> Void)?

    /// `client` and `script` (DEBUG routes): a made-up answer, and the taps that bring the sheet to a screenshot's state.
    init(university: AISUniversity, again: Bool, client: AISClient? = nil, script: (@MainActor (AISConnectModel) async -> Void)? = nil,
         onFinish: @escaping () -> Void) {
        self.university = university
        self.again = again
        self.client = client
        self.script = script
        self.onFinish = onFinish
    }

    var body: some View {
        Group {
            if let model { AISConnectStack(model: model, onFinish: onFinish) } else { ProgressView() }
        }
        .task {
            guard model == nil else { return }
            let made = AISConnectModel(client: client ?? sync.client(for: university), again: again, today: app.today) { [sync] in await sync.serialized($0) }
            model = made
            await script?(made)
        }
        .onDisappear { Task { await sync.sheetEnded() } }
    }
}

private struct AISConnectStack: View {
    @Bindable var model: AISConnectModel
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        NavigationStack(path: $model.path) {
            AISSignInPage(model: model, onFinish: onFinish)
                .navigationDestination(for: AISConnectModel.Page.self) { page in
                    Group {
                        switch page {
                        case .confirm: AISConfirmPage(model: model)
                        case .parts: AISPartsPage(model: model)
                        case .weeks: AISWeeksPage(model: model)
                        case .subjects: AISSubjectsPage(model: model)
                        case .preview: AISPreviewPage(model: model, onFinish: onFinish)
                        }
                    }
                    .navigationBarTitleDisplayMode(.inline)
                    .toolbar {
                        ToolbarItem(placement: .topBarTrailing) {
                            Button { model.cancel(); onFinish() } label: { Text("editor.common.cancel") }
                                .disabled(model.isConnecting)
                        }
                    }
                }
        }
        .privacyCover()   // every page: the sign-in, the number, the grades (S21)
        .interactiveDismissDisabled(model.isWorking || model.isConnecting)
        .onDisappear { model.cancel() }
        .alert(Text("ais.name"), isPresented: Binding(get: { model.problemKey != nil }, set: { if !$0 { model.problemKey = nil } })) {
            if !model.reportFields.isEmpty {
                Button { model.report = AISReport.text(model.university, fields: model.reportFields) } label: { Text("ais.report.button") }
            }
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let key = model.problemKey { Text(verbatim: app.renderer.string(forKey: key)) }
        }
        .sheet(item: Binding(get: { model.report.map(AISReport.Shown.init) }, set: { model.report = $0?.text })) { AISReportSheet(text: $0.text) }
        .modifier(AISHoldsQuestion())
    }
}

/// The university's sign-in page with its address always visible. Seed runs show a made-up page instead (no network).
private struct AISSignInPage: View {
    @Bindable var model: AISConnectModel
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(AISSync.self) private var sync

    private var isSeedRun: Bool {
        if case .seed = app.environment.dataSource { return true }
        return false
    }

    var body: some View {
        VStack(spacing: 0) {
            Label {
                Text(verbatim: (model.address ?? model.university.signInURL).host() ?? "")
                    .font(.subheadline)
                    .lineLimit(1)
                    .truncationMode(.middle)
            } icon: {
                Image(systemName: "lock.fill").foregroundStyle(.secondary)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
            .background(.bar)
            .accessibilityElement(children: .combine)
            Text("mais.signIn.footer")
                .font(.footnote)
                .foregroundStyle(.secondary)
                .frame(maxWidth: .infinity, alignment: .leading)
                .padding(.horizontal, 16)
                .padding(.vertical, 6)
            ZStack {
                if isSeedRun {
                    #if DEBUG
                    Form { Section { LabeledContent { Text(verbatim: model.university.name) } label: { Text("mais.university") } } }
                        .mainAction("edupage.signIn.button", isWorking: model.isWorking) {
                            model.offer([AISFixtureWire.cookie(model.university)], sync: sync, onFinish: onFinish)
                        }
                    #endif
                } else if let stopped = model.stopped {
                    // The check failed: its problem stays here, nothing more is asked until the student chooses to sign in again.
                    Form {
                        Section {
                            Label { Text(verbatim: app.renderer.string(forKey: model.stoppedKey ?? stopped.problem.l10nKey)) } icon: {
                                Image(AppSymbol.warning).foregroundStyle(Color.correction)
                            }
                            if !stopped.fields.isEmpty {
                                Button { model.report = AISReport.text(model.university, fields: stopped.fields) } label: { Text("ais.report.button") }
                            }
                            Button { Task { await model.signInAgain() } } label: { Text("ais.signIn.again") }
                        }
                    }
                } else if model.steps.studies.isEmpty {
                    // Gone once the session is proved: the web view and its store are thrown away (S7).
                    SchoolSignInWebView(university: model.university, shouldCheck: { model.pageFinished($0) }, onAddress: { model.address = $0 },
                                        onRefused: { elsewhere in
                                            model.problemKey = elsewhere == .signInElsewhere ? AISProblem.otherSignInSite.l10nKey
                                                : "mais.signIn.elsewhere"
                                        },
                                        onCookies: { model.offer($0, sync: sync, onFinish: onFinish) })
                        .id(model.webView)
                }
                if model.isWorking { ProgressView().controlSize(.large) }
            }
        }
        .navigationTitle(Text("mais.signIn.title"))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) {
                Button { model.cancel(); onFinish() } label: { Text("editor.common.cancel") }
            }
        }
    }
}

/// "Is this you?": the masked number (AiS2: each study of the newest year, one to pick), before anything else is read.
private struct AISConfirmPage: View {
    @Bindable var model: AISConnectModel

    var body: some View {
        Form {
            Section {
                ForEach(model.steps.studies) { study in
                    Button { model.steps.chosen = study.id } label: {
                        HStack {
                            VStack(alignment: .leading, spacing: 2) {
                                if let name = study.name { Text(verbatim: name).foregroundStyle(Color.primary) }
                                Text(verbatim: AISConnection.masked(study.id))
                                    .font(study.name == nil ? .body : .footnote)
                                    .foregroundStyle(study.name == nil ? Color.primary : Color.secondary)
                            }
                            Spacer()
                            if model.steps.chosen == study.id { Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true) }
                        }
                    }
                    .accessibilityAddTraits(model.steps.chosen == study.id ? .isSelected : [])
                }
                Button { Task { await model.signInAgain() } } label: { Text("mais.confirm.no") }
            } header: {
                Text(model.steps.studies.count > 1 ? "ais.confirm.studies" : "ais.confirm.question")
            } footer: {
                Text("ais.confirm.footer")
            }
            Section {
                Toggle(isOn: $model.staySignedIn) { Text("edupage.signIn.stay") }
            } footer: {
                Text(model.staySignedIn ? "mais.stay.footer" : "mais.stay.off.footer")
            }
        }
        .navigationTitle(Text("mais.confirm.title"))
        .navigationBarBackButtonHidden()
        .mainAction("mais.confirm.yes", isWorking: false, isEnabled: model.steps.chosen != nil) { model.path.append(.parts) }
    }
}

/// What is synced (read only, said on the page) and where grades and exam dates go.
private struct AISPartsPage: View {
    @Bindable var model: AISConnectModel
    @Environment(AppModel.self) private var app

    private var timetables: [Timetable] {
        (app.database?.timetables ?? []).filter { !$0.isDeleted }.sorted { $0.sortIndex < $1.sortIndex }
    }

    private var wantsGrades: Bool { model.parts.contains(.grades) || model.parts.contains(.exams) }

    var body: some View {
        Form {
            Section {
                ForEach(AISPart.offered(by: model.university.product), id: \.self) { part in
                    Toggle(isOn: Binding(get: { model.parts.contains(part) },
                                         set: { if $0 { model.parts.insert(part) } else { model.parts.remove(part) } })) {
                        Text(LocalizedStringKey(part.l10nKey))
                    }
                }
            } footer: {
                Text(model.university.product == .uis ? "ais.uis.later" : "mais.readOnly")
            }
            if wantsGrades {
                Section {
                    Picker(selection: $model.into) {
                        if model.parts.contains(.timetable) { Text("ais.into.this").tag(AISConnectModel.Into.this) }
                        ForEach(timetables) { Text(verbatim: $0.name).tag(AISConnectModel.Into.own($0.id)) }
                    } label: {
                        Text("mais.student.into")
                    }
                } footer: {
                    Text("mais.target.footer")
                }
            }
        }
        .navigationTitle(Text("ais.parts.title"))
        .onChange(of: model.parts.contains(.timetable)) { _, on in
            if !on, model.into == .this, let first = app.activeTimetable?.id ?? timetables.first?.id { model.into = .own(first) }
        }
        .mainAction("edupage.continue", isWorking: model.isWorking,
                    isEnabled: !model.parts.isEmpty && (!wantsGrades || model.into != .this || model.parts.contains(.timetable))) {
            model.read(database: app.database)
        }
    }
}

/// The odd-week question, shared by the sheet and Settings.
struct AISWeeksQuestion: View {
    let today: LocalDate
    let answer: (AISWeeks) -> Void

    var body: some View {
        Section {
            Button { answer(AISWeeks(oddWeek: today)) } label: { Text("ais.weeks.this") }
            Button { answer(AISWeeks(oddWeek: today.adding(days: 7))) } label: { Text("ais.weeks.next") }
            Button { answer(AISWeeks(oddWeek: nil)) } label: { Text("ais.weeks.calendar") }
        } header: {
            Text("ais.weeks.question")
        } footer: {
            Text("ais.weeks.footer")
        }
    }
}

private struct AISWeeksPage: View {
    @Bindable var model: AISConnectModel
    @Environment(AppModel.self) private var app

    var body: some View {
        Form { AISWeeksQuestion(today: model.today) { model.answer($0, database: app.database) } }
            .navigationTitle(Text("ais.weeks.title"))
    }
}

private struct AISSubjectsPage: View {
    @Bindable var model: AISConnectModel
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            if let snapshot = model.result?.student, case .own(let own) = model.into {
                MAISSubjectRows(school: snapshot.subjects, unmatched: model.unmatched,
                                own: MAISSubjectChoice.ownSubjects(in: app.database, timetable: own, school: snapshot.subjects,
                                                                   scope: snapshot.scope, source: snapshot.source),
                                choices: $model.choices)
            }
        }
        .navigationTitle(Text("mais.subjects.title"))
        .mainAction("edupage.continue", isWorking: false) { model.path.append(.preview) }
    }
}

private struct AISPreviewPage: View {
    @Bindable var model: AISConnectModel
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(AISSync.self) private var sync
    @State private var confirmingReplace = false

    private var lessons: SchoolSnapshot? { model.parts.contains(.timetable) ? model.result?.timetable : nil }

    private var replaceTarget: Timetable? {
        guard let active = app.activeTimetable, let lessons,
              active.id != SchoolSyncPlanner.timetableID(source: lessons.source, scope: lessons.scope) else { return nil }
        return active
    }

    private var canAdd: Bool {
        guard let database = app.database else { return false }
        guard let lessons else { return true }
        if database.timetables.contains(where: { !$0.isDeleted && $0.id == SchoolSyncPlanner.timetableID(source: lessons.source, scope: lessons.scope) }) {
            return true
        }
        return TimetableManagement.canAdd(to: database, limit: app.entitlements.limit(.maxTimetables))
    }

    var body: some View {
        let student = model.student
        Form {
            if let uncertain = model.result?.uncertainFields, !uncertain.isEmpty {
                // First what the student should know, with its way out (the Report).
                Section {
                    Label { Text("ais.preview.uncertain") } icon: { Image(AppSymbol.warning).foregroundStyle(Color.correction) }
                    Button {
                        model.report = AISReport.text(model.university, fields: model.result?.unknownFields ?? [], uncertain: uncertain)
                    } label: {
                        Text("ais.report.button")
                    }
                }
            }
            Section {
                Text(verbatim: lessons?.name ?? model.university.name)
                    .font(.title2.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                if lessons != nil {
                    LabeledContent { Text(verbatim: model.university.name) } label: { Text("calendarLink.connect.from") }
                }
                count("share.preview.lessons", lessons?.timetable?.lessons.count, symbol: .time)
                count("edupage.preview.grades", student?.grades?.items.count, symbol: .grade)
                count("mais.preview.exams", student?.exams?.items.count, symbol: .exam)
                if let left = model.result?.leftOut[.grades] { count("ais.preview.leftOut", left, symbol: .info) }
            } footer: {
                Text("mais.readOnly")
            }
            if let subjects = lessons?.subjects, !subjects.isEmpty {
                Section {
                    ForEach(subjects, id: \.externalID) { Text(verbatim: $0.name) }
                } header: {
                    Text(verbatim: app.renderer.format(key: "share.preview.subjects", arguments: [.integer(Int64(subjects.count))]))
                }
            }
        }
        .safeAreaInset(edge: .bottom) { actions }
        .navigationTitle(Text("edupage.preview.title"))
        .alert(Text(verbatim: app.renderer.format(key: "share.preview.replace.title", arguments: [.text(replaceTarget?.name ?? "")])),
               isPresented: $confirmingReplace) {
            Button(role: .destructive) { model.connect(sync, replacing: replaceTarget?.id, onFinish: onFinish) } label: {
                Text("share.preview.replace.confirm")
            }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text(verbatim: app.renderer.format(key: "share.preview.replace.message", arguments: [.text(replaceTarget?.name ?? "")]))
        }
    }

    @ViewBuilder private func count(_ key: String, _ value: Int?, symbol: AppSymbol) -> some View {
        if let value, value > 0 {
            Label { Text(verbatim: app.renderer.format(key: key, arguments: [.integer(Int64(value))])) } icon: { Image(symbol) }
        }
    }

    private var actions: some View {
        VStack(spacing: 10) {
            EduPageMainButton(isEnabled: model.result != nil && canAdd && !app.isReadOnly && !model.isConnecting) {
                model.connect(sync, replacing: nil, onFinish: onFinish)
            } label: {
                HStack(spacing: 8) {
                    if model.isConnecting { ProgressView() }
                    Text(lessons == nil ? "mais.preview.add" : "share.preview.add")
                }
            }
            if let target = replaceTarget, model.into != .own(target.id) {
                Button(role: .destructive) { confirmingReplace = true } label: {
                    Text(verbatim: app.renderer.format(key: "share.preview.replace", arguments: [.text(target.name)]))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(model.result == nil || app.isReadOnly || model.isConnecting)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }
}

/// The Report: built from field names only (`AISReportText`), shown in full; only the student shares it, with the share sheet.
enum AISReport {
    struct Shown: Identifiable {
        let text: String
        var id: String { text }
    }

    static func text(_ university: AISUniversity, fields: [String], uncertain: [String] = []) -> String {
        let info = Bundle.main.infoDictionary
        let version = [info?["CFBundleShortVersionString"] as? String, info?["CFBundleVersion"] as? String].compactMap(\.self).joined(separator: "-")
        return AISReportText.make(university: university, fields: fields, uncertain: uncertain, version: version)
    }
}

struct AISReportSheet: View {
    let text: String
    @Environment(\.dismiss) private var dismiss

    var body: some View {
        NavigationStack {
            Form {
                Section {
                    Text(verbatim: text)
                        .font(.footnote.monospaced())
                        .textSelection(.enabled)
                        .fixedSize(horizontal: false, vertical: true)
                } footer: {
                    Text("ais.report.message")
                }
            }
            .navigationTitle(Text("ais.report.title"))
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: .cancellationAction) { Button { dismiss() } label: { Text("editor.common.cancel") } }
                ToolbarItem(placement: .primaryAction) {
                    ShareLink(item: text) { Text("ais.report.share") }
                }
            }
        }
    }
}

/// A much smaller answer of a refresh meanwhile is asked once the sheet is gone.
private struct AISHoldsQuestion: ViewModifier {
    @Environment(AISSync.self) private var sync

    func body(content: Content) -> some View {
        content
            .onAppear { sync.holdsQuestion = true }
            .onDisappear { sync.holdsQuestion = false }
    }
}
