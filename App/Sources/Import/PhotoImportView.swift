// "Import Timetable" from a photo, scan or PDF (Phase 9 I2; entry points: onboarding, the timetables manager, the
// Timetable ⋯ menu, Settings › Import). One sheet, one NavigationStack:
//   capture → (PDF page) → processing → review → Approve → ShareImportPreview (Add as New / Replace with backup)
//   capture → calendar file or link → ShareImportPreview (STUDENT_TOOLS.md §4, CalendarImport.swift)
//   capture → calendar link → Keep Up to Date → CalendarLinkConnectView (CALENDAR_LINKS.md §2)
// Presenters (document camera, photo picker, file importer, alerts) hang on the stack, never on a Form Section
// (RISKS #99). While the review holds edits, swipe-to-dismiss is off and a deep link waits (`protectsUnsavedWork`).
// HIG: sheets.md, privacy.md (camera asked in context; the picker and Files need no permission), generative-ai.md
// ("Uses Apple Intelligence on this iPhone" only when it is really used), loading.md.
// APIs: View.photosPicker(isPresented:selection:matching:), PhotosPickerItem.loadTransferable(type: Data.self),
//   View.fileImporter(isPresented:allowedContentTypes:onCompletion:), View.fullScreenCover(isPresented:),
//   AVCaptureDevice.authorizationStatus(for: .video).
// Phase 10 WP3 (P10): the picked file is read and inspected off the main actor (`PhotoImportModel.open(file:)`); a
// spinner covers the capture choices meanwhile, and Cancel or closing the sheet stops it.
import AVFoundation
import PhotosUI
import SwiftUI
import TimetableCore
import TimetableUI
import UniformTypeIdentifiers

struct PhotoImportView: View {
    /// Set when importing from onboarding: the school type chosen there.
    let profile: UserProfile?

    @Environment(AppModel.self) private var model
    @Environment(AppNavigation.self) private var navigation
    @Environment(CalendarLinkSync.self) private var calendarLinks
    @Environment(EduPageSync.self) private var edupage
    /// One EduPage connection per device: with one, EduPage here leads to Settings instead of replacing it (M3).
    @State private var edupageConnected = false
    @Environment(BakalariSync.self) private var bakalari
    /// One Bakaláři connection per device, as EduPage: with one, Bakaláři here leads to Settings.
    @State private var bakalariConnected = false
    @State private var connectingBakalari = false
    @Environment(RozkladSync.self) private var rozklad
    /// One ПС-Розклад connection per device, as Bakaláři: with one, ПС-Розклад here leads to Settings.
    @State private var rozkladConnected = false
    @State private var connectingRozklad = false
    @Environment(OptivumSync.self) private var optivum
    /// One Optivum connection per device, as ПС-Розклад: with one, Optivum here leads to Settings.
    @State private var optivumConnected = false
    @State private var connectingOptivum = false
    /// The Optivum sheet found an EduPage address: the EduPage sheet opens with it once that sheet is gone.
    @State private var eduPageAfterOptivum: String?
    @State private var eduPageStart = EduPageConnectModel.Start.new
    @Environment(\.dismiss) private var dismiss
    @Environment(\.openURL) private var openURL
    @State private var flow: PhotoImportModel
    @State private var scanning = false
    @State private var choosingPhoto = false
    @State private var photoItem: PhotosPickerItem?
    @State private var choosingFile = false
    @State private var cameraDenied = false
    /// The one file importer picks a calendar instead of a picture (two importers on a view would replace each other).
    @State private var choosesCalendar = false
    /// The pages pushed on top of `content`. A path, not `navigationDestination(isPresented:)`: that one sometimes rebuilt the
    /// link page in a loop when it was pushed, and the app froze until the loop ended (ENVIRONMENT §44).
    @State private var path: [Page]
    /// "Keep Up to Date" of a calendar link (CALENDAR_LINKS.md §2): off by default, on when opened from School Connection.
    @State private var keepUpToDate: Bool
    /// The EduPage sheet (SCHOOL_SYNC §6.1); only with a database (not in onboarding: the sync writes into one).
    @State private var connectingEduPage = false

    private enum Page: Hashable { case calendarLink }

    /// `flow` and `enteringLink` let the screenshot routes start in a later stage.
    init(profile: UserProfile? = nil, flow: PhotoImportModel = PhotoImportModel(), enteringLink: Bool = false, keepsUpToDate: Bool = false) {
        self.profile = profile
        _keepUpToDate = State(initialValue: keepsUpToDate)
        _path = State(initialValue: enteringLink ? [.calendarLink] : [])
        _flow = State(initialValue: flow)
    }

