// The review screen of the photo import (Phase 9 I2, PHASE9_PLAN decision 5). State: TimetableUI `ImportReview`
// (pure, Linux-tested); this file only renders it and forwards taps.
//   iPhone        segmented Image / Timetable switch; iPad and wide windows: both side by side. At accessibility
//                 text sizes the switch is a menu (`adaptiveSegmentedPicker`), which shows only the choice, so the
//                 "Show" label is shown above it (QA fix after Phase 10).
//   Image         the picture, zoomable (pinch, double tap, VoiceOver zoom), uncertain cells outlined.
//   Timetable     name · counts ("32 lessons", "12 subjects", "3 need checking") · notices · Questions (one-tap
//                 answers) · the grid (days as rows, periods across, spans; uncertain cells outlined with a symbol) ·
//                 "Needs checking" with the reason per lesson · the bell schedule. At accessibility text sizes the grid
//                 becomes a list per day.
//   Edit          tap a cell → ImportLessonEditor (fields, "Apply to all identical cells", Looks Right, Remove).
//   Approve       builds the payload (`ImportReview.approve`) and pushes the share import preview: Add as New Timetable
//                 (default) or Replace with confirmation and an automatic backup (ShareImportPreview). Nothing is
//                 saved before that tap.
// Field rule: a lesson field without a value is absent (no placeholders or dashes).
// HIG: segmented-controls.md, lists-and-tables.md, generative-ai.md (show uncertainty, let people correct),
//      accessibility.md, writing.md.
import SwiftUI
import TimetableCore
import TimetableUI

struct ImportReviewScreen: View {
    @Bindable var flow: PhotoImportModel
    let profile: UserProfile?
    /// Called after the import was saved (`true`).
    let onFinish: (Bool) -> Void

    enum Pane: Hashable { case image, timetable }

    @Environment(AppModel.self) private var model
    @Environment(\.horizontalSizeClass) private var sizeClass
    @Environment(\.dynamicTypeSize) private var dynamicTypeSize
    @State private var pane: Pane = .timetable
    @State private var editing: EditTarget?
    @State private var resolved: ResolvedShare?
    @State private var showsPreview = false
    @State private var problem: String?

    struct EditTarget: Identifiable, Hashable { let id: Int }

