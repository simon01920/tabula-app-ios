// The EduPage connect sheet (SCHOOL_SYNC §3, §4, §6): school → published: class → groups → week → preview → Add or Replace;
// private / nothing published: why, Sign In or a photo instead; sign-in: name and password → second factor → account → what to
// get. One page per `EduPageFlow.Step`, pushed as the flow moves on; Back goes to an earlier page and works from there.
// Standard Form controls (Liquid Glass from the system). Field rule: a row with nothing to show is absent.
// Owner's rule: a published timetable needs no sign-in; grades and homework are an opt-in sign-in, marked Beta.
// S10/S21: the password field is cleared after every try and the password never reaches a store unless "Stay signed in" is on;
// the sign-in and second-factor pages are covered whenever the scene is not active (app switcher).
// HIG: entering-data.md (text content types, no surprise autofill), sheets.md, privacy.md (say where data goes), loading.md,
// toggles.md. APIs: TextField(_:text:prompt:), SecureField(_:text:prompt:), View.textContentType(_:) (.username, .password,
//   .oneTimeCode), View.textInputAutocapitalization(_:), View.autocorrectionDisabled(_:), View.keyboardType(_:), View.onSubmit(_:),
//   View.searchable(text:prompt:), NavigationStack(path:root:), View.navigationDestination(for:destination:),
//   Environment(\.scenePhase), View.task(id:_:), ContentUnavailableView(_:systemImage:description:).
import SwiftUI
import TimetableCore
import TimetableUI

/// How a connect sheet ended; `eduPageInstead`: the address was an EduPage school's (Optivum): its sheet opens next with that host.
enum EduPageFinish: Equatable { case connected, cancelled, photoInstead, eduPageInstead(String) }

/// The sheet's state: the pure steps plus what the pages type. One operation at a time; Back or Cancel stops it.
@MainActor
@Observable
final class EduPageConnectModel {
    enum Start {
        case new
        /// The school field filled in (an EduPage address typed in the Optivum sheet).
        case school(String)
        /// "My school needs sign-in" straight away (the school field sits on the sign-in page).
        case signInFirst
        /// Sign In on a connection (grades, a private school, a dead session): the class and groups stay chosen.
        case signIn(EduPageConnection)
        /// Change Class: the class list again.
        case changeClass(EduPageConnection, session: EduPageSecret?)
        /// Groups gone, or Change Groups: the class stays, the groups are asked again.
        case groups(EduPageConnection, session: EduPageSecret?)
    }

    var steps: EduPageConnecting
    var path: [EduPageFlow.Step] = []
    let root: EduPageFlow.Step
    private(set) var isWorking = false
    /// Add or Replace is being applied (`EduPageSync.connect`): swipe-down waits; Cancel stops it before the change is applied.
    var isConnecting = false
    @ObservationIgnored var connectTask: Task<Void, Never>?
    var problemKey: String?
    var preview: EduPageConnecting.Preview?
    var name = ""
    var password = ""
    var staySignedIn = false
    var code = ""
    let today: LocalDate
    @ObservationIgnored private var task: Task<Void, Never>?
    /// `EduPageSync.serialized`: the sheet's requests never run beside a refresh (L7).
    @ObservationIgnored private let serialize: (@escaping @MainActor () async -> Void) async -> Void

    /// The steps while an operation runs (the operation changes this copy; it replaces `steps` only when it was not cancelled).
    private final class Running {
        var steps: EduPageConnecting
        var failed = false
        init(_ steps: EduPageConnecting) { self.steps = steps }
    }

    init(wire: any EduPageWire, today: LocalDate, start: Start,
         serialize: @escaping (@escaping @MainActor () async -> Void) async -> Void = { await $0() }) {
        self.today = today
        self.serialize = serialize
        switch start {
        case .new:
            steps = EduPageConnecting(wire: wire)
            root = .school
        case .school(let input):
            root = .school
            steps = EduPageConnecting(wire: wire)
            steps.flow.schoolInput = input
        case .signInFirst:
            root = .signIn
            steps = EduPageConnecting(wire: wire)
            steps.flow.startSignIn()
        case .signIn(let connection):
            steps = EduPageConnecting(wire: wire, flow: EduPageFlow(resuming: connection.school, selection: connection.selection,
                                                                    parts: connection.parts))
            root = .signIn
            steps.flow.startSignIn()
        case .changeClass(let connection, let session):
            steps = EduPageConnecting(wire: wire, flow: EduPageFlow(resuming: connection.school, selection: nil, parts: connection.parts),
                                      session: session, account: connection.account)
            root = .school
        case .groups(let connection, let session):
            // The current groups stay chosen (L9); groups that are gone are asked again by the flow itself.
            steps = EduPageConnecting(wire: wire, flow: EduPageFlow(resuming: connection.school, selection: connection.selection,
                                                                    parts: connection.parts),
                                      session: session, account: connection.account)
            root = .school
        }
    }

