// The two MAIS connect sheets (SCHOOL_SYNC_MAIS). A: the portal's pickers as the portal asks them (faculty, term, programme,
// year, groups) → groups in the file → preview → Add as New or Replace. B: the university's own sign-in page in a web view →
// "Is this you?" → where it goes and what → every subject and where its grades go → preview → Add. One page per step, pushed as
// the steps move on; Back goes to an earlier page and works from there. Standard Form controls; little text on every page.
// S21: the sign-in page is covered in the app switcher. HIG: sheets.md, lists-and-tables.md, pickers.md, loading.md.
import SwiftUI
import TimetableCore
import TimetableUI

// MARK: - A: timetable

@MainActor
@Observable
final class MAISTimetableModel {
    typealias Page = MAISTimetableConnecting.Page
    var steps: MAISTimetableConnecting
    /// The first page reached (unknown until the portal answered).
    var root: Page?
    var path: [Page] = []
    private(set) var isWorking = false
    var isConnecting = false
    var problemKey: String?
    var search = ""
    /// The preview of the chosen groups, read once when the preview page opens (L12).
    private(set) var preview: ICSSchoolCalendarResult?
    let today: LocalDate
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var connectTask: Task<Void, Never>?
    @ObservationIgnored private let serialize: (@escaping @MainActor () async -> Void) async -> Void

    init(university: MAISUniversity, wire: any EduPageWire, pause: Duration, today: LocalDate,
         serialize: @escaping (@escaping @MainActor () async -> Void) async -> Void) {
        steps = MAISTimetableConnecting(university: university, wire: wire, pause: pause)
        self.today = today
        self.serialize = serialize
    }

    private final class Running {
        var steps: MAISTimetableConnecting
        var problem: String?
        var cancelled = false
        init(_ steps: MAISTimetableConnecting) { self.steps = steps }
    }

    /// Runs one step from `page` (`nil` = before the first page) and shows the page it reaches.
    @discardableResult
    func run(from page: Page?, _ operation: @escaping @MainActor (inout MAISTimetableConnecting) async throws -> Void) -> Task<Void, Never> {
        task?.cancel()
        isWorking = true
        problemKey = nil
        let running = Running(steps)
        let task = Task { @MainActor in
            await serialize {
                do { try await operation(&running.steps) } catch let problem as MAISProblem { running.problem = problem.l10nKey } catch {
                    running.cancelled = true
                }
            }
            guard !running.cancelled, !Task.isCancelled else { return }
            isWorking = false
            // The student went back past the page this ran for: its answer belongs to nothing on screen (L1).
            if let page, page != root, !path.contains(page) { return }
            if let key = running.problem {
                problemKey = key
                return
            }
            steps = running.steps
            search = ""
            advance(from: page)
        }
        self.task = task
        return task
    }

    func change(from page: Page?, _ change: (inout MAISTimetableConnecting) -> Void) {
        change(&steps)
        advance(from: page)
    }

    private func advance(from page: Page?) {
        guard let reached = steps.page else { return }
        guard let root else {
            root = reached
            return
        }
        let kept = page.flatMap { page in path.firstIndex(of: page).map { Array(path.prefix(through: $0)) } } ?? []
        path = reached == (page ?? root) ? kept : kept + [reached]
    }

    func loadPreview(database: TabulaDatabase?) {
        preview = try? steps.preview(name: steps.name, today: today, database: database)
    }

    /// Add as New / Replace. Kept here, so Cancel, swipe-down and the sheet going away stop it before it applies (M2); once the
    /// change is being applied, Cancel is off.
    func connect(_ sync: MAISSync, replacing: Timetable.ID?, onFinish: @escaping () -> Void) {
        guard !isConnecting, let preview else { return }
        isConnecting = true
        let steps = self.steps
        let connected = MAISSync.TimetableConnected(university: steps.university, choice: steps.choice,
                                                    labels: MAISStep.allCases.compactMap { steps.labels[$0] }, name: steps.name,
                                                    snapshot: preview.snapshot, plannerPrevious: preview.plannerPrevious)
        connectTask = Task { @MainActor in
            let key = await sync.connectTimetable(connected, replacing: replacing)
            isConnecting = false
            guard !Task.isCancelled else { return }
            if let key { problemKey = key } else { onFinish() }
        }
    }

