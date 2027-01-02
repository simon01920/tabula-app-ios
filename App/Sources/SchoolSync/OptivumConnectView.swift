// The Optivum connect sheet (SCHOOL_SYNC_OPTIVUM §4a): the plan's address (typed or pasted) → class (searchable) → one group
// question per divided subject → preview → Add or Replace. A public plan: no sign-in anywhere. One page per
// `OptivumConnecting.Step`, pushed as the steps move on; Back goes to an earlier page and works from there; Cancel on every page
// stops the running request. A page that is not Optivum, http only, no plan or too large gets a page of its own that offers the
// photo or calendar-file import; an EduPage address points to the EduPage connection. Same look and pieces as the ПС-Розклад and
// Bakaláři sheets (MainAction, EduPageMainButton, "How It Works"). Field rule: a row with nothing to show is absent.
// HIG: sheets.md, searching.md, loading.md, privacy.md. APIs: NavigationStack(path:root:), View.navigationDestination(for:destination:),
//   View.searchable(text:prompt:), ContentUnavailableView, Picker(.inline), View.task(_:).
import SwiftUI
import TimetableCore
import TimetableUI

/// The sheet's state: the pure steps plus what the pages show. One operation at a time; Back or Cancel stops it.
@MainActor
@Observable
final class OptivumConnectModel {
    enum Start {
        case new
        /// Change Class: the connection's plan, its class list.
        case changeClass(OptivumConnection)
        /// Groups changed, or Choose Groups: the class stays (by name), its groups are asked again.
        case groups(OptivumConnection)
        /// Steps already taken and the pages they reached (DEBUG screenshot routes: the sheet opens settled on its last page).
        case prepared(OptivumConnecting, path: [OptivumConnecting.Step])
    }

    var steps: OptivumConnecting
    var path: [OptivumConnecting.Step] = []
    let root: OptivumConnecting.Step
    private(set) var isWorking = false
    /// Add or Replace is being applied: swipe-down and Cancel wait until it is done (once it runs it writes at once).
    var isConnecting = false
    @ObservationIgnored var connectTask: Task<Void, Never>?
    var problemKey: String?
    var preview: OptivumConnecting.Preview?
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private let serialize: (@escaping @MainActor () async -> Void) async -> Void

    private final class Running {
        var steps: OptivumConnecting
        var failed = false
        init(_ steps: OptivumConnecting) { self.steps = steps }
    }

    init(wire: any OptivumWire, start: Start, serialize: @escaping (@escaping @MainActor () async -> Void) async -> Void = { await $0() }) {
        self.serialize = serialize
        switch start {
        case .new:
            steps = OptivumConnecting(wire: wire)
            root = .address
        case .changeClass(let connection):
            steps = OptivumConnecting(wire: wire, school: connection.school, selection: nil)
            root = .chooseClass
        case .groups(let connection):
            steps = OptivumConnecting(wire: wire, school: connection.school, selection: connection.selection)
            root = .chooseClass
        case .prepared(let ready, let path):
            steps = ready
            root = .address
            self.path = path
        }
    }

