// The Focus filter (STUDENT_TOOLS.md §2): Settings › Focus › <Focus> › Focus Filters › Tabula, "Allow Reminders". While that
// Focus is on, the system shows only notifications whose `filterCriteria` (= `ReminderTarget.rawValue`, set on every
// request) satisfies the predicate. Loud alarms (AlarmKit) are not notifications and are not filtered.
// Only with `TABULA_APP_INTENTS`: Settings finds the filter through Xcode's App Intents metadata (RISKS #19).
// APIs (docs + iOS 27 SDK interface, checked 2026-12-28): SetFocusFilterIntent, appContext, FocusFilterAppContext(
//   notificationFilterPredicate:) (iOS 16); predicate form "SELF IN %@" from Apple's sample "Defining your app's Focus filter".
#if TABULA_APP_INTENTS
import AppIntents
import Foundation
import TimetableCore

enum AllowedReminders: String, AppEnum {
    case all, exams, none

    static var typeDisplayRepresentation: TypeDisplayRepresentation { TypeDisplayRepresentation(name: "intent.reminderFilter.title") }
    static var caseDisplayRepresentations: [AllowedReminders: DisplayRepresentation] {
        [.all: "intent.reminderFilter.all", .exams: "intent.reminderFilter.exams", .none: "intent.reminderFilter.none"]
    }
}

struct ReminderFocusFilter: SetFocusFilterIntent {
    static var title: LocalizedStringResource { "intent.reminderFilter.title" }
    static var description: IntentDescription? { IntentDescription("intent.reminderFilter.description") }

    /// The default must allow everything: the system applies it when the Focus ends.
    @Parameter(title: "intent.reminderFilter.title", default: .all)
    var allowed: AllowedReminders

    var displayRepresentation: DisplayRepresentation {
        AllowedReminders.caseDisplayRepresentations[allowed] ?? "intent.reminderFilter.title"
    }

    var appContext: FocusFilterAppContext {
        let predicate = switch allowed {
        case .all: NSPredicate(value: true)
        case .exams: NSPredicate(format: "SELF IN %@", [ReminderTarget.exam.rawValue])
        case .none: NSPredicate(value: false)
        }
        return FocusFilterAppContext(notificationFilterPredicate: predicate)
    }

    /// Nothing to do in the app: the system reads `appContext`.
    func perform() async throws -> some IntentResult { .result() }
}
#endif