    var body: some View {
        NavigationStack(path: $path) {
            content
                .navigationTitle(Text(title))
                .navigationBarTitleDisplayMode(.inline)
                .toolbar {
                    ToolbarItem(placement: .cancellationAction) {
                        Button {
                            if flow.stage == .processing {
                                flow.cancel()
                            } else {
                                if flow.isOpeningFile { flow.cancel() }
                                dismiss()
                            }
                        } label: { Text("editor.common.cancel") }
                    }
                }
                .navigationDestination(for: Page.self) { _ in
                    CalendarLinkView(isLoading: flow.isOpeningFile) { link in
                        switch link {
                        case .success(let url): flow.open(calendar: .link(url), options: .init(model: model))
                        case .failure(let problem): flow.problemKey = problem.l10nKey
                        }
                    }
                    .onDisappear { if flow.isOpeningFile { flow.cancel() } }   // Back stops the download
                }
        }
        .onChange(of: flow.stage) { _, stage in if stage == .calendar { path = [] } }
        .interactiveDismissDisabled(flow.stage == .review || flow.stage == .processing)
        .onDisappear {   // QA: a deep link closing the sheet stops Vision (and a file still being read)
            if flow.stage == .processing || flow.isOpeningFile { flow.cancel() }
        }
        .protectsUnsavedWork(flow.stage == .review)
        .fullScreenCover(isPresented: $scanning) {
            DocumentCameraView { image in
                scanning = false
                start(.image(image))
            } onCancel: { failed in
                scanning = false
                if failed { flow.problemKey = "import.error.camera" }
            }
            .ignoresSafeArea()
        }
        .alert(Text("edupage.import.connected.title"), isPresented: $edupageConnected) {
            Button {
                navigation.selectedTab = .settings
                dismiss()
            } label: { Text("edupage.import.connected.open") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("edupage.import.connected.message")
        }
        .alert(Text("bakalari.import.connected.title"), isPresented: $bakalariConnected) {
            Button {
                navigation.selectedTab = .settings
                dismiss()
            } label: { Text("edupage.import.connected.open") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("bakalari.import.connected.message")
        }
        .alert(Text("rozklad.import.connected.title"), isPresented: $rozkladConnected) {
            Button {
                navigation.selectedTab = .settings
                dismiss()
            } label: { Text("edupage.import.connected.open") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("rozklad.import.connected.message")
        }
        .alert(Text("optivum.import.connected.title"), isPresented: $optivumConnected) {
            Button {
                navigation.selectedTab = .settings
                dismiss()
            } label: { Text("edupage.import.connected.open") }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("optivum.import.connected.message")
        }
        .sheet(isPresented: $connectingOptivum, onDismiss: {
            if let host = eduPageAfterOptivum {
                eduPageAfterOptivum = nil
                eduPageStart = .school(host)
                connectingEduPage = true
            }
        }) {
            OptivumConnectView { result in
                connectingOptivum = false
                if case .eduPageInstead(let host) = result { eduPageAfterOptivum = host }
                if result == .connected { finish(imported: true) }   // "Import instead" comes back to these choices
            }
        }
        .sheet(isPresented: $connectingRozklad) {
            RozkladConnectView { result in
                connectingRozklad = false
                if result == .connected { finish(imported: true) }   // "Import instead" comes back to these choices
            }
        }
        .sheet(isPresented: $connectingBakalari) {
            BakalariConnectView { result in
                connectingBakalari = false
                if result == .connected { finish(imported: true) }   // "Import instead" comes back to these choices
            }
        }
        .sheet(isPresented: $connectingEduPage) {
            EduPageConnectView(start: eduPageStart) { result in
                connectingEduPage = false
                eduPageStart = .new
                if result == .connected { finish(imported: true) }   // "Photo instead" comes back to these choices
            }
        }
        .photosPicker(isPresented: $choosingPhoto, selection: $photoItem, matching: .images)
        .onChange(of: photoItem) { _, item in
            guard let item else { return }
            photoItem = nil
            Task {
                guard let data = try? await item.loadTransferable(type: Data.self) else {
                    flow.problemKey = "import.error.unreadable"
                    return
                }
                start(.imageData(data))
            }
        }
        .fileImporter(isPresented: $choosingFile, allowedContentTypes: choosesCalendar ? Self.calendarTypes : [.image, .pdf]) { result in
            switch result {
            case .success(let url) where choosesCalendar:
                flow.open(calendar: .file(url), options: .init(model: model))
            case .success(let url):
                let isPDF = UTType(filenameExtension: url.pathExtension)?.conforms(to: .pdf) == true
                flow.open(file: url, isPDF: isPDF, knownSubjects: knownSubjects, defaultName: defaultName)
            case .failure:
                flow.problemKey = choosesCalendar ? ICSImportError.damaged.l10nKey : "import.error.unreadable"
            }
        }
        .alert(Text("import.error.title"), isPresented: Binding(get: { flow.problemKey != nil },
                                                                set: { if !$0 { flow.problemKey = nil } })) {
            Button { } label: { Text("editor.warnings.ok") }
        } message: {
            if let key = flow.problemKey { Text(LocalizedStringKey(key)) }
        }
        .alert(Text("share.import.camera.title"), isPresented: $cameraDenied) {
            Button { if let url = URL(string: UIApplication.openSettingsURLString) { openURL(url) } } label: {
                Text("health.action.openSettings")
            }
            Button(role: .cancel) { } label: { Text("editor.common.cancel") }
        } message: {
            Text("import.camera.denied")
        }
    }

    /// `.ics`; its type conforms to `.calendarEvent`, which also covers other calendar exports.
    private static let calendarTypes = [UTType(filenameExtension: "ics"), .calendarEvent].compactMap(\.self)

    private func chooseFile(calendar: Bool) {
        choosesCalendar = calendar
        choosingFile = true
    }

    private var title: LocalizedStringKey {
        switch flow.stage {
        case .capture: return "import.capture.title"
        case .choosingPage: return "import.pdf.pages.title"
        case .processing: return "import.processing.title"
        case .review: return "import.review.title"
        case .calendar: return "import.approve.title"
        }
    }

    @ViewBuilder private var content: some View {
        switch flow.stage {
        case .capture:
            ImportCaptureChoices(scan: scan, choosePhoto: { choosingPhoto = true }, chooseFile: { chooseFile(calendar: false) },
                                 chooseCalendar: { chooseFile(calendar: true) }, enterLink: { path = [.calendarLink] },
                                 connectEduPage: model.database == nil ? nil : {
                                     if edupage.connection == nil { eduPageStart = .new; connectingEduPage = true } else { edupageConnected = true }
                                 },
                                 connectBakalari: model.database == nil ? nil : {
                                     if bakalari.connection == nil { connectingBakalari = true } else { bakalariConnected = true }
                                 },
                                 connectRozklad: model.database == nil ? nil : {
                                     if rozklad.connection == nil { connectingRozklad = true } else { rozkladConnected = true }
                                 },
                                 connectOptivum: model.database == nil ? nil : {
                                     if optivum.connection == nil { connectingOptivum = true } else { optivumConnected = true }
                                 }) {
                #if DEBUG
                ImportSampleSection { start(.image($0)) }
                #endif
            }
            .disabled(flow.isOpeningFile)
            .overlay { if flow.isOpeningFile { ProgressView().controlSize(.large) } }
        case .choosingPage(let data, let pageCount):
            ImportPDFPagePicker(data: data, pageCount: pageCount) { page in
                start(.pdf(data, page: page))
            } onBack: {
                flow.stage = .capture
            }
        case .processing:
            ImportProcessingView(image: flow.image, step: flow.step, usesAppleIntelligence: flow.usedAppleIntelligence)
        case .review:
            ImportReviewScreen(flow: flow, profile: profile, onFinish: finish)
        case .calendar:
            if let calendar = flow.calendar {
                // Keeping a link needs a database (not in onboarding) and no other link connection.
                let canKeep = calendar.link != nil && model.database != nil && calendarLinks.connection == nil
                if canKeep, keepUpToDate, let link = calendar.link {
                    CalendarLinkConnectView(link: link, name: calendar.resolved.summary.name, keepUpToDate: $keepUpToDate, onFinish: finish)
                } else {
                    CalendarImportPreview(calendar: calendar, flow: flow, keepUpToDate: canKeep ? $keepUpToDate : nil, profile: profile,
                                          onFinish: finish)
                }
            }
        }
    }

    // MARK: Actions

    private func finish(imported: Bool) {
        if imported { navigation.selectedTab = .timetable }
        dismiss()
    }

    private func scan() {
        switch AVCaptureDevice.authorizationStatus(for: .video) {
        case .denied, .restricted: cameraDenied = true
        default: scanning = true   // .notDetermined: the document camera asks
        }
    }

    private func start(_ source: PhotoImportModel.Source) {
        flow.start(source, knownSubjects: knownSubjects, defaultName: defaultName)
    }

    private var knownSubjects: [String] {
        guard let database = model.database else { return [] }
        return database.subjects.filter { !$0.isDeleted }.map(\.name)
    }

    private var defaultName: String { model.renderer.string(forKey: "import.review.defaultName") }
}

// MARK: - Capture choices

/// The first screen: what the import does, the three picture sources and the calendar.
private struct ImportCaptureChoices<Extra: View>: View {
    let scan: () -> Void
    let choosePhoto: () -> Void
    let chooseFile: () -> Void
    let chooseCalendar: () -> Void
    let enterLink: () -> Void
    /// `nil` hides the School System section.
    let connectEduPage: (() -> Void)?
    /// Shown with EduPage (both `nil` without a database).
    let connectBakalari: (() -> Void)?
    /// Shown with EduPage (`nil` without a database).
    let connectRozklad: (() -> Void)?
    /// Shown with EduPage (`nil` without a database).
    let connectOptivum: (() -> Void)?
    @ViewBuilder let extra: Extra
    @State private var aiStatus = AppleIntelligenceStatus.current
    @Environment(\.dynamicTypeSize) private var typeSize

    var body: some View {
        Form {
            // At accessibility sizes the sources come first: the intro alone would fill the screen.
            if typeSize.isAccessibilitySize { sources; school; calendar; intro } else { intro; sources; school; calendar }
            extra
        }
    }

    private var intro: some View {
        Section {
            VStack(spacing: 12) {
                Image(systemName: "tablecells")
                    .font(.system(size: 44, weight: .regular))
                    .foregroundStyle(Color.ink)
                    .accessibilityHidden(true)
                Text("import.capture.headline")
                    .font(.title2.bold())
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
                    .accessibilityAddTraits(.isHeader)
                Text("import.capture.message")
                    .font(.body)
                    .foregroundStyle(.secondary)
                    .multilineTextAlignment(.center)
                    .fixedSize(horizontal: false, vertical: true)
            }
            .frame(maxWidth: .infinity)
            .padding(.vertical, 8)
            .listRowBackground(Color.clear)
        }
    }

    @ViewBuilder private var school: some View {
        if let connectEduPage {
            Section {
                Button(action: connectEduPage) {
                    Label { Text("edupage.name") } icon: { Image(systemName: "graduationcap") }
                }
                if let connectBakalari {
                    Button(action: connectBakalari) {
                        Label { Text("bakalari.name") } icon: { Image(systemName: "graduationcap.circle") }
                    }
                }
                if let connectRozklad {
                    Button(action: connectRozklad) {
                        Label { Text("rozklad.name") } icon: { Image(systemName: "building.columns.circle") }
                    }
                }
                if let connectOptivum {
                    Button(action: connectOptivum) {
                        Label { Text("optivum.name") } icon: { Image(systemName: "tablecells") }
                    }
                }
            } header: {
                Text("import.school.header")
            } footer: {
                Text("import.school.footer")
            }
        }
    }

    private var calendar: some View {
        Section {
            Button(action: chooseCalendar) {
                Label { Text("import.calendar.file") } icon: { Image(systemName: "calendar") }
            }
            Button(action: enterLink) {
                Label { Text("import.calendar.link") } icon: { Image(systemName: "link") }
            }
        } header: {
            Text("import.calendar.header")
        } footer: {
            Text("import.calendar.footer")
        }
    }

    private var sources: some View {
        Section {
            if DocumentCameraView.isSupported {
                Button(action: scan) {
                    Label { Text("import.capture.scan") } icon: { Image(systemName: "doc.viewfinder") }
                }
            }
            Button(action: choosePhoto) {
                Label { Text("import.capture.photo") } icon: { Image(systemName: "photo.on.rectangle") }
            }
            Button(action: chooseFile) {
                Label { Text("import.capture.file") } icon: { Image(systemName: "folder") }
            }
        } footer: {
            VStack(alignment: .leading, spacing: 6) {
                Text("import.capture.footer")
                if aiStatus == .available {
                    Label { Text("import.capture.ai") } icon: { Image(systemName: "sparkles") }
                }
            }
        }
    }
}