    /// Runs one step from `page` (`nil` = the first page) and shows the page the steps reach.
    @discardableResult
    func run(from page: OptivumConnecting.Step?, _ operation: @escaping @MainActor (inout OptivumConnecting) async throws -> Void) -> Task<Void, Never> {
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

    /// A step without a request (the groups' Continue).
    func change(from page: OptivumConnecting.Step?, _ change: (inout OptivumConnecting) -> Void) {
        problemKey = nil
        change(&steps)
        advance(from: page)
    }

    private func advance(from page: OptivumConnecting.Step?) {
        if let error = steps.error, !OptivumConnecting.closing.contains(error) { problemKey = error.l10nKey }
        let reached = steps.step
        if reached == .preview, page != .preview { preview = nil }   // class or groups changed: the preview is made again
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

struct OptivumConnectView: View {
    let onFinish: (EduPageFinish) -> Void
    @Environment(OptivumSync.self) private var sync
    @State private var model: OptivumConnectModel?
    private let start: OptivumConnectModel.Start
    private let wire: (any OptivumWire)?

    /// `wire` (DEBUG routes): the invented plan.
    init(start: OptivumConnectModel.Start = .new, wire: (any OptivumWire)? = nil, onFinish: @escaping (EduPageFinish) -> Void) {
        self.start = start
        self.wire = wire
        self.onFinish = onFinish
    }

    var body: some View {
        Group {
            if let model {
                OptivumConnectStack(model: model, onFinish: onFinish)
            } else {
                ProgressView()
            }
        }
        .task {
            guard model == nil else { return }
            let made = OptivumConnectModel(wire: wire ?? sync.wire, start: start) { [sync] in await sync.serialized($0) }
            model = made
            switch start {
            case .changeClass, .groups: await made.run(from: nil) { try await $0.resume() }.value
            case .new, .prepared: break
            }
        }
    }
}

private struct OptivumConnectStack: View {
    @Bindable var model: OptivumConnectModel
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @Environment(OptivumSync.self) private var sync

    var body: some View {
        NavigationStack(path: $model.path) {
            OptivumPageView(step: model.root, model: model, onFinish: onFinish)
                .navigationDestination(for: OptivumConnecting.Step.self) { OptivumPageView(step: $0, model: model, onFinish: onFinish) }
        }
        .interactiveDismissDisabled(model.isWorking || model.isConnecting)
        .alert(Text("optivum.name"), isPresented: Binding(get: { model.problemKey != nil }, set: { if !$0 { model.problemKey = nil } })) {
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
private struct OptivumPageView: View {
    let step: OptivumConnecting.Step
    @Bindable var model: OptivumConnectModel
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

    private var page: OptivumConnecting.Step? { step == model.root ? nil : step }

    @ViewBuilder private var content: some View {
        switch step {
        case .address: OptivumAddressPage(model: model, page: page)
        case .chooseClass: OptivumClassPageView(model: model, page: page)
        case .chooseGroups: OptivumGroupsPage(model: model, page: page)
        case .preview: OptivumPreviewPage(model: model, onFinish: onFinish)
        case .eduPage:
            OptivumProblemPage(titleKey: "optivum.problem.title.eduPage", messageKey: "optivum.eduPage.message", eduPageHost: model.steps.eduPageHost,
                               onFinish: onFinish)
        case .problem(let error):
            OptivumProblemPage(titleKey: OptivumConnecting.problemTitleKey(error), messageKey: error.l10nKey, eduPageHost: nil, onFinish: onFinish)
        }
    }
}

// MARK: - Address

private struct OptivumAddressPage: View {
    @Bindable var model: OptivumConnectModel
    let page: OptivumConnecting.Step?
    @Environment(AppModel.self) private var app
    @FocusState private var focused: Bool

    private var canContinue: Bool { !model.steps.address.trimmingCharacters(in: .whitespaces).isEmpty }

    var body: some View {
        Form {
            Section {
                TextField(text: $model.steps.address, prompt: Text(verbatim: app.renderer.string(forKey: "optivum.address.prompt"))) {
                    Text("optivum.address.field")
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)
                .textContentType(.URL)
                .submitLabel(.continue)
                .focused($focused)
                .onSubmit(next)
            } header: {
                Text("optivum.address.field")
            } footer: {
                Text(verbatim: app.renderer.string(forKey: "optivum.address.footer"))   // verbatim: the example never becomes a link
            }
            OptivumHowItWorks()
        }
        .navigationTitle(Text("optivum.name"))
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
private struct OptivumHowItWorks: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Section {
            DisclosureGroup {
                ForEach(["optivum.howItWorks.where", "optivum.howItWorks.privacy", OptivumNotice.notAffiliated.l10nKey], id: \.self) { key in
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

// MARK: - Class, groups

private struct OptivumClassPageView: View {
    @Bindable var model: OptivumConnectModel
    let page: OptivumConnecting.Step?

    var body: some View {
        List(model.steps.shownClasses, id: \.self) { entry in
            Button { model.run(from: page) { try await $0.chooseClass(entry) } } label: {
                Text(verbatim: entry.name).foregroundStyle(Color.primary).fixedSize(horizontal: false, vertical: true)
            }
            .disabled(model.isWorking)
        }
        .overlay {
            if model.isWorking { ProgressView().controlSize(.large) }
            else if model.steps.classes.isEmpty, model.steps.error != nil {
                // Change Class / Choose Groups could not read the list (the alert said why): Try Again.
                Button { model.run(from: nil) { try await $0.resume() } } label: { Text("share.sheet.retry") }.buttonStyle(.bordered)
            } else if model.steps.shownClasses.isEmpty, !model.steps.classSearch.isEmpty {
                ContentUnavailableView.search(text: model.steps.classSearch)
            }
        }
        .searchable(text: $model.steps.classSearch, prompt: Text("edupage.class.search"))
        .navigationTitle(Text("edupage.class.title"))
    }
}

/// One question per divided subject: its groups as the page writes them, or None. Every subject needs an answer.
private struct OptivumGroupsPage: View {
    @Bindable var model: OptivumConnectModel
    let page: OptivumConnecting.Step?

    var body: some View {
        Form {
            ForEach(model.steps.timetable?.divisions ?? [], id: \.key) { division in
                Section {
                    Picker(selection: Binding(get: { model.steps.group(in: division) }, set: { model.steps.setGroup($0, in: division) })) {
                        ForEach(division.groups, id: \.self) { Text(verbatim: $0).tag(Optional($0)) }
                        Text("edupage.groups.none").tag(Optional(""))
                    } label: {
                        Text(verbatim: division.key)
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } header: {
                    Text(verbatim: division.key)
                }
            }
            Section { } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("edupage.groups.footer")
                    if !model.steps.hasAllGroups { Text("optivum.groups.answerAll") }
                }
            }
        }
        .navigationTitle(Text(verbatim: model.steps.selection?.className ?? ""))
        .mainAction("edupage.continue", isWorking: model.isWorking, isEnabled: model.steps.hasAllGroups) {
            model.change(from: page) { $0.confirmGroups() }
        }
    }
}

// MARK: - Preview

private struct OptivumPreviewPage: View {
    @Bindable var model: OptivumConnectModel
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @Environment(OptivumSync.self) private var sync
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

    @ViewBuilder private func summary(_ preview: OptivumConnecting.Preview) -> some View {
        let snapshot = preview.snapshot
        Section {
            Text(verbatim: snapshot.name)
                .font(.title2.weight(.semibold))
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let host = model.steps.school?.host {
                LabeledContent { Text(verbatim: host) } label: { Text("calendarLink.connect.from") }
            }
            let groups = (model.steps.selection?.groups.values.filter { !$0.isEmpty } ?? []).sorted()
            if !groups.isEmpty {
                LabeledContent { Text(verbatim: app.formatter.list(groups)) } label: { Text("edupage.groups.title") }
            }
            // The plan's own dates: information only, never used to date lessons.
            ForEach(OptivumPlanDates.lines(preview.plan, app: app), id: \.self) { line in
                Label { Text(verbatim: line).fixedSize(horizontal: false, vertical: true) } icon: { Image(AppSymbol.time) }
            }
        } footer: {
            Text("optivum.preview.footer")
        }
        let notices = [(OptivumNotice.sharedPeriod, preview.leftOut.sharedPeriod), (.leftOut, preview.leftOut.unplaced)].filter { $0.1 > 0 }
        if !notices.isEmpty {
            Section {
                ForEach(notices, id: \.0) { notice, value in
                    Label { Text(verbatim: count(notice.l10nKey, value)).fixedSize(horizontal: false, vertical: true) } icon: { Image(AppSymbol.info) }
                }
            } header: {
                Text("share.preview.attention")
            }
        }
        if !preview.lessonsPerDay.isEmpty {
            Section {
                ForEach(preview.lessonsPerDay, id: \.day) { day in
                    LabeledContent {
                        Text(verbatim: count("share.preview.lessons", day.count))
                    } label: {
                        Text(verbatim: app.formatter.weekdayName(day.day))
                    }
                }
            } header: {
                Text("bakalari.preview.week")
            }
        }
        if !snapshot.subjects.isEmpty {
            Section {
                ForEach(snapshot.subjects, id: \.externalID) { Text(verbatim: $0.name) }
            } header: {
                Text(verbatim: count("share.preview.subjects", snapshot.subjects.count))
            } footer: {
                Text(verbatim: app.renderer.string(forKey: OptivumNotice.notAffiliated.l10nKey))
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
        do {
            model.preview = try model.steps.preview()
        } catch {
            model.problemKey = error.l10nKey
        }
    }

    private func connect(replacing: Timetable.ID?) {
        guard !model.isConnecting, let preview = model.preview, let school = model.steps.school, let selection = model.steps.selection else { return }
        model.isConnecting = true
        model.connectTask = Task {
            let key = await sync.connect(.init(school: school, selection: selection, snapshot: preview.snapshot, plan: preview.plan), replacing: replacing)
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

/// "The plan says it is valid from …", "The school made this plan on …", and for a plan that starts later "This plan starts on
/// …. Tabula shows it from now.": the preview and the connection page.
enum OptivumPlanDates {
    @MainActor static func lines(_ plan: OptivumConnection.Plan, app: AppModel) -> [String] {
        // A date the page wrote that could be read is formatted; else the page's own words.
        let valid = plan.validFrom.map { app.formatter.date($0) } ?? plan.validityText
        let later = plan.validFrom.flatMap { plan.startsLater(than: app.today) ? $0 : nil }
        return [valid.map { app.renderer.format(key: OptivumNotice.validFrom.l10nKey, arguments: [.text($0)]) },
                plan.generated.map { app.renderer.format(key: OptivumNotice.generated.l10nKey, arguments: [.text(app.formatter.date($0))]) },
                later.map { app.renderer.format(key: OptivumConnection.Plan.startsLaterKey, arguments: [.text(app.formatter.date($0))]) }]
            .compactMap(\.self)
    }
}

// MARK: - Not this way

/// Not an Optivum plan, http only, no plan or too large (photo or calendar file instead), or an EduPage school (its connection).
private struct OptivumProblemPage: View {
    let titleKey: String
    let messageKey: String
    /// With a host: Connect EduPage (its sheet opens with that school filled in).
    let eduPageHost: String?
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Text(LocalizedStringKey(titleKey))
                        .font(.title3.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Text(verbatim: app.renderer.string(forKey: messageKey))
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 4)
            }
            Section {
                if let host = eduPageHost {
                    Button { onFinish(.eduPageInstead(host)) } label: {
                        Label { Text("edupage.settings.connect") } icon: { Image(systemName: "graduationcap") }
                    }
                }
                Button { onFinish(.photoInstead) } label: {
                    Label { Text("bakalari.importInstead") } icon: { Image(systemName: "doc.viewfinder") }
                }
            } footer: {
                Text(verbatim: app.renderer.string(forKey: OptivumNotice.notAffiliated.l10nKey))
            }
        }
        .navigationTitle(Text("optivum.name"))
    }
}