    func cancel() {
        task?.cancel()
        connectTask?.cancel()
        isWorking = false
    }
}

struct MAISTimetableSheet: View {
    let university: MAISUniversity
    let onFinish: () -> Void
    @Environment(MAISSync.self) private var sync
    @Environment(AppModel.self) private var app
    @State private var model: MAISTimetableModel?
    private let wire: (any EduPageWire)?
    private let script: (@MainActor (MAISTimetableModel) async -> Void)?

    /// `wire` and `script` (DEBUG routes): another made-up answer, and the taps that bring the sheet to a screenshot's state.
    init(university: MAISUniversity, wire: (any EduPageWire)? = nil, script: (@MainActor (MAISTimetableModel) async -> Void)? = nil,
         onFinish: @escaping () -> Void) {
        self.university = university
        self.wire = wire
        self.script = script
        self.onFinish = onFinish
    }

    var body: some View {
        Group {
            if let model { MAISTimetableStack(model: model, onFinish: onFinish) } else { ProgressView() }
        }
        .task {
            guard model == nil else { return }
            let made = MAISTimetableModel(university: university, wire: wire ?? sync.wire, pause: sync.pause, today: app.today) { [sync] in
                await sync.serialized($0)
            }
            model = made
            await made.run(from: nil) { try await $0.start() }.value
            await script?(made)
        }
    }
}

private struct MAISTimetableStack: View {
    @Bindable var model: MAISTimetableModel
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        NavigationStack(path: $model.path) {
            Group {
                if let root = model.root {
                    MAISTimetablePage(page: root, model: model, isRoot: true, onFinish: onFinish)
                } else {
                    MAISWaitingPage(isWorking: model.isWorking, title: model.steps.university.name) {
                        model.run(from: nil) { try await $0.start() }
                    } onCancel: {
                        model.cancel()
                        onFinish()
                    }
                }
            }
            .navigationDestination(for: MAISTimetableModel.Page.self) { MAISTimetablePage(page: $0, model: model, isRoot: false, onFinish: onFinish) }
        }
        .interactiveDismissDisabled(model.isWorking || model.isConnecting)
        .alert(Text("mais.name"), isPresented: Binding(get: { model.problemKey != nil }, set: { if !$0 { model.problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let key = model.problemKey { Text(verbatim: app.renderer.string(forKey: key)) }
        }
        .onDisappear { model.cancel() }
        .modifier(MAISHoldsQuestion())
    }
}

/// Before the first answer: a spinner, or Try Again after an error (the alert said why).
private struct MAISWaitingPage: View {
    let isWorking: Bool
    let title: String
    let retry: () -> Void
    let onCancel: () -> Void

    var body: some View {
        Group {
            if isWorking {
                ProgressView().controlSize(.large)
            } else {
                Button(action: retry) { Text("share.sheet.retry") }.buttonStyle(.bordered)
            }
        }
        .frame(maxWidth: .infinity, maxHeight: .infinity)
        .navigationTitle(Text(verbatim: title))
        .navigationBarTitleDisplayMode(.inline)
        .toolbar {
            ToolbarItem(placement: .cancellationAction) { Button(action: onCancel) { Text("editor.common.cancel") } }
        }
    }
}

private struct MAISTimetablePage: View {
    let page: MAISTimetableModel.Page
    @Bindable var model: MAISTimetableModel
    let isRoot: Bool
    let onFinish: () -> Void

    var body: some View {
        content
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                ToolbarItem(placement: isRoot ? .cancellationAction : .topBarTrailing) {
                    Button { model.cancel(); onFinish() } label: { Text("editor.common.cancel") }
                        .disabled(model.isConnecting)
                }
            }
    }

    @ViewBuilder private var content: some View {
        switch page {
        case .step(.groups): MAISPortalGroupsPage(model: model, page: page)
        case .step(let step): MAISOptionsPage(model: model, page: page, step: step)
        case .fileGroups: MAISFileGroupsPage(model: model, page: page)
        case .preview: MAISTimetablePreviewPage(model: model, page: page, onFinish: onFinish)
        }
    }
}

/// One picker of the portal as a list; a search field when the list is long.
private struct MAISOptionsPage: View {
    @Bindable var model: MAISTimetableModel
    let page: MAISTimetableModel.Page
    let step: MAISStep