    /// Runs one step from `page` (`nil` = the first page) and shows the page the flow reaches.
    @discardableResult
    func run(from page: EduPageFlow.Step?, _ operation: @escaping @MainActor (inout EduPageConnecting) async throws -> Void) -> Task<Void, Never> {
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
            let copy = running.steps
            steps = copy
            isWorking = false
            if let key = copy.error?.l10nKey { problemKey = key }
            advance(from: page)
        }
        self.task = task
        return task
    }

    /// A step without a request (choosing a class).
    func change(from page: EduPageFlow.Step?, _ change: (inout EduPageFlow) -> Void) {
        change(&steps.flow)
        problemKey = steps.flow.error?.l10nKey
        advance(from: page)
    }

    private func advance(from page: EduPageFlow.Step?) {
        let reached = steps.flow.step
        if reached == .preview, page != .preview { preview = nil }   // groups or sign-in changed: read the preview again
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
        password = ""
    }

    var isSignInStep: Bool {
        switch steps.flow.step {
        case .signIn, .secondFactor: true
        default: false
        }
    }
}

struct EduPageConnectView: View {
    let onFinish: (EduPageFinish) -> Void
    @Environment(EduPageSync.self) private var sync
    @Environment(AppModel.self) private var appModel
    @State private var model: EduPageConnectModel?
    private let start: EduPageConnectModel.Start
    private let wire: (any EduPageWire)?
    private let script: (@MainActor (EduPageConnectModel) async -> Void)?

    /// `wire` and `script` (DEBUG routes): the fixture school, and the taps that bring the sheet to a screenshot's state.
    init(start: EduPageConnectModel.Start = .new, wire: (any EduPageWire)? = nil, script: (@MainActor (EduPageConnectModel) async -> Void)? = nil,
         onFinish: @escaping (EduPageFinish) -> Void) {
        self.start = start
        self.wire = wire
        self.script = script
        self.onFinish = onFinish
    }

    var body: some View {
        Group {
            if let model {
                EduPageConnectStack(model: model, onFinish: onFinish)
            } else {
                ProgressView()
            }
        }
        .task {
            guard model == nil else { return }
            let made = EduPageConnectModel(wire: wire ?? sync.wire, today: appModel.today, start: start) { [sync] in await sync.serialized($0) }
            model = made
            switch start {
            case .groups, .changeClass: await made.run(from: nil) { try await $0.readTimetable(today: made.today) }.value
            case .new, .school, .signInFirst, .signIn: break
            }
            await script?(made)
        }
    }
}

