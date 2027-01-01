// The Exams tab (stage B2; PRODUCT.md "Exams"): Upcoming (the next exam as a big countdown card, then exam periods
// and weeks) and History (past or completed exams, with "mark done"), an empty state, and "+" for the editor.
// Tapping an exam pushes the detail; the same detail is the notification deep-link sheet (`exams.detail`).
// Keep the type name and the no-argument use `ExamsRootView()` (app shell, `exams` route).
// Logic: Packages/TimetableUI/Sources/TimetableUI/Exams/ExamListModel.swift (Linux-tested).
// APIs: NavigationStack, navigationDestination(for:destination:), List, Section(content:header:), Picker with
//   .segmented style, NavigationLink(value:label:), swipeActions, ContentUnavailableView(label:description:actions:),
//   sheet(item:content:), ToolbarItem(placement: .primaryAction), listRowBackground, listRowInsets.
import SwiftUI
import TimetableCore
import TimetableUI

/// The two views of the tab.
enum ExamSegment: String, CaseIterable, Identifiable {
    case upcoming, history
    var id: String { rawValue }
    var titleKey: LocalizedStringKey {
        switch self {
        case .upcoming: return "exams.segment.upcoming"
        case .history: return "exams.segment.history"
        }
    }
}

/// What the editor sheet opens.
enum ExamEditorTarget: Identifiable, Hashable {
    case new
    case existing(Exam.ID)

    var id: String {
        switch self {
        case .new: return "new"
        case .existing(let id): return id.uuidString
        }
    }
}

/// What the tab pushes (in the split layout: the detail column's stack).
enum ExamsPage: Hashable {
    case exam(Exam.ID)
    case grades
    case gradeSubject(Subject.ID, GradePeriod)
}

/// The tab's sheets.
enum ExamsSheet: Identifiable, Hashable {
    case exam(ExamEditorTarget)
    case grade(GradeEditorTarget)
    case plan(Exam.ID)
    /// The subject editor (credits on the grade subject page).
    case subject(Subject.ID)

    var id: Self { self }
}

struct ExamsSheetView: View {
    let sheet: ExamsSheet

    var body: some View {
        switch sheet {
        case .exam(let target): ExamEditorView(target: target)
        case .grade(let target): GradeEditorView(target: target)
        case .plan(let id): StudyPlanSheet(examID: id)
        case .subject(let id): SubjectEditorView(subjectID: id)
        }
    }
}

