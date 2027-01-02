// Calendar import (STUDENT_TOOLS.md §4): an .ics file or link → `ICSImport` (core) → ShareImportPreview (Add as New /
// Replace with backup). A stage of the photo import's sheet, so every import entry has it. A link can be private: never
// logged; a one-time import does not keep it, Keep Up to Date puts it in the Keychain (CALENDAR_LINKS.md).
// HIG: entering-data.md (paste over typing), privacy.md, writing.md (an error says what to do).
// APIs: FileHandle(forReadingFrom:), read(upToCount:), PasteButton(payloadType:onPaste:), View.keyboardType(.URL),
//   View.textContentType(.URL).
import SwiftUI
import TimetableCore
import TimetableUI

/// A calendar that was read, ready for the preview.
struct CalendarImport: Sendable {
    enum Source: Sendable {
        case file(URL)
        case link(URL)
    }

    /// Where the lessons go: the timetable's zone and the texts a file may lack.
    struct Options: Sendable {
        let context: CalendarContext
        let today: LocalDate
        let name: String
        let breakName: String

        @MainActor init(model: AppModel) {
            context = model.calendarContext
            today = model.today
            name = model.renderer.string(forKey: "import.review.defaultName")
            breakName = model.renderer.string(forKey: "editor.breaks.kind.noSchool")
        }
    }

    /// Why nothing was read: the catalog key of the message.
    struct Problem: Error {
        let key: String
    }

    /// A link that was read, for "Keep Up to Date" (memory only, while the sheet is open).
    struct Link: Sendable {
        let url: URL
        let calendar: ICSSchoolCalendar
    }

    /// Every event as a lesson (today's import): the name, and the preview when the file has no one-time events.
    let resolved: ResolvedShare
    let notices: [LocalizedText]
    var link: Link?
    /// What was read, for the one-time events (STUDENT_TOOLS.md §4.1).
    let result: ICSImportResult
    let context: CalendarContext

    /// The preview of the suggestions, worked out with the file (off the main actor).
    var suggested: Preview

    /// What one set of choices for the one-time events (`result.singles`) gives.
    struct Preview: Sendable {
        let choices: [ICSSingleChoice]
        /// `nil` = the choices cannot be imported; `problemKey` says why.
        let resolved: ResolvedShare?
        let problemKey: String?
        /// Of the chosen result, also when it cannot be imported.
        let lessonCount: Int
        let examCount: Int
    }

    /// Slow for big files (the summary resolves a scratch timetable): call it off the main actor (`preview(of:choices:)`).
    func preview(choices: [ICSSingleChoice]) -> Preview {
        let draft = result.draft(choices: choices)
        func make(_ resolved: ResolvedShare?, _ key: String?) -> Preview {
            Preview(choices: choices, resolved: resolved, problemKey: key, lessonCount: draft.lessons.count, examCount: draft.exams.count)
        }
        do {
            let payload = try result.payload(choices: choices)
            return make(payload == result.payload ? resolved
                        : ResolvedShare(payload: payload, summary: try ShareImportSummary(payload: payload, context: context)), nil)
        } catch let error as ICSImportError {
            return make(nil, error.l10nKey)
        } catch {
            return make(nil, ICSImportError.damaged.l10nKey)
        }
    }

    @concurrent
    static func preview(of calendar: CalendarImport, choices: [ICSSingleChoice]) async -> Preview {
        calendar.preview(choices: choices)
    }

    /// Loads and reads `source`, off the main actor.
    @concurrent
    static func read(_ source: Source, options: Options) async -> Result<CalendarImport, Problem> {
        do {
            switch source {
            case .file(let url):
                return .success(try parse(readPicked(url), options: options))
            case .link(let url):
                let data = try await HTTPSFetch.data(from: url, maxBytes: ICSImport.maxBytes)
                var read = try parse(data, options: options)
                read.link = (try? CalendarLinkFeed.read(data, languages: Bundle.main.preferredLocalizations))
                    .map { Link(url: url, calendar: $0) }
                return .success(read)
            }
        } catch let error as ICSImportError {
            return .failure(Problem(key: error.l10nKey))
        } catch let error as URLError {
            return .failure(Problem(key: error.code == .dataLengthExceedsMaximum ? ICSImportError.tooLarge.l10nKey
                                        : "import.calendar.error.download"))
        } catch {
            return .failure(Problem(key: ICSImportError.damaged.l10nKey))   // a file that cannot be read
        }
    }

    static func parse(_ data: Data, options: Options) throws -> CalendarImport {
        let result = try ICSImport.result(from: data, timeZone: options.context.timeZone, today: options.today,
                                          languages: Bundle.main.preferredLocalizations, name: options.name,
                                          breakName: options.breakName)
        let resolved = ResolvedShare(payload: result.payload, summary: try ShareImportSummary(payload: result.payload, context: options.context))
        var read = CalendarImport(resolved: resolved, notices: result.notices.map(\.text), result: result, context: options.context,
                                  suggested: Preview(choices: [], resolved: resolved, problemKey: nil, lessonCount: 0, examCount: 0))
        read.suggested = read.preview(choices: result.suggestedChoices)
        return read
    }

    /// A file picked in Files: one byte over the limit is enough to be refused as too large.
    private static func readPicked(_ url: URL) throws -> Data {
        let scoped = url.startAccessingSecurityScopedResource()
        defer { if scoped { url.stopAccessingSecurityScopedResource() } }
        let file = try FileHandle(forReadingFrom: url)
        defer { try? file.close() }
        return try file.read(upToCount: ICSImport.maxBytes + 1) ?? Data()
    }
}

/// "Calendar Link", pushed from the import choices: paste or type, then Open Calendar.
struct CalendarLinkView: View {
    let isLoading: Bool
    /// The checked HTTPS address, or why the text is not one.
    let open: (Result<URL, ICSLinkProblem>) -> Void
    /// The same in every language, so it is no catalog text.
    private static let addressStart = "https://"
    @State private var text = ""

    var body: some View {
        Form {
            Section {
                TextField(text: $text, prompt: Text(verbatim: Self.addressStart)) { Text("import.calendar.link.field") }
                    .keyboardType(.URL)
                    .textContentType(.URL)
                    .textInputAutocapitalization(.never)
                    .autocorrectionDisabled()
                    .submitLabel(.go)
                    .onSubmit(submit)
                PasteButton(payloadType: String.self) { strings in
                    guard let pasted = strings.first else { return }
                    Task { @MainActor in text = pasted }
                }
                Button(action: submit) { Text("import.calendar.link.open") }
                    .disabled(text.isEmpty)
            } header: {
                Text("import.calendar.link.field")
            } footer: {
                Text("import.calendar.link.footer")
            }
            Section {
                NavigationLink { CalendarLinkGuideView() } label: {
                    Label { Text("calendarLink.guide.title") } icon: { Image(systemName: "building.columns") }
                }
            }
        }
        .disabled(isLoading)
        .overlay { if isLoading { ProgressView().controlSize(.large) } }
        .navigationTitle(Text("import.calendar.link"))
        .navigationBarTitleDisplayMode(.inline)
    }

    private func submit() {
        guard !text.isEmpty, !isLoading else { return }
        open(Result { () throws(ICSLinkProblem) in try ICSLink.url(from: text) })
    }
}
