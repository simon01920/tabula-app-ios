// Calendar import (STUDENT_TOOLS.md §4): an .ics file or link → `ICSImport` (core) → ShareImportPreview (Add as New /
// Replace with backup). A stage of the photo import's sheet, so every import entry has it. A link can be private: it lives
// in the text field only, and is never logged or stored.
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

    let resolved: ResolvedShare
    let notices: [LocalizedText]

    /// Loads and reads `source`, off the main actor.
    @concurrent
    static func read(_ source: Source, options: Options) async -> Result<CalendarImport, Problem> {
        do {
            let data: Data
            switch source {
            case .file(let url): data = try readPicked(url)
            case .link(let url): data = try await HTTPSFetch.data(from: url, maxBytes: ICSImport.maxBytes)
            }
            return .success(try parse(data, options: options))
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
        return CalendarImport(resolved: ResolvedShare(payload: result.payload,
                                                      summary: try ShareImportSummary(payload: result.payload, context: options.context)),
                              notices: result.notices.map(\.text))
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
    @State private var text = ""

    var body: some View {
        Form {
            Section {
                TextField(text: $text, prompt: Text(emptyPrompt)) { Text("import.calendar.link.field") }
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