private struct EduPageConnectStack: View {
    @Bindable var model: EduPageConnectModel
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        NavigationStack(path: $model.path) {
            EduPagePage(step: model.root, model: model, onFinish: onFinish)
                .navigationDestination(for: EduPageFlow.Step.self) { EduPagePage(step: $0, model: model, onFinish: onFinish) }
        }
        .interactiveDismissDisabled(model.isWorking || model.isConnecting)   // no swipe-down while this sheet connects (L7)
        .alert(Text("import.error.title"), isPresented: Binding(get: { model.problemKey != nil }, set: { if !$0 { model.problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let key = model.problemKey { Text(verbatim: app.renderer.string(forKey: key)) }   // examples in it never become links
        }
        .onDisappear { model.cancel() }
        // A much smaller answer of a refresh meanwhile is asked once this sheet is gone (else it would close with it).
        .modifier(HoldsQuestion())
    }
}

private struct HoldsQuestion: ViewModifier {
    @Environment(EduPageSync.self) private var sync

    func body(content: Content) -> some View {
        content
            .onAppear { sync.holdsQuestion = true }
            .onDisappear { sync.holdsQuestion = false }
    }
}

/// One page of the sheet, with the shared toolbar.
private struct EduPagePage: View {
    let step: EduPageFlow.Step
    @Bindable var model: EduPageConnectModel
    let onFinish: (EduPageFinish) -> Void

    var body: some View {
        content
            .navigationBarTitleDisplayMode(.inline)
            .toolbar {
                // First page: Cancel leading; pushed pages: Back leading, Cancel trailing (Apple's sheets with navigation).
                ToolbarItem(placement: step == model.root ? .cancellationAction : .topBarTrailing) {
                    Button { model.cancel(); onFinish(.cancelled) } label: { Text("editor.common.cancel") }
                }
            }
    }

    private var page: EduPageFlow.Step? { step == model.root ? nil : step }

    @ViewBuilder private var content: some View {
        switch step {
        case .school: EduPageSchoolPage(model: model, page: page, onFinish: onFinish)
        case .signInRequired: EduPageClosedPage(model: model, page: page, isPrivate: true, onFinish: onFinish)
        case .nothingPublished: EduPageClosedPage(model: model, page: page, isPrivate: false, onFinish: onFinish)
        case .chooseClass: EduPageClassPage(model: model, page: page)
        case .chooseGroups: EduPageGroupsPage(model: model, page: page)
        case .chooseWeek: EduPageWeekPage(model: model, page: page)
        case .preview: EduPagePreviewPage(model: model, page: page, onFinish: onFinish)
        case .signIn: EduPageSignInPage(model: model, page: page).privacyCover()
        case .secondFactor(let factor): EduPageSecondFactorPage(model: model, page: page, factor: factor).privacyCover()
        case .chooseAccount: EduPageAccountPage(model: model, page: page)
        case .chooseParts: EduPagePartsPage(model: model, page: page)
        }
    }
}

// MARK: - School

private struct EduPageSchoolPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @FocusState private var focused: Bool

    /// A lookup result for the address as it is typed: Continue takes the one school, waits for a choice among several, and
    /// never repeats the same search (typing clears the result).
    private var found: [EduPageSchool]? { model.steps.found }
    private var canContinue: Bool {
        !model.steps.flow.schoolInput.trimmingCharacters(in: .whitespaces).isEmpty && (found == nil || found?.count == 1)
    }

    // No country picker: every EduPage school, in Slovakia and in Czechia, is `<school>.edupage.org`, so the choice would change
    // nothing (owner feedback 2027-01-01 asked to say so rather than keep a choice without effect). "How It Works" names the countries.
    var body: some View {
        Form {
            Section {
                // No fixed ".edupage.org" beside the field: schools with their own website would read it as "not for you".
                TextField(text: $model.steps.flow.schoolInput, prompt: Text(verbatim: app.renderer.string(forKey: "edupage.school.prompt"))) {
                    Text("edupage.school.field")
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)
                .textContentType(.URL)
                .submitLabel(.continue)
                .focused($focused)
                .onSubmit(next)
            } header: {
                Text("edupage.school.field")
            } footer: {
                Text("edupage.school.footer")   // one short line; the rest is under "How It Works"
            }
            // The result comes right under the field (above the keyboard's reach once it closes).
            EduPageFoundSchools(model: model, page: page, onFinish: onFinish)
            Section {
                Button { model.change(from: page) { $0.startSignIn() } } label: {
                    Label { Text("edupage.school.signIn") } icon: { Image(systemName: "person.badge.key") }
                }
            } footer: {
                Text("edupage.school.signIn.footer")
            }
            Section {
                DisclosureGroup {
                    ForEach(["edupage.school.where", "edupage.school.privacy", "edupage.school.otherCountries", "edupage.notAffiliated"],
                            id: \.self) { key in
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
        .navigationTitle(Text("edupage.name"))
        .mainAction("edupage.continue", isWorking: model.isWorking, isEnabled: canContinue, action: next)
        .onAppear { if model.steps.flow.schoolInput.isEmpty { focused = true } }
        // A result belongs to the address it was found for.
        .onChange(of: model.steps.flow.schoolInput) { if model.steps.found != nil { model.steps.clearFound() } }
        .onChange(of: model.steps.found) { _, found in
            guard let found else { return }
            focused = false
            AccessibilityNotification.Announcement(announcement(found)).post()
        }
    }

    private func announcement(_ found: [EduPageSchool]) -> String {
        if found.isEmpty { return ["edupage.lookup.none.header", "edupage.lookup.none"].map(app.renderer.string(forKey:)).joined(separator: ". ") }
        return ([app.renderer.string(forKey: "edupage.lookup.found.header")] + found.map(\.host)).joined(separator: ", ")
    }

    private func next() {
        focused = false
        if let found {
            // The one school found is what Continue means; several wait for a tap (Continue is disabled).
            guard found.count == 1 else { return }
            model.run(from: page) { [today = model.today] in try await $0.choose(found[0], today: today) }
            return
        }
        model.run(from: page) { [today = model.today] in try await $0.openSchool(today: today) }
    }
}

// MARK: - A school's own website

/// What the lookup from a school's website found: one or several EduPage names to confirm with a tap, or none (ask the school,
/// or a photo). Nothing goes to a found school before the tap.
private struct EduPageFoundSchools: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    let onFinish: ((EduPageFinish) -> Void)?
    @Environment(AppModel.self) private var app

    var body: some View {
        if let found = model.steps.found {
            Section {
                if found.isEmpty {
                    // Verbatim: ".edupage.org" in a LocalizedStringKey may turn into a link (no example address is ever one).
                    Text(verbatim: app.renderer.string(forKey: "edupage.lookup.none")).fixedSize(horizontal: false, vertical: true)
                    if let onFinish {
                        Button { onFinish(.photoInstead) } label: {
                            Label { Text("edupage.photoInstead") } icon: { Image(systemName: "doc.viewfinder") }
                        }
                    }
                } else {
                    ForEach(found, id: \.self) { school in
                        Button {
                            if model.steps.flow.step == .signIn {
                                model.change(from: page) { $0.schoolInput = school.subdomain }   // then Sign In goes to that school
                                model.steps.clearFound()
                            } else {
                                model.run(from: page) { [today = model.today] in try await $0.choose(school, today: today) }
                            }
                        } label: {
                            Label {
                                VStack(alignment: .leading, spacing: 2) {
                                    Text(verbatim: school.host)
                                    // Only on the website, EduPage did not confirm it: the user checks it is their school.
                                    if model.steps.foundUnconfirmed {
                                        Text("edupage.lookup.found.unconfirmed")
                                            .font(.footnote)
                                            .foregroundStyle(.secondary)
                                            .fixedSize(horizontal: false, vertical: true)
                                    }
                                }
                            } icon: { Image(systemName: "graduationcap") }
                        }
                        .disabled(model.isWorking)
                    }
                }
            } header: {
                Text(found.isEmpty ? "edupage.lookup.none.header" : "edupage.lookup.found.header")
            } footer: {
                if !found.isEmpty { Text("edupage.lookup.found.footer") }
            }
        }
    }
}

// MARK: - Private or nothing published

private struct EduPageClosedPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    let isPrivate: Bool
    let onFinish: (EduPageFinish) -> Void

    /// Signed in and still private (M4): this account does not get the timetable; no Sign In again (no loop).
    private var signedInButPrivate: Bool { isPrivate && model.steps.isSignedIn }

    private var message: LocalizedStringKey {
        if signedInButPrivate { return LocalizedStringKey(EduPageConnection.Problem.accountNoTimetable.l10nKey) }
        return isPrivate ? "edupage.private.message" : "edupage.nothing.message"
    }

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Text(signedInButPrivate ? "edupage.accountNoTimetable.title" : isPrivate ? "edupage.private.title" : "edupage.nothing.title")
                        .font(.title3.weight(.semibold))
                        .fixedSize(horizontal: false, vertical: true)
                        .accessibilityAddTraits(.isHeader)
                    Text(message)
                        .foregroundStyle(.secondary)
                        .fixedSize(horizontal: false, vertical: true)
                }
                .padding(.vertical, 4)
            }
            Section {
                if isPrivate && !signedInButPrivate { signIn }
                Button { onFinish(.photoInstead) } label: {
                    Label { Text("edupage.photoInstead") } icon: { Image(systemName: "doc.viewfinder") }
                }
                if !isPrivate && !model.steps.isSignedIn { signIn }
            } footer: {
                if isPrivate && !signedInButPrivate { Text("edupage.signIn.beta.footer") }
            }
        }
        .navigationTitle(Text(verbatim: model.steps.flow.school?.host ?? "EduPage"))
    }

    private var signIn: some View {
        Button { model.change(from: page) { $0.startSignIn() } } label: {
            Label { EduPageBetaLabel("edupage.signIn.button") } icon: { Image(systemName: "person.badge.key") }
        }
    }
}