struct ExamsRootView: View {
    private let initialSegment: ExamSegment
    private let initialPath: [ExamsPage]
    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.layoutWidth) private var layoutWidth
    @Environment(\.layoutContainerWidth) private var containerWidth
    /// `nil` = not chosen by the user yet → `initialSegment` (no `State(initialValue:)` in initialisers).
    @State private var chosenSegment: ExamSegment?
    @State private var sheet: ExamsSheet?
    /// The pushed pages (the featured card pushes by appending; rows use value links). In the split layout the same
    /// path is the detail column's stack (a sidebar link replaces it).
    @State private var path: [ExamsPage] = []
    @State private var didSelectInitial = false

    /// `initialPath`: pages to open on appearing (screenshot routes).
    init(initialSegment: ExamSegment = .upcoming, initialPath: [ExamsPage] = []) {
        self.initialSegment = initialSegment
        self.initialPath = initialPath
    }

    private var segment: ExamSegment { chosenSegment ?? initialSegment }
    private var segmentBinding: Binding<ExamSegment> {
        Binding(get: { segment }, set: { chosenSegment = $0 })
    }

    private var listModel: ExamListModel? {
        model.database.map { ExamListModel.make(database: $0, today: model.today, context: model.calendarContext) }
    }

    var body: some View {
        Group {
            if layoutWidth.showsSplit {
                // Adaptive layout: the list beside the open exam. The same `path` drives both layouts, so a resize keeps
                // the open exam (pushed when narrow, in the detail column when wide).
                NavigationSplitView {
                    list
                        .listColumnWidth()
                } detail: {
                    NavigationStack(path: $path) {
                        ContentUnavailableView {
                            Label { Text("exams.split.placeholder") } icon: { Image(systemName: "graduationcap") }
                        }
                        .navigationDestination(for: ExamsPage.self) { page($0) }
                    }
                }
            } else {
                NavigationStack(path: $path) {
                    list.navigationDestination(for: ExamsPage.self) { page($0) }
                }
            }
        }
        // Screenshot routes: once the width is measured (keyed, so the closure sees the measured layout).
        .task(id: containerWidth > 0) {
            guard containerWidth > 0, !didSelectInitial, !initialPath.isEmpty else { return }
            didSelectInitial = true
            path = initialPath
        }
        .sheet(item: $sheet) { ExamsSheetView(sheet: $0) }
        .closesForDeepLink { sheet = nil }   // QA fix Q6: a notification tap needs the screen
    }

    /// The list with its title and toolbar (the stack's root, or the split view's list column).
    private var list: some View {
        content
            .navigationTitle(Text("exams.title"))
            .toolbar {
                ToolbarItem(placement: .primaryAction) {
                    Button { sheet = .exam(.new) } label: {
                        Label { Text("exams.add") } icon: { Image(systemName: "plus") }
                    }
                }
            }
    }

    /// A pushed page, with its sheets presented by this tab (they survive a resize between the two layouts).
    @ViewBuilder
    private func page(_ page: ExamsPage) -> some View {
        switch page {
        case .exam(let id):
            ExamDetailContent(examID: id,
                              pane: DetailPane(close: { path = [] }, edit: { sheet = .exam(.existing(id)) }),
                              present: { sheet = $0 })
        case .grades:
            // In the split view's detail column Grades replaces the placeholder: no Back to an empty page.
            GradesView(present: { sheet = $0 })
                .navigationBarBackButtonHidden(layoutWidth.showsSplit)
        case .gradeSubject(let id, let period):
            GradeSubjectView(subjectID: id, period: period, present: { sheet = $0 })
        }
    }

    /// Opens an exam: replaces the detail column when side by side, else pushes it (unchanged on iPhone).
    private func open(_ id: Exam.ID) {
        if layoutWidth.showsSplit { path = [.exam(id)] } else { path.append(.exam(id)) }
    }

    /// The exam in the detail column stays highlighted (HIG split-views.md › Best practices); nil = default background.
    private func selectionBackground(_ id: Exam.ID) -> Color? {
        layoutWidth.showsSplit && path.last == .exam(id) ? Color(uiColor: .systemGray5) : nil
    }

    /// Always a list: "Grades" is the first row, also without exams.
    private var content: some View {
        List {
            Section {
                GradesLinkRow()
                    .listRowBackground(layoutWidth.showsSplit && path.first == .grades ? Color(uiColor: .systemGray5) : nil)
            }
            if let list = listModel, !list.isEmpty {
                if AdaptiveLayout.isStacked(typeSize) {
                    // Phase 10 screenshot review (iPhone SE, sk, AX-XXXL): the menu fallback of the segmented picker
                    // was clipped at the top and bottom in this tight, background-less row. At accessibility sizes the
                    // two choices are full-width rows instead, which wrap any translation.
                    Section {
                        ForEach(ExamSegment.allCases) { option in
                            Button { segmentBinding.wrappedValue = option } label: {
                                HStack(spacing: 12) {
                                    Text(option.titleKey)
                                        .frame(maxWidth: .infinity, alignment: .leading)
                                    if segment == option {
                                        Image(systemName: "checkmark")
                                            .foregroundStyle(Color.accentColor)
                                            .accessibilityHidden(true)
                                    }
                                }
                                .contentShape(Rectangle())
                            }
                            .foregroundStyle(.primary)
                            .accessibilityAddTraits(segment == option ? .isSelected : [])
                        }
                    } header: {
                        Text("exams.segment.label")
                    }
                } else {
                    Section {
                        Picker(selection: segmentBinding) {
                            ForEach(ExamSegment.allCases) { Text($0.titleKey).tag($0) }
                        } label: {
                            Text("exams.segment.label")
                        }
                        .pickerStyle(.segmented)
                        .listRowBackground(Color.clear)
                        .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                    }
                }
                switch segment {
                case .upcoming: upcoming(list)
                case .history: history(list)
                }
            } else {
                Section {
                    ContentUnavailableView {
                        Label { Text("exams.empty.title") } icon: { Image(systemName: "graduationcap") }
                    } description: {
                        Text("exams.empty.detail")
                    } actions: {
                        Button { sheet = .exam(.new) } label: { Text("exams.add").frame(minHeight: 44).onInkLabel() }
                            .buttonStyle(.borderedProminent)
                    }
                    .listRowBackground(Color.clear)
                }
            }
        }
    }

    // MARK: Upcoming

    @ViewBuilder
    private func upcoming(_ list: ExamListModel) -> some View {
        let texts = ExamTexts(renderer: model.renderer)
        if let next = list.next {
            Section {
                // M24: the whole card is the control, with the chevron inside it. A List's own NavigationLink would put
                // its disclosure chevron outside the card, so the card is a button that pushes the detail.
                Button { open(next.id) } label: {
                    ExamFeaturedCard(row: next, facts: facts(for: next.exam), texts: texts)
                }
                .buttonStyle(.plain)
                .listRowBackground(Color.clear)
                .listRowInsets(EdgeInsets(top: 4, leading: 0, bottom: 4, trailing: 0))
                .swipeActions(edge: .trailing, allowsFullSwipe: false) { doneAction(next) }
            } header: {
                Text("exams.next.title")
            }
            ForEach(list.periods) { period in
                Section {
                    ForEach(period.rows) { upcomingRow($0, texts: texts) }
                } header: {
                    ExamPeriodHeader(section: period, texts: texts)
                }
            }
            ForEach(list.weeks) { week in
                Section {
                    ForEach(week.rows) { upcomingRow($0, texts: texts) }
                } header: {
                    Text(verbatim: texts.weekTitle(week.label))
                }
            }
        } else {
            Section {
                ContentUnavailableView {
                    Label { Text("exams.empty.upcoming.title") } icon: { Image(systemName: "graduationcap") }
                } description: {
                    Text("exams.empty.upcoming.detail")
                }
                .listRowBackground(Color.clear)
            }
        }
    }

    private func upcomingRow(_ row: ExamRow, texts: ExamTexts) -> some View {
        NavigationLink(value: ExamsPage.exam(row.id)) {
            ExamRowView(row: row, facts: facts(for: row.exam), texts: texts)
        }
        .listRowBackground(selectionBackground(row.id))
        .swipeActions(edge: .trailing, allowsFullSwipe: false) { doneAction(row) }
    }

    private func doneAction(_ row: ExamRow) -> some View {
        Button { ExamActions.markDone(row.id, model: model) } label: {
            Label { Text(LocalizedStringKey(ExamActions.completion(of: row.exam, model: model).l10nKey)) } icon: {
                Image(AppSymbol.completed)
            }
        }
        .tint(Color.ink)
    }

    // MARK: History

    @ViewBuilder
    private func history(_ list: ExamListModel) -> some View {
        let texts = ExamTexts(renderer: model.renderer)
        if list.history.isEmpty {
            Section {
                ContentUnavailableView {
                    Label { Text("exams.empty.history.title") } icon: { Image(systemName: "clock.arrow.circlepath") }
                } description: {
                    Text("exams.empty.history.detail")
                }
                .listRowBackground(Color.clear)
            }
        } else {
            Section {
                ForEach(list.history) { row in
                    NavigationLink(value: ExamsPage.exam(row.id)) {
                        ExamRowView(row: row, facts: facts(for: row.exam), texts: texts)
                    }
                    .listRowBackground(selectionBackground(row.id))
                    .swipeActions(edge: .trailing, allowsFullSwipe: false) {
                        if row.exam.isCompleted {
                            Button { ExamActions.reopen(row.id, model: model) } label: {
                                Label { Text("exams.action.markNotDone") } icon: { Image(systemName: "arrow.uturn.backward") }
                            }
                            .tint(Color.secondary)
                        } else {
                            doneAction(row)
                        }
                    }
                }
            }
        }
    }

    private func facts(for exam: Exam) -> ExamFacts {
        let visibility = model.database.map { ExamFacts.visibility(for: exam, in: $0) } ?? .all
        return ExamFacts(exam: exam, visibility: visibility)
    }
}
