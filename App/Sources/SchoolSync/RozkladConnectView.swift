// The ПС-Розклад connect sheet (SCHOOL_SYNC_ROZKLAD §4a): the university's address (typed or pasted) → group (searchable; up to
// 20 000, at most 100 rows drawn) → subgroups to hide (only when the answer has any) → preview → Add or Replace. A public export:
// no sign-in anywhere. One page per `RozkladConnecting.Step`, pushed as the steps move on; Back goes to an earlier page and works
// from there; Cancel on every page stops the running request. No public export, http only or too large get a page of their own
// that says so and offers the photo or calendar-file import. Same look and pieces as the Bakaláři sheet (MainAction,
// EduPageMainButton, "How It Works"). Field rule: a row with nothing to show is absent.
// HIG: sheets.md, searching.md, loading.md, privacy.md. APIs: NavigationStack(path:root:), View.navigationDestination(for:destination:),
//   View.searchable(text:prompt:), ContentUnavailableView, Toggle, View.task(_:).
import SwiftUI
import TimetableCore
import TimetableUI

/// The sheet's state: the pure steps plus what the pages show. One operation at a time; Back or Cancel stops it.
@MainActor
@Observable
final class RozkladConnectModel {
    enum Start {
        case new
        /// Choose Group: the connection's server, its group list.
        case chooseGroup(RozkladConnection)
        /// Steps already taken and the pages they reached (DEBUG screenshot routes: the sheet opens settled on its last page).
        case prepared(RozkladConnecting, path: [RozkladConnecting.Step])
    }

    var steps: RozkladConnecting
    var path: [RozkladConnecting.Step] = []
    let root: RozkladConnecting.Step
    private(set) var isWorking = false
    /// Add or Replace is being applied: swipe-down and Cancel wait until it is done (once it runs it writes at once and cannot
    /// be stopped halfway; Cancel is off meanwhile, so no Cancel ever leaves a connection the user thinks was not made).
    var isConnecting = false
    @ObservationIgnored var connectTask: Task<Void, Never>?
    var problemKey: String?
    var preview: RozkladConnecting.Preview?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private let serialize: (@escaping @MainActor () async -> Void) async -> Void

    private final class Running {
        var steps: RozkladConnecting
        var failed = false
        init(_ steps: RozkladConnecting) { self.steps = steps }
    }

    init(wire: any RozkladWire, start: Start, serialize: @escaping (@escaping @MainActor () async -> Void) async -> Void = { await $0() }) {
        self.serialize = serialize
        switch start {
        case .new:
            steps = RozkladConnecting(wire: wire)
            root = .address
        case .chooseGroup(let connection):
            steps = RozkladConnecting(wire: wire, university: connection.university, selection: connection.selection)
            root = .chooseGroup
        case .prepared(let ready, let path):
            steps = ready
            root = .address
            self.path = path
        }
    }

    /// Runs one step from `page` (`nil` = the first page) and shows the page the steps reach.
    @discardableResult
    func run(from page: RozkladConnecting.Step?, _ operation: @escaping @MainActor (inout RozkladConnecting) async throws -> Void) -> Task<Void, Never> {
        task?.cancel()
        isWorking = true
        problemKey = nil
        let running = Running(steps)
        let task = Task { @MainActor in
            await serialize {
                do { try await operation(&running.steps) } catch { running.failed = true }
            }
            guard !running.failed, !Task.isCancelled else {
                if !Task.isCancelled { isWorking = false }
                return   // cancelled: nothing changes
            }
            steps = running.steps
            isWorking = false
            advance(from: page)
        }
        self.task = task
        return task
    }

    /// A step without a request (the subgroups' Continue).
    func change(from page: RozkladConnecting.Step?, _ change: (inout RozkladConnecting) -> Void) {
        problemKey = nil
        change(&steps)
        advance(from: page)
    }