// MARK: - Class, groups, week

private struct EduPageClassPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?

    var body: some View {
        List(model.steps.flow.classes, id: \.id) { schoolClass in
            Button { model.change(from: page) { $0.chooseClass(schoolClass.id) } } label: {
                Text(verbatim: schoolClass.name).foregroundStyle(Color.primary)
            }
        }
        .overlay {
            if model.steps.flow.classes.isEmpty {
                ContentUnavailableView.search(text: model.steps.flow.classSearch)
            }
        }
        .searchable(text: $model.steps.flow.classSearch, prompt: Text("edupage.class.search"))
        .navigationTitle(Text("edupage.class.title"))
    }
}

private struct EduPageGroupsPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            ForEach(Array(model.steps.flow.divisions.enumerated()), id: \.offset) { index, division in
                Section {
                    Picker(selection: Binding(get: { model.steps.flow.group(in: division) },
                                              set: { model.steps.flow.setGroup($0, in: division) })) {
                        Text("edupage.groups.none").tag(String?.none)
                        ForEach(division.groups, id: \.id) { Text(verbatim: $0.name).tag(Optional($0.id)) }
                    } label: {
                        Text(verbatim: division.groups.map(\.name).joined(separator: " / "))
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } header: {
                    // What the split is about: its subjects; a split without lessons yet gets its number.
                    let subjects = model.steps.flow.subjects(of: division)
                    Text(verbatim: subjects.isEmpty
                         ? app.renderer.format(key: "edupage.groups.division", arguments: [.integer(Int64(index + 1))])
                         : app.formatter.list(subjects))
                }
            }
            if let terms = model.steps.flow.base?.terms, terms.count > 1 {
                Section {
                    Picker(selection: Binding(get: { model.steps.flow.selection?.term ?? model.steps.flow.base?.defaultTerm(today: model.today) ?? 0 },
                                              set: { model.steps.flow.setTerm($0) })) {
                        ForEach(Array(terms.enumerated()), id: \.offset) { Text(verbatim: $0.element.name).tag($0.offset) }
                    } label: {
                        Text("edupage.groups.term")
                    }
                }
            }
            Section { } footer: {
                Text("edupage.groups.footer")
            }
        }
        .navigationTitle(Text(verbatim: model.steps.flow.selection?.className ?? ""))
        .mainAction("edupage.continue", isWorking: model.isWorking) {
            model.run(from: page) { [today = model.today] in try await $0.confirmGroups(today: today) }
        }
    }
}

