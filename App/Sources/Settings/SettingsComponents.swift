// Small shared pieces of the Settings screens (Phase 4U U5a).
//
//   SettingsIconTile / SettingsRowLabel  Apple-Settings-style row icon: a white SF Symbol on a rounded coloured square
//                                        (HIG lists-and-tables, labels: an icon next to the title, the title stays text).
//   HealthStatusIcon                     one status symbol + colour + accessible word for every reminder-check surface.
//   AppLinks                             PLACEHOLDER contact / privacy / review targets (see the type).
//
// Colours: the row tiles keep the system colours of Apple's Settings (decorative, hidden from VoiceOver; U1 defines no
// tile tokens); a reminder-check problem uses U1's `correction`.
import SwiftUI
import TimetableCore
import TimetableUI

// MARK: - Row icons

/// The decorative icon of a Settings row. Hidden from VoiceOver: the row title carries the meaning.
struct SettingsIconTile: View {
    let symbol: String
    let color: Color

    var body: some View {
        Image(systemName: symbol)
            .font(.system(size: 16, weight: .medium))
            .foregroundStyle(.white)
            .frame(width: 29, height: 29)
            .background(color.gradient, in: RoundedRectangle(cornerRadius: 7, style: .continuous))
            .accessibilityHidden(true)
    }
}

/// `Label` with a `SettingsIconTile`. Use for every row of the Settings root.
struct SettingsRowLabel: View {
    let title: Text
    let symbol: String
    let color: Color

    init(_ key: LocalizedStringKey, symbol: String, color: Color) {
        self.title = Text(key)
        self.symbol = symbol
        self.color = color
    }

    init(verbatim text: String, symbol: String, color: Color) {
        self.title = Text(verbatim: text)
        self.symbol = symbol
        self.color = color
    }

    var body: some View {
        Label { title } icon: { SettingsIconTile(symbol: symbol, color: color) }
            .labelStyle(.adaptive)   // D7: icon above the title at AX sizes
    }
}

// MARK: - Reminder check status

/// Status symbol of a reminder check row. Shape differs per status and the accessible label is the status word, so colour
/// is never the only carrier and no status word has to be printed next to the icon (M28). Warnings are always orange.
struct HealthStatusIcon: View {
    let status: ReminderHealthStatus

    static func color(_ status: ReminderHealthStatus) -> Color {
        switch status {
        case .ok: return .green
        case .info: return .secondary
        case .warning: return .orange
        case .problem: return .correction
        }
    }

    var body: some View {
        Image(systemName: ReminderHealthPresentation.symbol(status))
            .foregroundStyle(Self.color(status))
            .accessibilityLabel(Text(LocalizedStringKey(ReminderHealthPresentation.statusKey(status))))
    }
}

// MARK: - Links

/// Targets of the About & Feedback rows.
///
/// Mailbox and privacy page are the website's (tabula-web: footer contact address, `/privacy/`). The Rate row is absent
/// while `reviewURL` is `nil` (field rule: a row with nothing to show is not shown); set it to
/// `https://apps.apple.com/app/id<APP_ID>?action=write-review` once the app has an App Store ID.
enum AppLinks {
    /// The website's contact address (Cloudflare Email Routing; DATA_MAP F13).
    static let feedbackEmail = "tabula@simondev.app"
    /// The website's privacy page (trailing slash: `/privacy` answers with a redirect).
    static let privacyPolicyURL = URL(string: "https://tabula.simondev.app/privacy/")
    /// PLACEHOLDER until the App Store listing exists.
    static let reviewURL: URL? = nil

    /// `mailto:` link for the feedback row; the subject names the app version.
    static func feedbackURL(version: String?) -> URL? {
        var components = URLComponents()
        components.scheme = "mailto"
        components.path = feedbackEmail
        if let version { components.queryItems = [URLQueryItem(name: "subject", value: "Tabula \(version)")] }
        return components.url
    }
}