    private func advance(from page: RozkladConnecting.Step?) {
        if let error = steps.error, !RozkladConnecting.closing.contains(error) { problemKey = error.l10nKey }
        let reached = steps.step
        if reached == .preview, page != .preview { preview = nil }   // group or subgroups changed: the preview is made again
        let kept = page.flatMap { page in path.firstIndex(of: page).map { Array(path.prefix(through: $0)) } } ?? []
        path = reached == (page ?? root) ? kept : kept + [reached]
    }

    func cancel() {
        task?.cancel()
        task = nil
        connectTask?.cancel()
        connectTask = nil
        isConnecting = false
        isWorking = false
    }
}

struct RozkladConnectView: View {
    let onFinish: (EduPageFinish) -> Void
    @Environment(RozkladSync.self) private var sync
    @State private var model: RozkladConnectModel?
    private let start: RozkladConnectModel.Start
    private let wire: (any RozkladWire)?

    /// `wire` (DEBUG routes): the invented server.
    init(start: RozkladConnectModel.Start = .new, wire: (any RozkladWire)? = nil, onFinish: @escaping (EduPageFinish) -> Void) {
        self.start = start
        self.wire = wire
        self.onFinish = onFinish
    }

    var body: some View {
        Group {
            if let model {
                RozkladConnectStack(model: model, onFinish: onFinish)
            } else {
                ProgressView()
            }
        }
        .task {
            guard model == nil else { return }
            let made = RozkladConnectModel(wire: wire ?? sync.wire, start: start) { [sync] in await sync.serialized($0) }
            model = made
            if case .chooseGroup = start { await made.run(from: nil) { try await $0.resume() }.value }
        }
    }
}

private struct RozkladConnectStack: View {
    @Bindable var model: RozkladConnectModel
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @Environment(RozkladSync.self) private var sync