private struct EduPageWeekPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    @State private var week = 1

    var body: some View {
        Form {
            Section {
                Picker(selection: $week) {
                    ForEach(Array(model.steps.flow.weekNames.enumerated()), id: \.offset) { Text(verbatim: $0.element).tag($0.offset + 1) }
                } label: {
                    Text("edupage.week.question")
                }
                .pickerStyle(.inline)
                .labelsHidden()   // the header already asks; an inline picker's label is drawn as an extra row
            } header: {
                Text("edupage.week.question")
            } footer: {
                Text("edupage.week.footer")
            }
        }
        .navigationTitle(Text("edupage.week.title"))
        .mainAction("edupage.continue", isWorking: false) {
            model.change(from: page) { [today = model.today, week] in $0.chooseWeek(week, containing: today) }
        }
    }
}

// MARK: - Preview

private struct EduPagePreviewPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @Environment(EduPageSync.self) private var sync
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
            if !model.steps.isSignedIn {
                Section {
                    Button { model.change(from: page) { $0.startSignIn() } } label: {
                        Label { EduPageBetaLabel("edupage.preview.signIn") } icon: { Image(systemName: "person.badge.key") }
                    }
                } footer: {
                    Text("edupage.preview.signIn.footer")
                }
            }
        }
        .overlay {
            if model.preview == nil {
                if model.isWorking {
                    ProgressView().controlSize(.large)
                } else {
                    // The read failed (the alert said why): Try Again here (L5).
                    Button { loadPreview() } label: { Text("share.sheet.retry") }
                        .buttonStyle(.bordered)
                }
            }
        }
        .safeAreaInset(edge: .bottom) { actions }
        .navigationTitle(Text("edupage.preview.title"))
        .task { if model.preview == nil { loadPreview() } }
        .alert(Text(verbatim: replaceText("share.preview.replace.title")), isPresented: $confirmingReplace) {
            Button(role: .destructive) { connect(replacing: replaceTarget?.id) } label: { Text("share.preview.replace.confirm") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text(verbatim: replaceMessage)
        }
    }

    @ViewBuilder private func summary(_ preview: EduPageConnecting.Preview) -> some View {
        let snapshot = preview.snapshot
        Section {
            Text(verbatim: snapshot.name)
                .font(.title2.weight(.semibold))
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let host = model.steps.flow.school?.host {
                LabeledContent { Text(verbatim: host) } label: { Text("calendarLink.connect.from") }
            }
            let groups = model.steps.flow.selection?.groups.values.sorted() ?? []
            if !groups.isEmpty {
                LabeledContent { Text(verbatim: groups.joined(separator: ", ")) } label: { Text("edupage.groups.title") }
            }
            row("share.preview.lessons", snapshot.timetable?.lessons.count, symbol: .time)
            row("edupage.preview.changes", snapshot.changes?.items.count, symbol: .changed)
            row("edupage.preview.grades", snapshot.grades?.items.count, symbol: .grade)
            row("share.preview.tasks", snapshot.tasks?.items.count, symbol: .task)
            row("share.preview.exams", snapshot.exams?.items.count, symbol: .exam)
        } footer: {
            Text("edupage.preview.footer")
        }
        let leftOut = preview.leftOut.unplaced + preview.leftOut.unsupportedWeeks + preview.leftOut.unreadableChanges + preview.leftOutSignedIn
        if leftOut > 0 {
            Section {
                Label { Text(verbatim: count("edupage.preview.leftOut", leftOut)) } icon: { Image(AppSymbol.info) }
            } header: {
                Text("share.preview.attention")
            }
        }
        if !snapshot.subjects.isEmpty {
            Section {
                ForEach(snapshot.subjects, id: \.externalID) { Text(verbatim: $0.name) }
            } header: {
                Text(verbatim: count("share.preview.subjects", snapshot.subjects.count))
            }
        }
    }

    @ViewBuilder private func row(_ key: String, _ value: Int?, symbol: AppSymbol) -> some View {
        if let value, value > 0 {
            Label { Text(verbatim: count(key, value)) } icon: { Image(symbol) }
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

    private func loadPreview() {
        model.run(from: page) { [model] in model.preview = try await $0.preview(today: model.today) }
    }

    private func connect(replacing: Timetable.ID?) {
        guard !model.isConnecting, let snapshot, let school = model.steps.flow.school, let selection = model.steps.flow.selection else { return }
        model.isConnecting = true
        model.connectTask = Task {
            let steps = model.steps
            // The login is read, not taken: a failed Add keeps it (and "Stay signed in") for the next try.
            let result = EduPageSync.Connected(school: school, selection: selection, account: steps.account, parts: steps.flow.parts,
                                               snapshot: snapshot, session: await steps.session, login: steps.loginForConnect,
                                               signedInNow: steps.hasSignedIn, staySignedIn: model.staySignedIn)
            let key = await sync.connect(result, replacing: replacing)
            guard !Task.isCancelled else { return }   // Cancel: the sheet is gone (or going)
            if let key {
                model.problemKey = key
                model.isConnecting = false
            } else {
                _ = model.steps.takeLogin()   // S10: the password leaves the sheet's memory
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

// MARK: - Sign-in

private struct EduPageSignInPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    @Environment(AppModel.self) private var app
    @FocusState private var field: Field?

    enum Field { case school, name, password }

    var body: some View {
        Form {
            if model.steps.flow.school == nil {
                Section {
                    TextField(text: $model.steps.flow.schoolInput, prompt: Text(verbatim: app.renderer.string(forKey: "edupage.school.prompt"))) {
                        Text("edupage.school.field")
                    }
                        .textInputAutocapitalization(.never)
                        .autocorrectionDisabled()
                        .keyboardType(.URL)
                        .focused($field, equals: .school)
                } header: {
                    Text("edupage.school.field")
                } footer: {
                    Text("edupage.school.where")
                }
                EduPageFoundSchools(model: model, page: page, onFinish: nil)
            }
            Section {
                TextField(text: $model.name, prompt: Text("edupage.signIn.name.prompt")) { Text("edupage.signIn.name") }
                    .textContentType(.username)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .focused($field, equals: .name)
                    .submitLabel(.next)
                    .onSubmit { field = .password }
                SecureField(text: $model.password, prompt: Text("edupage.signIn.password")) { Text("edupage.signIn.password") }
                    .textContentType(.password)
                    .focused($field, equals: .password)
                    .submitLabel(.go)
                    .onSubmit(signIn)
                Toggle(isOn: $model.staySignedIn) { Text("edupage.signIn.stay") }
            } header: {
                EduPageBetaLabel(verbatim: model.steps.flow.school?.host ?? "EduPage")
            } footer: {
                Text(model.staySignedIn ? "edupage.signIn.stay.footer" : "edupage.signIn.footer")
            }
            Section { } footer: {
                VStack(alignment: .leading, spacing: 6) {
                    Text("edupage.signIn.beta.footer")
                    Text("edupage.notAffiliated")
                }
            }
        }
        .navigationTitle(Text("edupage.signIn.title"))
        .mainAction("edupage.signIn.button", isWorking: model.isWorking, isEnabled: !model.name.isEmpty && !model.password.isEmpty,
                    action: signIn)
        .onAppear { field = model.steps.flow.school == nil ? .school : .name }
        .onDisappear { model.password = "" }   // Back or Cancel: a typed password never stays (L1)
    }

    private func signIn() {
        guard !model.isWorking, !model.name.isEmpty, !model.password.isEmpty else { return }
        let name = model.name.trimmingCharacters(in: .whitespaces), password = EduPageSecret(model.password)
        model.password = ""   // S10: the field never keeps it
        model.steps.keepsLogin = model.staySignedIn   // without "Stay signed in" the password goes right after the sign-in (L1)
        field = nil
        model.run(from: page) { try await $0.signIn(name: name, password: password) }
    }
}

private struct EduPageSecondFactorPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?
    let factor: EduPageSignIn.SecondFactor
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            if !factor.deviceNames.isEmpty {
                Section {
                    Label {
                        Text(verbatim: app.renderer.format(key: "edupage.twoFactor.app", arguments: [.text(app.formatter.list(factor.deviceNames))]))
                            .fixedSize(horizontal: false, vertical: true)
                    } icon: {
                        if model.isWorking && !model.steps.emailCodeSent { ProgressView() } else { Image(systemName: "iphone") }
                    }
                } footer: {
                    Text("edupage.twoFactor.app.footer")
                }
            }
            Section {
                if model.steps.emailCodeSent {
                    TextField(text: $model.code, prompt: Text("edupage.twoFactor.code.prompt")) { Text("edupage.twoFactor.code") }
                        .textContentType(.oneTimeCode)
                        .keyboardType(.numberPad)
                    Button {
                        let code = model.code
                        model.code = ""
                        model.run(from: page) { try await $0.confirm(code: code) }
                    } label: {
                        Text("edupage.twoFactor.confirm")
                    }
                    .disabled(model.code.isEmpty || model.isWorking)
                } else {
                    Button {
                        // The tap stops the waiting for the EduPage app (one operation at a time): it goes on in this one.
                        model.run(from: page) { [model] in
                            if try await $0.sendEmailCode() != nil {
                                model.problemKey = "edupage.twoFactor.wait"   // EduPage asks to wait: the user taps again later
                                if $0.waitsForApp { try await $0.waitForConfirmation() }   // meanwhile the app may still confirm
                            }
                        }
                    } label: {
                        Text("edupage.twoFactor.email")
                    }
                    .disabled(model.isWorking && model.steps.emailCodeSent)
                }
            } footer: {
                if let email = factor.email {
                    Text(verbatim: app.renderer.format(key: "edupage.twoFactor.email.footer", arguments: [.text(email)]))
                }
            }
        }
        .navigationTitle(Text("edupage.twoFactor.title"))
        .task(id: factor) {
            // Waits for the confirmation in the EduPage app while this page is open (every 3 s, at most 5 minutes).
            guard model.steps.waitsForApp, !model.steps.emailCodeSent else { return }
            let polling = model.run(from: page) { try await $0.waitForConfirmation() }
            // Leaving the page (Back) stops the polling.
            await withTaskCancellationHandler { await polling.value } onCancel: { polling.cancel() }
        }
    }
}

private struct EduPageAccountPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?

    var body: some View {
        List(model.steps.flow.accounts, id: \.self) { account in
            Button {
                model.run(from: page) { try await $0.chooseAccount(account) }
            } label: {
                VStack(alignment: .leading, spacing: 2) {
                    Text(verbatim: [account.firstName, account.lastName].filter { !$0.isEmpty }.joined(separator: " "))
                        .foregroundStyle(Color.primary)
                    Text(verbatim: account.school.host).font(.subheadline).foregroundStyle(.secondary)
                }
            }
            .disabled(model.isWorking)
        }
        .navigationTitle(Text("edupage.account.title"))
    }
}

