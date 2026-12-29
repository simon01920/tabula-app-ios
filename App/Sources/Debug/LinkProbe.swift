// TEMPORARY (calendar link hang): one property per route. Removed after the diagnosis.
#if DEBUG
import SwiftUI
import TimetableUI

struct LinkProbe: View {
    var pushed = true
    var delay: Double = 0
    var paste = true
    var types = true
    var prompt = ""
    var overlay = true
    @StateObject private var state = LinkProbeState()

    var body: some View {
        NavigationStack {
            if pushed {
                Form { Text(verbatim: "root") }
                    .navigationDestination(isPresented: $state.isPushed) { page }
            } else {
                page
            }
        }
        .task {
            guard delay > 0 else { return }
            try? await Task.sleep(for: .seconds(delay))
            state.isPushed = true
        }
    }

    init(pushed: Bool = true, delay: Double = 0, paste: Bool = true, types: Bool = true, prompt: String = "", overlay: Bool = true) {
        (self.pushed, self.delay, self.paste, self.types, self.prompt, self.overlay) = (pushed, delay, paste, types, prompt, overlay)
        _state = StateObject(wrappedValue: LinkProbeState(isPushed: delay == 0))
    }

    private var page: some View {
        Form {
            Section {
                if types { field.keyboardType(.URL).textContentType(.URL) } else { field }
                if paste { PasteButton(payloadType: String.self) { _ in } }
                Button {} label: { Text(verbatim: "Open") }.disabled(state.text.isEmpty)
            } header: {
                Text(verbatim: "Header")
            } footer: {
                Text(verbatim: "A footer that is long enough to wrap onto a second line, as the real page has it.")
            }
        }
        .disabled(false)
        .overlay { if overlay, state.isLoading { ProgressView() } }
        .navigationTitle(Text(verbatim: "Probe"))
        .navigationBarTitleDisplayMode(.inline)
    }

    private var field: some View {
        TextField(text: $state.text, prompt: Text(verbatim: prompt)) { Text(verbatim: "Label") }
            .textInputAutocapitalization(.never)
            .autocorrectionDisabled()
            .submitLabel(.go)
    }
}

@MainActor final class LinkProbeState: ObservableObject {
    @Published var isPushed: Bool
    @Published var text = ""
    @Published var isLoading = false
    init(isPushed: Bool = true) { self.isPushed = isPushed }
}
#endif