    var body: some View {
        NavigationStack(path: $model.path) {
            RozkladPageView(step: model.root, model: model, onFinish: onFinish)
                .navigationDestination(for: RozkladConnecting.Step.self) { RozkladPageView(step: $0, model: model, onFinish: onFinish) }
        }
        .interactiveDismissDisabled(model.isWorking || model.isConnecting)
        .alert(Text("rozklad.name"), isPresented: Binding(get: { model.problemKey != nil }, set: { if !$0 { model.problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let key = model.problemKey { Text(verbatim: app.renderer.string(forKey: key)) }
        }
        .onDisappear { model.cancel() }
        // A much smaller answer of a refresh meanwhile is asked once this sheet is gone (else it would close with it).
        .onAppear { sync.holdsQuestion = true }
        .onDisappear { sync.holdsQuestion = false }
    }
}

/// One page of the sheet, with the shared toolbar.
private struct RozkladPageView: View {
    let step: RozkladConnecting.Step
    @Bindable var model: RozkladConnectModel
    let onFinish: (EduPageFinish) -> Void

    var body: some View {
        content
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // First page: Cancel leading; pushed pages: Back leading, Cancel trailing (Apple's sheets with navigation).
                ToolbarItem(placement: step == model.root ? .cancellationAction : .topBarTrailing) {
                    Button { model.cancel(); onFinish(.cancelled) } label: { Text("editor.common.cancel") }
                        .disabled(model.isConnecting)
                }
            }
    }

    private var page: RozkladConnecting.Step? { step == model.root ? nil : step }

    @ViewBuilder private var content: some View {
        switch step {
        case .address: RozkladAddressPage(model: model, page: page)
        case .chooseGroup: RozkladGroupPage(model: model, page: page)
        case .chooseSubgroups: RozkladSubgroupsPage(model: model, page: page)
        case .preview: RozkladPreviewPage(model: model, page: page, onFinish: onFinish)
        case .problem(let error): RozkladProblemPage(error: error, onFinish: onFinish)
        }
    }
}

// MARK: - Address

private struct RozkladAddressPage: View {
    @Bindable var model: RozkladConnectModel
    let page: RozkladConnecting.Step?
    @Environment(AppModel.self) private var app
    @FocusState private var focused: Bool

    private var canContinue: Bool { !model.steps.address.trimmingCharacters(in: .whitespaces).isEmpty }

    var body: some View {
        Form {
            Section {
                TextField(text: $model.steps.address, prompt: Text(verbatim: app.renderer.string(forKey: "rozklad.address.prompt"))) {
                    Text("rozklad.address.field")
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)
                .textContentType(.URL)
                .submitLabel(.continue)
                .focused($focused)
                .onSubmit(next)
            } header: {
                Text("rozklad.address.field")
            } footer: {
                Text(verbatim: app.renderer.string(forKey: "rozklad.address.footer"))   // verbatim: the example never becomes a link
            }
            RozkladHowItWorks()
        }
        .navigationTitle(Text("rozklad.name"))
        .mainAction("edupage.continue", isWorking: model.isWorking, isEnabled: canContinue, action: next)
        .onAppear { if model.steps.address.isEmpty { focused = true } }
    }

    private func next() {
        guard canContinue else { return }
        focused = false
        model.run(from: page) { try await $0.openAddress() }
    }
}

/// Where the data comes from, what is sent, and the not-affiliated line.
private struct RozkladHowItWorks: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Section {
            DisclosureGroup {
                ForEach(["rozklad.howItWorks.where", "rozklad.howItWorks.privacy", RozkladTimetable.notAffiliatedKey], id: \.self) { key in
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

// MARK: - Group, subgroups

private struct RozkladGroupPage: View {
    @Bindable var model: RozkladConnectModel
    let page: RozkladConnecting.Step?
    @Environment(AppModel.self) private var app

    var body: some View {
        let shown = model.steps.shownGroups
        List {
            Section {
                ForEach(shown.groups, id: \.id) { group in
                    Button { model.run(from: page) { [now = app.now] in try await $0.chooseGroup(group, now: now) } } label: {
                        VStack(alignment: .leading, spacing: 2) {
                            Text(verbatim: group.name).foregroundStyle(Color.primary)
                            if !group.department.isEmpty {
                                Text(verbatim: group.department).font(.subheadline).foregroundStyle(.secondary)
                            }
                        }
                        .fixedSize(horizontal: false, vertical: true)
                    }
                    .disabled(model.isWorking)
                }
            } footer: {
                // A long list is never drawn whole: say how to find the rest.
                if shown.total > shown.groups.count {
                    Text(verbatim: app.renderer.format(key: "rozklad.group.more", arguments: [.integer(Int64(shown.groups.count))]))
                }
            }
        }
        .overlay {
            if model.isWorking { ProgressView().controlSize(.large) }
            else if model.steps.groups.isEmpty, model.steps.error != nil {
                // Choose Group could not read the list (the alert said why): Try Again.
                Button { model.run(from: nil) { try await $0.resume() } } label: { Text("share.sheet.retry") }.buttonStyle(.bordered)
            } else if shown.groups.isEmpty, !model.steps.groupSearch.isEmpty {
                ContentUnavailableView.search(text: model.steps.groupSearch)
            }
        }
        .searchable(text: $model.steps.groupSearch, placement: .navigationBarDrawer(displayMode: .always), prompt: Text("rozklad.group.search"))
        .navigationTitle(Text("rozklad.group.title"))
    }
}

private struct RozkladSubgroupsPage: View {
    @Bindable var model: RozkladConnectModel
    let page: RozkladConnecting.Step?

    var body: some View {
        Form {
            Section {
                ForEach(model.steps.subgroups, id: \.self) { text in
                    // On = attended (shown); off = hidden. The texts are the university's own.
                    Toggle(isOn: Binding(get: { !model.steps.isHidden(text) }, set: { model.steps.setHidden(text, !$0) })) {
                        Text(verbatim: text).fixedSize(horizontal: false, vertical: true)
                    }
                }
            } header: {
                Text("rozklad.subgroups.header")
            } footer: {
                Text("rozklad.subgroups.footer")
            }
        }
        .navigationTitle(Text(verbatim: model.steps.selection?.groupName ?? ""))
        .mainAction("edupage.continue", isWorking: model.isWorking) {
            model.change(from: page) { $0.confirmSubgroups() }
        }
    }
}

// MARK: - Preview

private struct RozkladPreviewPage: View {
    @Bindable var model: RozkladConnectModel
    let page: RozkladConnecting.Step?
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @Environment(RozkladSync.self) private var sync
    @State private var confirmingReplace = false

    private var snapshot: SchoolSnapshot? { model.preview?.snapshot }
    private var replaceTarget: Timetable? {
        // Replacing the connection's own timetable is a plain refresh: Add does that.
        guard let active = app.activeTimetable, let snapshot,
              active.id != SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope) else { return nil }
        return active
    }

    private var canAdd: Bool {
        guard let database = app.database else { return false }
        if let snapshot, database.timetables.contains(where: {
            !$0.isDeleted && $0.id == SchoolSyncPlanner.timetableID(source: snapshot.source, scope: snapshot.scope)
        }) { return true }
        return TimetableManagement.canAdd(to: database, limit: app.entitlements.limit(.maxTimetables))
    }

    var body: some View {
        Form {
            if let preview = model.preview { summary(preview) }
        }
        .overlay {
            if model.preview == nil {
                // The preview could not be made (the alert said why): Try Again here.
                Button { makePreview() } label: { Text("share.sheet.retry") }.buttonStyle(.bordered)
            }
        }
        .safeAreaInset(edge: .bottom) { actions }
        .navigationTitle(Text("edupage.preview.title"))
        .task { if model.preview == nil { makePreview() } }
        .alert(Text(verbatim: replaceText("share.preview.replace.title")), isPresented: $confirmingReplace) {
            Button(role: .destructive) { connect(replacing: replaceTarget?.id) } label: { Text("share.preview.replace.confirm") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text(verbatim: replaceMessage)
        }
    }

    @ViewBuilder private func summary(_ preview: RozkladConnecting.Preview) -> some View {
        let snapshot = preview.snapshot
        let days = preview.lessonsPerDay
        Section {
            Text(verbatim: snapshot.name)
                .font(.title2.weight(.semibold))
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let host = model.steps.university?.host {
                LabeledContent { Text(verbatim: host) } label: { Text("calendarLink.connect.from") }
            }
            let hidden = model.steps.selection?.hiddenGroups.sorted() ?? []
            if !hidden.isEmpty {
                LabeledContent { Text(verbatim: app.formatter.list(hidden)) } label: { Text("rozklad.subgroups.hidden") }
            }
            let upcoming = days.reduce(0) { $0 + $1.count }
            if upcoming > 0 { Label { Text(verbatim: count("rozklad.preview.upcoming", upcoming)) } icon: { Image(AppSymbol.time) } }
            if preview.cancelled > 0 { Label { Text(verbatim: count("rozklad.preview.cancelled", preview.cancelled)) } icon: { Image(AppSymbol.changed) } }
        } footer: {
            Text("rozklad.preview.footer")
        }
        let notices = preview.sync.leftOut.texts.map { app.renderer.string($0) } + (preview.hasNoLessons ? [app.renderer.string(forKey: SchoolSyncError.noLessons.l10nKey)] : [])
        if !notices.isEmpty {
            Section {
                ForEach(notices, id: \.self) { notice in
                    Label { Text(verbatim: notice).fixedSize(horizontal: false, vertical: true) } icon: { Image(AppSymbol.info) }
                }
            } header: {
                Text("share.preview.attention")
            }
        }
        if !days.isEmpty {
            Section {
                ForEach(days, id: \.day) { day in
                    LabeledContent {
                        Text(verbatim: count("share.preview.lessons", day.count))
                    } label: {
                        Text(verbatim: app.formatter.contextualDate(day.day, today: preview.sync.today))
                    }
                }
            } header: {
                Text("rozklad.preview.days")
            }
        }
        if !snapshot.subjects.isEmpty {
            Section {
                ForEach(snapshot.subjects, id: \.externalID) { Text(verbatim: $0.name) }
            } header: {
                Text(verbatim: count("share.preview.subjects", snapshot.subjects.count))
            } footer: {
                Text(verbatim: app.renderer.string(forKey: RozkladTimetable.notAffiliatedKey))
            }
        }
    }

    private var actions: some View {
        VStack(spacing: 10) {
            EduPageMainButton(isEnabled: snapshot != nil && canAdd && !app.isReadOnly && !model.isConnecting) {
                connect(replacing: nil)
            } label: {
                Text("share.preview.add")
            }
            if let target = replaceTarget {
                Button(role: .destructive) { confirmingReplace = true } label: {
                    Text(verbatim: app.renderer.format(key: "share.preview.replace", arguments: [.text(target.name)]))
                        .frame(maxWidth: .infinity, minHeight: 44)
                }
                .buttonStyle(.bordered)
                .disabled(snapshot == nil || app.isReadOnly || model.isConnecting)
            }
        }
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }

    private func makePreview() {
        guard let database = app.database, let fetched = model.steps.fetched, let selection = model.steps.selection else {
            model.problemKey = RozkladError.unreadable.l10nKey
            return
        }
        let stored = RozkladConnecting.stored(forConnecting: fetched, selection: selection, connection: sync.storedConnection(), database: database, now: app.now)   // the file's, as connect (§4a)
        do {
            model.preview = try model.steps.preview(stored: stored, database: database, now: app.now)
        } catch let error as RozkladError {
            model.problemKey = error.l10nKey
        } catch let error as SchoolSyncError {
            model.problemKey = error.l10nKey
        } catch {
            assertionFailure("ПС-Розклад preview: \(type(of: error))")   // Misuse: a programming error; nothing is written
            model.problemKey = RozkladSync.genericFailureKey
        }
    }

    private func connect(replacing: Timetable.ID?) {
        guard !model.isConnecting, snapshot != nil, let university = model.steps.university, let selection = model.steps.selection,
              let fetched = model.steps.fetched else { return }
        model.isConnecting = true
        model.connectTask = Task {
            let key = await sync.connect(.init(university: university, selection: selection, fetched: fetched), replacing: replacing)
            guard !Task.isCancelled else { return }   // the sheet went away (swipe-down is off while connecting)
            if let key {
                model.problemKey = key
                model.isConnecting = false
            } else {
                onFinish(.connected)
            }
        }
    }

    private func count(_ key: String, _ value: Int) -> String {
        app.renderer.format(key: key, arguments: [.integer(Int64(value))])
    }

    private var replaceMessage: String {
        let message = replaceText("share.preview.replace.message")
        guard let id = replaceTarget?.id, let database = app.database, let snapshot else { return message }
        let impact = DatabaseMutation.schoolSyncReplaceImpact(snapshot, replacing: id, in: database)
        return ([message]
            + (impact.absences == 0 ? [] : [count("share.preview.replace.absences", impact.absences)])
            + (impact.grades == 0 ? [] : [count("share.preview.replace.grades", impact.grades)])).joined(separator: "\n\n")
    }

    private func replaceText(_ key: String) -> String {
        app.renderer.format(key: key, arguments: [.text(replaceTarget?.name ?? "")])
    }
}

// MARK: - Not this way

/// No public export, http only or too large: why, and what the user can do instead.
private struct RozkladProblemPage: View {
    let error: RozkladError
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Text(LocalizedStringKey(RozkladConnecting.problemTitleKey(error)))
                        .font(.title3.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Text(verbatim: app.renderer.string(forKey: error.l10nKey))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 4)
            }
            Section {
                Button { onFinish(.photoInstead) } label: {
                    Label { Text("bakalari.importInstead") } icon: { Image(systemName: "doc.viewfinder") }
                }
            } footer: {
                Text(verbatim: app.renderer.string(forKey: RozkladTimetable.notAffiliatedKey))
            }
        }
        .navigationTitle(Text("rozklad.name"))
    }
}