private struct EduPagePartsPage: View {
    @Bindable var model: EduPageConnectModel
    let page: EduPageFlow.Step?

    var body: some View {
        Form {
            Section {
                EduPagePartToggles(parts: $model.steps.flow.parts, signedIn: true, isParent: model.steps.isParent)
            } header: {
                EduPageBetaLabel("edupage.parts.title")
            } footer: {
                Text(model.steps.isParent ? "edupage.parts.parent.footer" : "edupage.parts.footer")
            }
        }
        .navigationTitle(Text("edupage.parts.title"))
        .mainAction("edupage.continue", isWorking: model.isWorking) {
            model.run(from: page) { [today = model.today] in try await $0.confirmParts(today: today) }
        }
    }
}

// MARK: - Shared pieces

/// The one main action of a page: the prominent button in the bottom bar (above the keyboard when it is open), as on the preview;
/// the system greys it out when disabled, and a spinner shows inside while the step runs.
struct MainAction: ViewModifier {
    let title: LocalizedStringKey
    let isWorking: Bool
    let isEnabled: Bool
    let action: () -> Void

    func body(content: Content) -> some View {
        content.safeAreaInset(edge: .bottom) {
            EduPageMainButton(isEnabled: isEnabled && !isWorking, action: action) {
                HStack(spacing: 8) {
                    if isWorking { ProgressView() }
                    Text(title)
                }
            }
            .padding(.horizontal, 16)
            .padding(.vertical, 12)
            .background(.bar)
        }
    }
}