    private var options: [MAISOption] {
        let all = model.steps.options[step] ?? []
        let words = model.search.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil).split(separator: " ")
        return all.filter { option in
            let label = option.label.folding(options: [.caseInsensitive, .diacriticInsensitive], locale: nil)
            return words.allSatisfy { label.contains($0) }
        }
    }

    private var chosen: String? {
        switch step {
        case .faculty: model.steps.flow.choice.faculty
        case .term: model.steps.flow.choice.term ?? model.steps.selected[.term]?.first
        case .programme: model.steps.flow.choice.programme
        case .year: model.steps.flow.choice.year
        case .groups: nil
        }
    }

    var body: some View {
        List(options, id: \.value) { option in
            Button {
                model.run(from: page) { try await $0.choose(step, [option.value]) }
            } label: {
                HStack {
                    Text(verbatim: option.label).foregroundStyle(Color.primary)
                    Spacer()
                    if option.value == chosen { Image(systemName: "checkmark").foregroundStyle(.tint).accessibilityHidden(true) }
                }
            }
            .disabled(model.isWorking)
            .accessibilityAddTraits(option.value == chosen ? .isSelected : [])
        }
        .overlay {
            if options.isEmpty { ContentUnavailableView.search(text: model.search) }
            if model.isWorking { ProgressView().controlSize(.large) }
        }
        .modifier(SearchWhenLong(isLong: (model.steps.options[step]?.count ?? 0) > 12, text: $model.search))
        .navigationTitle(Text(LocalizedStringKey(step.l10nKey)))
    }
}

private struct SearchWhenLong: ViewModifier {
    let isLong: Bool
    @Binding var text: String

    func body(content: Content) -> some View {
        if isLong { content.searchable(text: $text) } else { content }
    }
}

/// The portal's groups: none, one or several (none = the recommended study plan).
private struct MAISPortalGroupsPage: View {
    @Bindable var model: MAISTimetableModel
    let page: MAISTimetableModel.Page
    @State private var picked: Set<String> = []

    var body: some View {
        Form {
            Section {
                ForEach(model.steps.options[.groups] ?? [], id: \.value) { option in
                    Toggle(isOn: Binding(get: { picked.contains(option.value) },
                                         set: { if $0 { picked.insert(option.value) } else { picked.remove(option.value) } })) {
                        Text(verbatim: option.label)
                    }
                }
            } footer: {
                Text("mais.groups.footer")
            }
        }
        .navigationTitle(Text("mais.step.groups"))
        .onAppear { picked = Set(model.steps.flow.choice.groups ?? model.steps.selected[.groups] ?? []) }
        .mainAction("edupage.continue", isWorking: model.isWorking) {
            let values = (model.steps.options[.groups] ?? []).map(\.value).filter(picked.contains)
            model.run(from: page) { try await $0.choose(.groups, values) }
        }
    }
}

/// Groups inside the exported file, by level: one or more per level.
private struct MAISFileGroupsPage: View {
    @Bindable var model: MAISTimetableModel
    let page: MAISTimetableModel.Page