    var body: some View {
        Group {
            if let review = flow.review {
                layout(review)
                    .safeAreaInset(edge: .bottom) { approveBar(review) }
            }
        }
        .sheet(item: $editing, onDismiss: dropEmptyLessons) { target in
            if let review = flow.review, let lesson = review.lesson(target.id) {
                ImportLessonEditor(lesson: lesson, periods: review.candidate.isTimed ? [] : review.periods,
                                   identicalCount: review.identicalLessonIDs(to: target.id).count) { change in
                    apply(change, to: target.id)
                }
            }
        }
        .navigationDestination(isPresented: $showsPreview) {
            if let resolved {
                ShareImportPreview(resolved: resolved, profile: profile, onFinish: onFinish)
                    .navigationTitle(Text("import.approve.title"))
                    .navigationBarTitleDisplayMode(.inline)
            }
        }
        .alert(Text("import.error.title"), isPresented: Binding(get: { problem != nil }, set: { if !$0 { problem = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let problem { Text(verbatim: problem) }
        }
    }

    @ViewBuilder private func layout(_ review: ImportReview) -> some View {
        if sizeClass == .regular {
            HStack(spacing: 0) {
                imagePane(review)
                Divider()
                ImportReviewList(review: review, flow: flow, edit: edit)
            }
        } else {
            VStack(spacing: 0) {
                paneSwitch
                    .padding(.horizontal, 16)
                    .padding(.vertical, 8)
                switch pane {
                case .image: imagePane(review)
                case .timetable: ImportReviewList(review: review, flow: flow, edit: edit)
                }
            }
        }
    }

    /// The Image / Timetable switch. Outside a Form the menu fallback at accessibility sizes hides the picker's label,
    /// so the same word is shown above it (hidden from VoiceOver: the picker already reads it as its label).
    @ViewBuilder private var paneSwitch: some View {
        let picker = Picker(selection: $pane) {
            Text("import.review.pane.image").tag(Pane.image)
            Text("import.review.pane.timetable").tag(Pane.timetable)
        } label: {
            Text("import.review.pane")
        }
        .adaptiveSegmentedPicker()
        if AdaptiveLayout.isStacked(dynamicTypeSize) {
            VStack(alignment: .leading, spacing: 4) {
                Text("import.review.pane")
                    .font(.subheadline)
                    .foregroundStyle(.secondary)
                    .accessibilityHidden(true)
                picker
            }
            .frame(maxWidth: .infinity, alignment: .leading)
        } else {
            picker
        }
    }

    @ViewBuilder private func imagePane(_ review: ImportReview) -> some View {
        if let image = flow.image {
            ZoomableImportImage(image: image, highlights: highlights(review))
        } else {
            ContentUnavailableView { Label { Text("import.review.noImage") } icon: { Image(systemName: "photo") } }
        }
    }

    /// Boxes of the cells that still need checking (top-left normalised).
    private func highlights(_ review: ImportReview) -> [TimetableCore.NormalizedRect] {
        review.lessons.filter(\.needsReview).compactMap(\.box)
    }

    private func approveBar(_ review: ImportReview) -> some View {
        Button(action: approve) {
            Text("import.review.approve")
                .frame(maxWidth: .infinity, minHeight: 44)
                .onInkLabel()
        }
        .buttonStyle(.borderedProminent)
        .disabled(review.lessons.isEmpty || review.timetableName.trimmingCharacters(in: .whitespaces).isEmpty
                  || (review.candidate.weekCycleLength != nil && flow.weekAIsThisWeek == nil) || model.isReadOnly)
        .padding(.horizontal, 16)
        .padding(.vertical, 12)
        .background(.bar)
    }

    // MARK: Actions

    private func edit(_ id: Int) { editing = EditTarget(id: id) }

    /// An added lesson that was never given a subject goes away again.
    private func dropEmptyLessons() {
        for lesson in flow.review?.lessons ?? [] where lesson.subject.isEmpty { flow.review?.removeLesson(lesson.id) }
    }

    private func apply(_ change: ImportLessonEditor.Change, to id: Int) {
        switch change {
        case .values(let values, let applyToIdentical):
            for (field, value) in values {
                flow.review?.setValue(value, field: field, lesson: id, applyToIdentical: applyToIdentical)
            }
        case .slot(let day, let period, let span):
            flow.review?.move(lesson: id, day: day, period: period, span: span)
        case .times(let day, let start, let end):
            flow.review?.move(lesson: id, day: day, start: start, end: end)
        case .confirm(let applyToIdentical):
            flow.review?.confirm(lesson: id, applyToIdentical: applyToIdentical)
        case .remove(let applyToIdentical):
            flow.review?.removeLesson(id, applyToIdentical: applyToIdentical)
        }
    }

    private func approve() {
        guard let review = flow.review,
              review.candidate.weekCycleLength == nil || flow.weekAIsThisWeek != nil else { return }   // QA: A/B gate
        do throws(ShareError) {
            var payload = try review.approve(bellScheduleName: model.renderer.string(forKey: "import.review.bellScheduleName"))
            // A/B weeks: the core anchors them on ISO-week parity; the user's answer pins week A to a real week.
            if let length = review.candidate.weekCycleLength, let thisWeek = flow.weekAIsThisWeek {
                payload.timetable.rotation = .weekCycle(WeekCycle(length: length, anchor: .referenceWeek(
                    date: model.today.adding(days: thisWeek ? 0 : 7), cycleWeek: 1)))
            }
            resolved = ResolvedShare(payload: payload,
                                     summary: try ShareImportSummary(payload: payload, context: model.calendarContext))
            showsPreview = true
        } catch {
            problem = model.renderer.string(error.message)
        }
    }
}

// MARK: - The timetable pane

private struct ImportReviewList: View {
    let review: ImportReview
    @Bindable var flow: PhotoImportModel
    let edit: (Int) -> Void

    @Environment(AppModel.self) private var model
    @Environment(\.dynamicTypeSize) private var typeSize
    @Environment(\.accessibilityReduceMotion) private var reduceMotion

    var body: some View {
        ScrollViewReader { proxy in
            list.onAppear {
                guard let anchor = flow.initialAnchor else { return }
                flow.initialAnchor = nil
                proxy.scrollTo(anchor, anchor: .top)
            }
        }
    }

    private var addButton: some View {
        Button {
            if let id = flow.review?.addLesson() { edit(id) }
        } label: {
            Label { Text("timetable.options.addLesson") } icon: { Image(systemName: "plus") }
        }
        .frame(minHeight: 44)
    }

    private var list: some View {
        List {
            Section {
                TextField(text: Binding(get: { flow.review?.timetableName ?? "" },
                                        // wraps at large text sizes; a name stays one line
                                        set: { flow.review?.timetableName = $0.replacingOccurrences(of: "\n", with: "") }),
                          axis: .vertical) {
                    Text("import.review.name")
                }
                .font(.title3.weight(.semibold))
                .submitLabel(.done)
                ImportCountsRows(counts: review.counts)
            } footer: {
                if flow.usedAppleIntelligence {
                    Label { Text("import.capture.ai") } icon: { Image(systemName: "sparkles") }
                }
            }

            if !review.notices.isEmpty {
                Section {
                    ForEach(review.notices, id: \.self) { notice in
                        Label { Text(LocalizedStringKey(notice.l10nKey)) } icon: { Image(AppSymbol.info) }
                    }
                }
            }

            let questions = review.questions
            if !questions.isEmpty || review.candidate.weekCycleLength != nil {
                Section {
                    if review.candidate.weekCycleLength != nil { ImportWeekAQuestion(answer: $flow.weekAIsThisWeek) }
                    ForEach(questions) { question in
                        ImportQuestionRow(question: question) { option in
                            withAnimation(reduceMotion ? nil : .default) { flow.review?.answer(question.id, with: option) }
                        }
                    }
                } header: {
                    Text("import.review.questions")
                }
            }

            if typeSize.isAccessibilitySize {
                ImportDayLists(review: review, edit: edit)
                Section { addButton }
            } else {
                Section {
                    ImportReviewGrid(review: review, edit: edit)
                        .listRowInsets(EdgeInsets())
                        .id("grid")
                    addButton
                } header: {
                    Text("import.review.grid")
                } footer: {
                    Text("import.review.grid.footer")
                }
            }

            let flagged = review.lessons.filter(\.needsReview)
            if !flagged.isEmpty {
                Section {
                    ForEach(flagged) { lesson in
                        Button { edit(lesson.id) } label: { ImportFlaggedRow(lesson: lesson) }
                            .foregroundStyle(.primary)
                    }
                } header: {
                    Text("import.review.needsChecking")
                }
            }

            if !review.periods.isEmpty, !review.candidate.isTimed {
                Section {
                    ForEach(review.periods) { period in
                        LabeledContent {
                            Text(verbatim: model.formatter.timeRange(period.start, period.end)).monospacedDigit()
                        } label: {
                            Text(verbatim: period.number.formatted(.number.locale(model.formatter.locale)))
                        }
                    }
                } header: {
                    Text("import.review.bellSchedule")
                } footer: {
                    Text("import.review.bellSchedule.footer")
                }
            }
        }
    }
}