/// The prominent button of the sheet (main action, Add): the system style while it can be tapped; disabled, an own look with
/// fixed colours, because the system's dimmed prominent style left a white label on a near-white fill (unreadable, light and
/// dark). `UndimmedStyle` instead of `.plain`: that one fades a disabled label to half (measured 2:1 on screenshots).
struct EduPageMainButton<Title: View>: View {
    let isEnabled: Bool
    let action: () -> Void
    @ViewBuilder let label: () -> Title

    var body: some View {
        if isEnabled {
            Button(action: action) {
                label().frame(maxWidth: .infinity, minHeight: 44).onInkLabel()
            }
            .buttonStyle(.borderedProminent)
        } else {
            Button(action: action) {
                label()
                    .foregroundStyle(Color.pencil)
                    .tint(Color.pencil)
                    .frame(maxWidth: .infinity, minHeight: 44)
                    .padding(.vertical, 3)
                    .background(Color(uiColor: .tertiarySystemFill), in: .capsule)
                    .overlay { Capsule().strokeBorder(Color.pencil.opacity(0.45), lineWidth: 1) }
            }
            .buttonStyle(UndimmedStyle())
            .disabled(true)
        }
    }

    private struct UndimmedStyle: ButtonStyle {
        func makeBody(configuration: Configuration) -> some View { configuration.label }
    }
}

