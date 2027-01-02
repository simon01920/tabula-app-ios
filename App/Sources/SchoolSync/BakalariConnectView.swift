// The Bakaláři connect sheet (SCHOOL_SYNC_BAKALARI §2–§4): town → school (or its typed address) → class → groups → which week →
// preview → Add or Replace. A public timetable: no sign-in anywhere. One page per `BakalariConnecting.Step`, pushed as the steps
// move on; Back goes to an earlier page and works from there; Cancel on every page stops the running request.
// A school that publishes nothing, needs sign-in, is empty or too large gets a page of its own that says so and offers the photo or
// calendar-file import. Standard Form and List controls (Liquid Glass from the system). Field rule: a row with nothing to show is
// absent. Same look and pieces as the EduPage sheet (MainAction, EduPageMainButton, "How It Works").
// HIG: sheets.md, searching.md, loading.md, privacy.md (say where data goes). APIs: NavigationStack(path:root:),
//   View.navigationDestination(for:destination:), View.searchable(text:prompt:), ContentUnavailableView, View.task(_:).
import SwiftUI
import TimetableCore
import TimetableUI

/// The sheet's state: the pure steps plus what the pages show. One operation at a time; Back or Cancel stops it.
@MainActor
@Observable
final class BakalariConnectModel {
    enum Start {
        case new
        /// Change Class: the connection's school, its class list.
        case changeClass(BakalariConnection)
        /// Groups gone, or Choose Groups: the class stays, the groups are asked again.
        case groups(BakalariConnection)
        /// "Which class are you in now?" answered with `classID`: that class, then the ordinary groups, preview and Add.
        case answer(BakalariConnection, classID: String)
        /// Steps already taken and the pages they reached (DEBUG screenshot routes: the sheet opens settled on its last page).
        case prepared(BakalariConnecting, path: [BakalariConnecting.Step])
    }

    var steps: BakalariConnecting
    var path: [BakalariConnecting.Step] = []
    let root: BakalariConnecting.Step
    let start: Start
    private(set) var isWorking = false
    /// Add or Replace is being applied: swipe-down and Cancel wait until it is done (once it runs it writes at once and cannot
    /// be stopped halfway; Cancel is off meanwhile, so no Cancel ever leaves a connection the user thinks was not made).
    var isConnecting = false
    @ObservationIgnored var connectTask: Task<Void, Never>?
    var problemKey: String?
    var preview: BakalariConnecting.Preview?
    let today: LocalDate
    @ObservationIgnored private var task: Task<Void, Never>?
    @ObservationIgnored private let serialize: (@escaping @MainActor () async -> Void) async -> Void

    private final class Running {
        var steps: BakalariConnecting
        var failed = false
        init(_ steps: BakalariConnecting) { self.steps = steps }
    }

    init(wire: any BakalariWire, today: LocalDate, start: Start,
         serialize: @escaping (@escaping @MainActor () async -> Void) async -> Void = { await $0() }) {
        self.today = today
        self.start = start
        self.serialize = serialize
        switch start {
        case .new:
            steps = BakalariConnecting(wire: wire)
            root = .town
        case .changeClass(let connection):
            steps = BakalariConnecting(wire: wire, school: connection.school, name: connection.schoolName, selection: nil)
            root = .chooseClass
        case .groups(let connection), .answer(let connection, _):
            steps = BakalariConnecting(wire: wire, school: connection.school, name: connection.schoolName, selection: connection.selection)
            root = .chooseClass
        case .prepared(let ready, let path):
            steps = ready
            root = .town
            self.path = path
        }
    }