    var body: some View {
        Form {
            if let levels = model.steps.levels {
                ForEach(Array([levels.studyGroups, levels.subgroups].enumerated()), id: \.offset) { _, level in
                    if !level.isEmpty {
                        Section {
                            ForEach(level, id: \.self) { group in
                                Toggle(isOn: Binding(get: { model.steps.fileGroups.contains(group) },
                                                     set: { if $0 { model.steps.fileGroups.insert(group) } else { model.steps.fileGroups.remove(group) } })) {
                                    Text(verbatim: group)
                                }
                            }
                        }
                    }
                }
            }
            Section { } footer: { Text("mais.fileGroups.footer") }
        }
        .navigationTitle(Text("mais.step.groups"))
        .mainAction("edupage.continue", isWorking: false, isEnabled: model.steps.hasFileGroups) {
            model.change(from: page) { $0.confirmFileGroups() }
        }
    }
}

private struct MAISTimetablePreviewPage: View {
    @Bindable var model: MAISTimetableModel
    let page: MAISTimetableModel.Page
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(MAISSync.self) private var sync
    @State private var confirmingReplace = false

    private var result: ICSSchoolCalendarResult? { model.preview }

    private var replaceTarget: Timetable? {
        guard let active = app.activeTimetable, let snapshot = result?.snapshot,
              active.id != SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope) else { return nil }
        return active
    }

    private var canAdd: Bool {
        guard let database = app.database else { return false }
        if let snapshot = result?.snapshot, database.timetables.contains(where: {
            !$0.isDeleted && $0.id == SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
        }) { return true }
        return TimetableManagement.canAdd(to: database, limit: app.entitlements.limit(.maxTimetables))
    }

    var body: some View {
        let result = self.result
        Form {
            if let result {
                Section {
                    Text(verbatim: result.snapshot.name)
                        .font(.title2.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    LabeledContent { Text(verbatim: model.steps.university.name) } label: { Text("calendarLink.connect.from") }
                    count("share.preview.lessons", result.snapshot.timetable?.lessons.count, symbol: .time)
                    count("share.preview.exams", result.snapshot.exams?.items.count, symbol: .exam)
                }
                if !result.texts.isEmpty {
                    Section {
                        ForEach(Array(result.texts.enumerated()), id: \.offset) { _, text in
                            Label { Text(verbatim: app.renderer.string(text)) } icon: { Image(AppSymbol.info) }
                        }
                    }
                }
                if !result.snapshot.subjects.isEmpty {
                    Section {
                        ForEach(result.snapshot.subjects, id: \.externalID) { Text(verbatim: $0.name) }
                    } header: {
                        Text(verbatim: app.renderer.format(key: "share.preview.subjects", arguments: [.integer(Int64(result.snapshot.subjects.count))]))
                    }
                }
            } else {
                // The export could not be read with these groups (the alert of the last step said why).
                Text("mais.error.emptyTimetable")
            }
        }
        .safeAreaInset(edge: .bottom) { actions(result) }
        .navigationTitle(Text("edupage.preview.title"))
        .task { model.loadPreview(database: app.database) }
        .alert(Text(verbatim: app.renderer.format(key: "share.preview.replace.title", arguments: [.text(replaceTarget?.name ?? "")])),
               isPresented: $confirmingReplace) {
            Button(role: .destructive) { connect(result, replacing: replaceTarget?.id) } label: { Text("share.preview.replace.confirm") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text(verbatim: replaceMessage)
        }
    }

    /// The usual question; when the grades from MAIS go into that timetable, it says so too (L11).
    private var replaceMessage: String {
        let message = app.renderer.format(key: "share.preview.replace.message", arguments: [.text(replaceTarget?.name ?? "")])
        guard let target = replaceTarget, sync.connection.student?.into == target.id else { return message }
        return message + "\n\n" + app.renderer.string(forKey: "mais.replace.grades")
    }

    @ViewBuilder private func count(_ key: String, _ value: Int?, symbol: AppSymbol) -> some View {
        if let value, value > 0 {
            Label { Text(verbatim: app.renderer.format(key: key, arguments: [.integer(Int64(value))])) } icon: { Image(symbol) }
        }
    }

    private func actions(_ result: ICSSchoolCalendarResult?) -> some View {
        VStack(spacing: 10) {
            EduPageMainButton(isEnabled: result != nil && canAdd && !app.isReadOnly && !model.isConnecting) {
                connect(result, replacing: nil)
            } label: {
                Text("share.preview.add")
            }
            if let target = replaceTarget {
                Button(role: .destructive) { confirmingReplace = true } label: {
                    Text(verbatim: app.renderer.format(key: "share.preview.replace", arguments: [.text(target.name)]))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(result == nil || app.isReadOnly || model.isConnecting)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }

    private func connect(_ result: ICSSchoolCalendarResult?, replacing: Timetable.ID?) {
        model.connect(sync, replacing: replacing, onFinish: onFinish)
    }

}

// MARK: - B: grades and exam dates

@MainActor
@Observable
final class MAISStudentModel {
    enum Page: Hashable { case confirm, target, subjects, preview }

    var steps: MAISStudentConnecting
    var path: [Page] = []
    private(set) var isWorking = false
    var isConnecting = false
    var problemKey: String?
    var address: URL?
    /// A new value makes a new web view (a fresh, empty store: signed out).
    var webView = UUID()
    var staySignedIn = false
    var parts = Set(MAISConnection.Part.allCases)
    var into: Timetable.ID?
    var read: MAISRefresh.StudentResult?
    var unmatched: Set<String> = []
    var choices: [String: MAISSubjectChoice] = [:]
    /// The choices as planned, before the student changed any.
    private(set) var planned: [String: MAISSubjectChoice] = [:]
    let today: LocalDate
    let again: Bool
    @ObservationIgnored private let wire: any EduPageWire
    @ObservationIgnored private let pause: Duration
    @ObservationIgnored private let serialize: (@escaping @MainActor () async -> Void) async -> Void
    /// The running step and the sign-in or connect around it: Cancel, swipe-down and the sheet going away stop them (M2).
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private var flowTask: Task<Void, Never>?
    /// Cookies of a page that finished while a check ran: checked again when it ends, so a finished sign-in is never lost (M3).
    @ObservationIgnored private var newerCookies: [MAISSignInPolicy.Cookie]?

    init(university: MAISUniversity, again: Bool, wire: any EduPageWire, pause: Duration, today: LocalDate,
         serialize: @escaping (@escaping @MainActor () async -> Void) async -> Void) {
        steps = MAISStudentConnecting(university: university, wire: wire, pause: pause)
        self.again = again
        self.wire = wire
        self.pause = pause
        self.today = today
        self.serialize = serialize
    }

    /// Runs a step one at a time with the connections' other operations; a problem shows in the alert. Nothing it does counts
    /// after a cancel.
    @discardableResult
    func perform(_ body: @escaping @MainActor (MAISStudentModel) async throws -> Void) -> Task<Void, Never> {
        isWorking = true
        problemKey = nil
        let task = Task { @MainActor in
            await serialize { [self] in
                guard !Task.isCancelled else { return }
                do { try await body(self) } catch let problem as MAISProblem {
                    if !Task.isCancelled { problemKey = problem.l10nKey }
                } catch { }
            }
            if !Task.isCancelled { isWorking = false }
        }
        self.task = task
        return task
    }

    func cancel() {
        task?.cancel()
        flowTask?.cancel()
        newerCookies = nil
        isWorking = false
    }

    /// The web view finished a student page: prove the session (the newest cookies win), then "Is this you?", or for Sign In on
    /// a connection, a refresh of the grades only. Any problem shows its message and a fresh, empty web view (M1).
    @discardableResult
    func offer(_ cookies: [MAISSignInPolicy.Cookie], sync: MAISSync, onFinish: @escaping () -> Void) -> Task<Void, Never>? {
        guard steps.owner == nil else { return nil }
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
                signInAgain()
                return
            }
            // Cookies that arrived while the last check was ending: checked too (M3).
            if steps.owner == nil, let newer = newerCookies {
                newerCookies = nil
                await offer(newer, sync: sync, onFinish: onFinish)?.value
                return
            }
            guard let session = steps.session else { return }
            guard again else {
                path = [.confirm]
                return
            }
            isWorking = true
            let key = await sync.signedInAgain(session: session)
            guard !Task.isCancelled else { return }
            isWorking = false
            if let key {
                problemKey = key
                signInAgain()
            } else {
                onFinish()
            }
        }
        flowTask = flow
        return flow
    }

    func signInAgain() {
        steps.forget()
        read = nil
        path = []
        newerCookies = nil
        webView = UUID()
    }

    /// Reads grades and exam dates once, then plans where each subject goes (nothing is written yet).
    @discardableResult
    func readAndPlan(database: TabulaDatabase?) -> Task<Void, Never> {
        perform { model in
            guard let owner = model.steps.owner, let into = model.into, let database else { return }
            let read = try await MAISRefresh.student(university: model.steps.university, owner: owner, previous: nil, wire: model.wire,
                                                     session: model.steps.session, today: model.today, pause: model.pause)
            guard !Task.isCancelled else { return }
            let current = MAISConnection.StudentPart.filtered(read.snapshot, parts: Set(MAISConnection.Part.allCases), skipped: [])
            let plan = try? SchoolSyncPlanner.plan(previous: nil, current: current, database: database.forConnecting(current), into: into, confirmed: true,
                                                   today: model.today)
            model.read = read
            model.unmatched = Set(plan?.unmatchedSubjects.map(\.externalID) ?? [])
            model.choices = MAISSubjectChoice.initial(matches: plan?.subjectMatches ?? [:], skipped: [], scope: read.snapshot.scope)
            model.planned = model.choices
            if model.path.last == .target { model.path.append(.subjects) }   // still on the page that asked (L1)
        }
    }

    /// Add: kept here so Cancel stops it before it applies; once applying began, Cancel is off (M2).
    func connect(_ sync: MAISSync, onFinish: @escaping () -> Void) {
        guard !isConnecting, let snapshot, let owner = steps.owner, let into, let session = steps.session else { return }
        isConnecting = true
        let result = MAISSync.StudentConnected(university: steps.university, owner: owner, parts: parts, staySignedIn: staySignedIn,
                                               into: into, matches: MAISSubjectChoice.matches(choices, scope: snapshot.scope),
                                               skipped: MAISSubjectChoice.skipped(choices),
                                               corrected: Set(choices.keys.filter { choices[$0] != planned[$0] }), snapshot: snapshot,
                                               session: session)
        flowTask = Task { @MainActor in
            let key = await sync.connectStudent(result)
            isConnecting = false
            guard !Task.isCancelled else { return }
            if let key { problemKey = key } else { onFinish() }
        }
    }

    /// What goes in: switches and skipped subjects applied.
    var snapshot: SchoolSnapshot? {
        read.map { MAISConnection.StudentPart.filtered($0.snapshot, parts: parts, skipped: MAISSubjectChoice.skipped(choices)) }
    }
}

struct MAISStudentSheet: View {
    let university: MAISUniversity
    let again: Bool
    let onFinish: () -> Void
    @Environment(MAISSync.self) private var sync
    @Environment(AppModel.self) private var app
    @State private var model: MAISStudentModel?
    private let wire: (any EduPageWire)?
    private let script: (@MainActor (MAISStudentModel) async -> Void)?

    init(university: MAISUniversity, again: Bool, wire: (any EduPageWire)? = nil, script: (@MainActor (MAISStudentModel) async -> Void)? = nil,
         onFinish: @escaping () -> Void) {
        self.university = university
        self.again = again
        self.wire = wire
        self.script = script
        self.onFinish = onFinish
    }

    var body: some View {
        Group {
            if let model { MAISStudentStack(model: model, onFinish: onFinish) } else { ProgressView() }
        }
        .task {
            guard model == nil else { return }
            let made = MAISStudentModel(university: university, again: again, wire: wire ?? sync.wire, pause: sync.pause, today: app.today) { [sync] in
                await sync.serialized($0)
            }
            let timetable = sync.connection.timetable
            made.into = timetable?.university == university && app.database?.timetables.contains(where: { $0.id == timetable?.timetableID && !$0.isDeleted }) == true
                ? timetable?.timetableID : app.activeTimetable?.id
            model = made
            await script?(made)
        }
    }
}

private struct MAISStudentStack: View {
    @Bindable var model: MAISStudentModel
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        NavigationStack(path: $model.path) {
            MAISSignInPage(model: model, onFinish: onFinish)
                .navigationDestination(for: MAISStudentModel.Page.self) { page in
                    Group {
                        switch page {
                        case .confirm: MAISConfirmPage(model: model)
                        case .target: MAISTargetPage(model: model)
                        case .subjects: MAISStudentSubjectsPage(model: model)
                        case .preview: MAISStudentPreviewPage(model: model, onFinish: onFinish)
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
        .privacyCover()   // every page: the sign-in, the name, the grades (S21, L5)
        .interactiveDismissDisabled(model.isWorking || model.isConnecting)
        .onDisappear { model.cancel() }
        .alert(Text("mais.name"), isPresented: Binding(get: { model.problemKey != nil }, set: { if !$0 { model.problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let key = model.problemKey { Text(verbatim: app.renderer.string(forKey: key)) }
        }
        .modifier(MAISHoldsQuestion())
    }
}

/// The university's sign-in page with its address always visible. Seed runs show a made-up page instead (no network).
private struct MAISSignInPage: View {
    @Bindable var model: MAISStudentModel
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(MAISSync.self) private var sync

    private var isSeedRun: Bool {
        if case .seed = app.environment.dataSource { return true }
        return false
    }

    var body: some View {
        VStack(spacing: 0) {
            Label {
                Text(verbatim: (model.address ?? model.steps.university.signInPage).flatMap { $0.host() } ?? "")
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
                    MAISFixtureSignIn(model: model) { model.offer([MAISFixtureWire.cookie], sync: sync, onFinish: onFinish) }
                    #endif
                } else if model.steps.owner == nil {
                    // Gone once the session is proved: the web view and its store are thrown away (S7).
                    SchoolSignInWebView(university: model.steps.university, onAddress: { model.address = $0 },
                                      onRefused: { elsewhere in
                                          model.problemKey = elsewhere == .signInElsewhere ? MAISProblem.otherSignInSite.l10nKey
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

#if DEBUG
/// The made-up sign-in page of the debug routes: the real chrome around it, no web view, no network.
private struct MAISFixtureSignIn: View {
    @Bindable var model: MAISStudentModel
    let signIn: () -> Void

    var body: some View {
        Form {
            Section {
                LabeledContent { Text(verbatim: MAISFixtureWire.owner) } label: { Text("edupage.signIn.name") }
            }
        }
        .mainAction("edupage.signIn.button", isWorking: model.isWorking, action: signIn)
    }
}
#endif

/// "Is this you?": the name MAIS shows, before anything is read.
private struct MAISConfirmPage: View {
    @Bindable var model: MAISStudentModel

    var body: some View {
        Form {
            Section {
                Text(verbatim: model.steps.owner ?? "")
                    .font(.title2.weight(.semibold))
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                Button { model.signInAgain() } label: { Text("mais.confirm.no") }
            } header: {
                Text("mais.confirm.question")
            }
            Section {
                Toggle(isOn: $model.staySignedIn) { Text("edupage.signIn.stay") }
            } footer: {
                Text(model.staySignedIn ? "mais.stay.footer" : "mais.stay.off.footer")
            }
        }
        .navigationTitle(Text("mais.confirm.title"))
        .navigationBarBackButtonHidden()
        .mainAction("mais.confirm.yes", isWorking: false) { model.path.append(.target) }
    }
}

/// Where the grades go (chosen once) and what is read.
private struct MAISTargetPage: View {
    @Bindable var model: MAISStudentModel
    @Environment(AppModel.self) private var app

    private var timetables: [Timetable] {
        (app.database?.timetables ?? []).filter { !$0.isDeleted }.sorted { $0.sortIndex < $1.sortIndex }
    }

    var body: some View {
        Form {
            Section {
                Picker(selection: $model.into) {
                    ForEach(timetables) { Text(verbatim: $0.name).tag(Optional($0.id)) }
                } label: {
                    Text("mais.student.into")
                }
            } footer: {
                Text("mais.target.footer")
            }
            Section {
                ForEach(MAISConnection.Part.allCases, id: \.self) { part in
                    Toggle(isOn: Binding(get: { model.parts.contains(part) },
                                         set: { if $0 { model.parts.insert(part) } else { model.parts.remove(part) } })) {
                        Text(LocalizedStringKey(part.l10nKey))
                    }
                }
            } header: {
                Text("edupage.settings.synced")
            } footer: {
                Text("mais.readOnly")
            }
        }
        .navigationTitle(Text("mais.target.title"))
        .mainAction("edupage.continue", isWorking: model.isWorking, isEnabled: model.into != nil && !model.parts.isEmpty) {
            model.readAndPlan(database: app.database)
        }
    }
}

private struct MAISStudentSubjectsPage: View {
    @Bindable var model: MAISStudentModel
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            if let read = model.read, let into = model.into {
                MAISSubjectRows(school: read.snapshot.subjects, unmatched: model.unmatched,
                                own: MAISSubjectChoice.ownSubjects(in: app.database, timetable: into, school: read.snapshot.subjects,
                                                                   scope: read.snapshot.scope),
                                choices: $model.choices)
            }
        }
        .navigationTitle(Text("mais.subjects.title"))
        .mainAction("edupage.continue", isWorking: false) { model.path.append(.preview) }
    }
}

private struct MAISStudentPreviewPage: View {
    @Bindable var model: MAISStudentModel
    let onFinish: () -> Void
    @Environment(AppModel.self) private var app
    @Environment(MAISSync.self) private var sync

    var body: some View {
        let snapshot = model.snapshot
        Form {
            if let snapshot {
                Section {
                    Text(verbatim: model.steps.university.name)
                        .font(.title3.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    if let into = app.database?.timetables.first(where: { $0.id == model.into }) {
                        LabeledContent { Text(verbatim: into.name) } label: { Text("mais.student.into") }
                    }
                    count("edupage.preview.grades", snapshot.grades?.items.count, symbol: .grade)
                    count("mais.preview.exams", snapshot.exams?.items.count, symbol: .exam)   // exam dates, as the switch says
                    let new = snapshot.subjects.filter { [nil, .new].contains(model.choices[$0.externalID]) }.count
                    count("mais.preview.newSubjects", new, symbol: .study)
                } footer: {
                    Text("mais.readOnly")
                }
                if let texts = model.read?.texts, !texts.isEmpty {
                    Section {
                        ForEach(Array(texts.enumerated()), id: \.offset) { _, text in
                            Label { Text(verbatim: app.renderer.string(text)) } icon: { Image(AppSymbol.info) }
                        }
                    }
                }
            }
        }
        .navigationTitle(Text("edupage.preview.title"))
        .safeAreaInset(edge: .bottom) {
            EduPageMainButton(isEnabled: snapshot != nil && !app.isReadOnly && !model.isConnecting, action: connect) {
                HStack(spacing: 8) {
                    if model.isConnecting { ProgressView() }
                    Text("mais.preview.add")
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(.bar)
        }
    }

    @ViewBuilder private func count(_ key: String, _ value: Int?, symbol: AppSymbol) -> some View {
        if let value, value > 0 {
            Label { Text(verbatim: app.renderer.format(key: key, arguments: [.integer(Int64(value))])) } icon: { Image(symbol) }
        }
    }

    private func connect() { model.connect(sync, onFinish: onFinish) }

}

/// A much smaller answer of a refresh meanwhile is asked once the sheet is gone.
private struct MAISHoldsQuestion: ViewModifier {
    @Environment(MAISSync.self) private var sync

    func body(content: Content) -> some View {
        content
            .onAppear { sync.holdsQuestion = true }
            .onDisappear { sync.holdsQuestion = false }
    }
}