extension View {
    func mainAction(_ title: LocalizedStringKey, isWorking: Bool, isEnabled: Bool = true,
                                action: @escaping () -> Void) -> some View {
        modifier(MainAction(title: title, isWorking: isWorking, isEnabled: isEnabled, action: action))
    }
}

/// Timetable (always), Changes, Grades, Homework, Tests and exams; the signed-in ones only with an account (parents: not yet).
struct EduPagePartToggles: View {
    @Binding var parts: Set<EduPageFlow.Part>
    let signedIn: Bool
    let isParent: Bool

    var body: some View {
        ForEach(EduPageFlow.Part.allCases, id: \.self) { part in
            Toggle(isOn: Binding(get: { part == .timetable || parts.contains(part) },
                                 set: { on in if on { parts.insert(part) } else { parts.remove(part) } })) {
                Label { Text(LocalizedStringKey(part.l10nKey)) } icon: { Image(Self.symbol(part)) }
            }
            .disabled(part == .timetable || (Self.needsSignIn(part) && (!signedIn || isParent)))
        }
    }

    static func needsSignIn(_ part: EduPageFlow.Part) -> Bool { part == .grades || part == .homework || part == .exams }

    static func symbol(_ part: EduPageFlow.Part) -> AppSymbol {
        switch part {
        case .timetable: .time
        case .changes: .changed
        case .grades: .grade
        case .homework: .task
        case .exams: .exam
        }
    }
}

/// A title with the small "Beta" mark: everything behind the sign-in has never met a real account (SCHOOL_SYNC SS-2).
struct EduPageBetaLabel: View {
    private let title: Text

    init(_ key: LocalizedStringKey) { title = Text(key) }
    init(verbatim: String) { title = Text(verbatim: verbatim) }

    var body: some View {
        HStack(spacing: 6) {
            title
            Text("edupage.beta")
                .font(.caption2.weight(.semibold))
                .padding(.horizontal, 6)
                .padding(.vertical, 2)
                .background(Capsule().fill(Color.secondary.opacity(0.18)))
                .foregroundStyle(.secondary)
        }
    }
}

private struct PrivacyCover: ViewModifier {
    @Environment(\.scenePhase) private var phase

    func body(content: Content) -> some View {
        content.overlay {
            if phase != .active { Rectangle().fill(.background).ignoresSafeArea() }
        }
    }
}

extension View {
    /// S21: hidden in the app switcher while the scene is not active.
    func privacyCover() -> some View { modifier(PrivacyCover()) }
}