    /// Runs one step from `page` (`nil` = the first page) and shows the page the steps reach.
    @discardableResult
    func run(from page: BakalariConnecting.Step?, _ operation: @escaping @MainActor (inout BakalariConnecting) async throws -> Void) -> Task<Void, Never> {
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

    /// A step without a request (groups, week, the address page).
    func change(from page: BakalariConnecting.Step?, _ change: (inout BakalariConnecting) -> Void) {
        problemKey = nil
        change(&steps)
        advance(from: page)
    }

    private func advance(from page: BakalariConnecting.Step?) {
        if let error = steps.error, !BakalariConnecting.closing.contains(error) { problemKey = error.l10nKey }
        let reached = steps.step
        if reached == .preview, page != .preview { preview = nil }   // groups or week changed: the preview is made again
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

struct BakalariConnectView: View {
    let onFinish: (EduPageFinish) -> Void
    @Environment(BakalariSync.self) private var sync
    @Environment(AppModel.self) private var appModel
    @State private var model: BakalariConnectModel?
    private let start: BakalariConnectModel.Start
    private let wire: (any BakalariWire)?

    /// `wire` (DEBUG routes): the fixture school.
    init(start: BakalariConnectModel.Start = .new, wire: (any BakalariWire)? = nil,
         onFinish: @escaping (EduPageFinish) -> Void) {
        self.start = start
        self.wire = wire
        self.onFinish = onFinish
    }

    var body: some View {
        Group {
            if let model {
                BakalariConnectStack(model: model, onFinish: onFinish)
            } else {
                ProgressView()
            }
        }
        .task {
            guard model == nil else { return }
            let made = BakalariConnectModel(wire: wire ?? sync.wire, today: appModel.today, start: start) { [sync] in await sync.serialized($0) }
            model = made
            switch start {
            case .new: await made.run(from: nil) { try await $0.loadTowns() }.value
            case .changeClass, .groups: await made.run(from: nil) { [today = made.today] in try await $0.resume(today: today) }.value
            case .answer(_, let id): await made.run(from: nil) { [today = made.today] in try await $0.resume(today: today, classID: id) }.value
            case .prepared: break
            }
        }
    }
}

private struct BakalariConnectStack: View {
    @Bindable var model: BakalariConnectModel
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @Environment(BakalariSync.self) private var sync

    var body: some View {
        NavigationStack(path: $model.path) {
            BakalariPageView(step: model.root, model: model, onFinish: onFinish)
                .navigationDestination(for: BakalariConnecting.Step.self) { BakalariPageView(step: $0, model: model, onFinish: onFinish) }
        }
        .interactiveDismissDisabled(model.isWorking || model.isConnecting)
        .alert(Text("bakalari.name"), isPresented: Binding(get: { model.problemKey != nil }, set: { if !$0 { model.problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let key = model.problemKey { Text(verbatim: app.renderer.string(forKey: key)) }   // examples in it never become links
        }
        .onDisappear { model.cancel() }
        // A much smaller answer of a refresh meanwhile is asked once this sheet is gone (else it would close with it).
        .onAppear { sync.holdsQuestion = true }
        .onDisappear { sync.holdsQuestion = false }
    }
}

/// One page of the sheet, with the shared toolbar.
private struct BakalariPageView: View {
    let step: BakalariConnecting.Step
    @Bindable var model: BakalariConnectModel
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

    private var page: BakalariConnecting.Step? { step == model.root ? nil : step }

    @ViewBuilder private var content: some View {
        switch step {
        case .town: BakalariTownPage(model: model, page: page, onFinish: onFinish)
        case .school: BakalariSchoolPage(model: model, page: page)
        case .address: BakalariAddressPage(model: model, page: page)
        case .chooseClass: BakalariClassPage(model: model, page: page, onFinish: onFinish)
        case .chooseGroups: BakalariGroupsPage(model: model, page: page)
        case .chooseWeek: BakalariWeekPage(model: model, page: page)
        case .preview: BakalariPreviewPage(model: model, page: page, onFinish: onFinish)
        case .problem(let error): BakalariProblemPage(error: error, onFinish: onFinish)
        }
    }
}

// MARK: - Town, school, address

private struct BakalariTownPage: View {
    @Bindable var model: BakalariConnectModel
    let page: BakalariConnecting.Step?
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        List {
            if !model.steps.towns.isEmpty {
                Section {
                    ForEach(model.steps.shownTowns, id: \.name) { town in
                        Button { model.run(from: page) { try await $0.chooseTown(town.name) } } label: {
                            LabeledContent {
                                Text(verbatim: app.renderer.format(key: "bakalari.town.schools", arguments: [.integer(Int64(town.schoolCount))]))
                            } label: {
                                Text(verbatim: town.name).foregroundStyle(Color.primary)
                            }
                        }
                        .disabled(model.isWorking)
                    }
                } header: {
                    Text("bakalari.town.header")
                }
            }
            Section {
                Button { model.change(from: page) { $0.startAddress() } } label: {
                    Label { Text("bakalari.school.typeAddress") } icon: { Image(systemName: "link") }
                }
            } footer: {
                Text("bakalari.school.typeAddress.footer")
            }
            BakalariHowItWorks()
        }
        .overlay {
            if model.steps.towns.isEmpty {
                if model.isWorking {
                    ProgressView().controlSize(.large)
                } else {
                    // The finder did not answer (the alert said why): Try Again, or the address below.
                    Button { model.run(from: page) { try await $0.loadTowns() } } label: { Text("share.sheet.retry") }
                        .buttonStyle(.bordered)
                }
            } else if model.steps.shownTowns.isEmpty {
                ContentUnavailableView.search(text: model.steps.townSearch)
            }
        }
        .searchable(text: $model.steps.townSearch, prompt: Text("bakalari.town.search"))
        .navigationTitle(Text("bakalari.name"))
    }
}

private struct BakalariSchoolPage: View {
    @Bindable var model: BakalariConnectModel
    let page: BakalariConnecting.Step?

    var body: some View {
        List {
            Section {
                ForEach(model.steps.shownSchools, id: \.self) { school in
                    Button { model.run(from: page) { [today = model.today] in try await $0.chooseSchool(school, today: today) } } label: {
                        Text(verbatim: school.name).foregroundStyle(Color.primary).fixedSize(horizontal: false, vertical: true)
                    }
                    .disabled(model.isWorking)
                }
            }
            Section {
                Button { model.change(from: page) { $0.startAddress() } } label: {
                    Label { Text("bakalari.school.typeAddress") } icon: { Image(systemName: "link") }
                }
            } footer: {
                Text("bakalari.school.typeAddress.footer")
            }
        }
        .overlay {
            if model.isWorking { ProgressView().controlSize(.large) }
            else if model.steps.shownSchools.isEmpty { ContentUnavailableView.search(text: model.steps.schoolSearch) }
        }
        .searchable(text: $model.steps.schoolSearch, prompt: Text("bakalari.school.search"))
        .navigationTitle(Text(verbatim: model.steps.town ?? ""))
    }
}

private struct BakalariAddressPage: View {
    @Bindable var model: BakalariConnectModel
    let page: BakalariConnecting.Step?
    @Environment(AppModel.self) private var app
    @FocusState private var focused: Bool

    private var canContinue: Bool { !model.steps.address.trimmingCharacters(in: .whitespaces).isEmpty }

    var body: some View {
        Form {
            Section {
                TextField(text: $model.steps.address, prompt: Text(verbatim: app.renderer.string(forKey: "bakalari.address.prompt"))) {
                    Text("bakalari.address.field")
                }
                .textInputAutocapitalization(.never)
                .autocorrectionDisabled()
                .keyboardType(.URL)
                .textContentType(.URL)
                .submitLabel(.continue)
                .focused($focused)
                .onSubmit(next)
            } header: {
                Text("bakalari.address.field")
            } footer: {
                Text(verbatim: app.renderer.string(forKey: "bakalari.address.footer"))   // verbatim: the example never becomes a link
            }
        }
        .navigationTitle(Text("bakalari.school.typeAddress"))
        .mainAction("edupage.continue", isWorking: model.isWorking, isEnabled: canContinue, action: next)
        .onAppear { if model.steps.address.isEmpty { focused = true } }
    }

    private func next() {
        guard canContinue else { return }
        focused = false
        model.run(from: page) { [today = model.today] in try await $0.openAddress(today: today) }
    }
}

/// Where the data comes from, what is sent, and the not-affiliated line.
private struct BakalariHowItWorks: View {
    @Environment(AppModel.self) private var app

    var body: some View {
        Section {
            DisclosureGroup {
                ForEach(["bakalari.howItWorks.where", "bakalari.howItWorks.privacy", "bakalari.notAffiliated"], id: \.self) { key in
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

// MARK: - Class, groups, week

private struct BakalariClassPage: View {
    @Bindable var model: BakalariConnectModel
    let page: BakalariConnecting.Step?
    let onFinish: (EduPageFinish) -> Void

    var body: some View {
        List(model.steps.shownClasses, id: \.id) { schoolClass in
            Button { model.run(from: page) { [today = model.today] in try await $0.chooseClass(schoolClass.id, today: today) } } label: {
                Text(verbatim: schoolClass.name).foregroundStyle(Color.primary)
            }
            .disabled(model.isWorking)
        }
        .overlay {
            if model.isWorking { ProgressView().controlSize(.large) }
            else if model.steps.classes.isEmpty, model.steps.school != nil, model.steps.error != nil {
                // Change Class / Choose Groups could not read the list (the alert said why): Try Again.
                Button { model.run(from: nil) { [today = model.today] in try await $0.resume(today: today) } } label: { Text("share.sheet.retry") }
                    .buttonStyle(.bordered)
            } else if model.steps.shownClasses.isEmpty, !model.steps.classSearch.isEmpty {
                ContentUnavailableView.search(text: model.steps.classSearch)
            }
        }
        .searchable(text: $model.steps.classSearch, prompt: Text("edupage.class.search"))
        .navigationTitle(Text(verbatim: model.steps.schoolName ?? ""))
    }
}

private struct BakalariGroupsPage: View {
    @Bindable var model: BakalariConnectModel
    let page: BakalariConnecting.Step?
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            ForEach(Array((model.steps.timetable?.divisions ?? []).enumerated()), id: \.offset) { index, division in
                Section {
                    Picker(selection: Binding(get: { model.steps.group(in: division) }, set: { model.steps.setGroup($0, in: division) })) {
                        Text("edupage.groups.none").tag(String?.none)
                        ForEach(division.groups, id: \.self) { Text(verbatim: $0).tag(Optional($0)) }
                    } label: {
                        Text(verbatim: app.formatter.list(division.groups))
                    }
                    .pickerStyle(.inline)
                    .labelsHidden()
                } header: {
                    // What the split is about: its subjects; a split without them gets its number.
                    Text(verbatim: division.subjects.isEmpty
                         ? app.renderer.format(key: "edupage.groups.division", arguments: [.integer(Int64(index + 1))])
                         : app.formatter.list(division.subjects))
                }
            }
            Section { } footer: {
                Text("edupage.groups.footer")
            }
        }
        .navigationTitle(Text(verbatim: model.steps.selection?.className ?? ""))
        .mainAction("edupage.continue", isWorking: model.isWorking) {
            model.change(from: page) { $0.confirmGroups() }
        }
    }
}

private struct BakalariWeekPage: View {
    @Bindable var model: BakalariConnectModel
    let page: BakalariConnecting.Step?
    @State private var week = 1

    var body: some View {
        Form {
            Section {
                Picker(selection: $week) {
                    ForEach(Array(model.steps.weekNames.enumerated()), id: \.offset) { Text(verbatim: $0.element).tag($0.offset + 1) }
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

private struct BakalariPreviewPage: View {
    @Bindable var model: BakalariConnectModel
    let page: BakalariConnecting.Step?
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app
    @Environment(BakalariSync.self) private var sync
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

    @ViewBuilder private func summary(_ preview: BakalariConnecting.Preview) -> some View {
        let snapshot = preview.snapshot
        Section {
            Text(verbatim: snapshot.name)
                .font(.title2.weight(.semibold))
                .fixedSize(horizontal: false, vertical: true)
                .accessibilityAddTraits(.isHeader)
            if let name = model.steps.schoolName {
                LabeledContent { Text(verbatim: name) } label: { Text("calendarLink.connect.from") }
            }
            let groups = model.steps.selection?.groups.values.sorted() ?? []
            if !groups.isEmpty {
                LabeledContent { Text(verbatim: app.formatter.list(groups)) } label: { Text("edupage.groups.title") }
            }
            row("share.preview.lessons", snapshot.timetable?.lessons.count, symbol: .time)
            row("edupage.preview.changes", snapshot.changes?.items.count, symbol: .changed)
        } footer: {
            Text("bakalari.preview.footer")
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
        if preview.leftOut.total > 0 {
            Section {
                Label { Text(verbatim: count("bakalari.preview.leftOut", preview.leftOut.total)) } icon: { Image(AppSymbol.info) }
            } header: {
                Text("share.preview.attention")
            }
        }
        if !snapshot.subjects.isEmpty {
            Section {
                ForEach(snapshot.subjects, id: \.externalID) { Text(verbatim: $0.name) }
            } header: {
                Text(verbatim: count("share.preview.subjects", snapshot.subjects.count))
            } footer: {
                Text("bakalari.notAffiliated")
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

    private func makePreview() {
        do throws(BakalariError) {
            model.preview = try model.steps.preview(today: model.today)
        } catch {
            model.problemKey = error.l10nKey
        }
    }

    private func connect(replacing: Timetable.ID?) {
        guard !model.isConnecting, let snapshot, let school = model.steps.school, let selection = model.steps.selection else { return }
        model.isConnecting = true
        model.connectTask = Task {
            let result = BakalariSync.Connected(school: school, schoolName: model.steps.schoolName ?? school.host, selection: selection,
                                                snapshot: snapshot)
            let key = await sync.connect(result, replacing: replacing)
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

/// Not published, sign-in needed, empty or too large: why, and what the user can do instead.
private struct BakalariProblemPage: View {
    let error: BakalariError
    let onFinish: (EduPageFinish) -> Void
    @Environment(AppModel.self) private var app

    var body: some View {
        Form {
            Section {
                VStack(alignment: .leading, spacing: 8) {
                    Text(LocalizedStringKey(BakalariConnecting.problemTitleKey(error)))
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
                Text("bakalari.notAffiliated")
            }
        }
        .navigationTitle(Text("bakalari.name"))
    }
}
