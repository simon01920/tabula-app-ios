// "Add homework" (App Shortcut and the `ControlWidget` button, STUDENT_TOOLS.md §6). THIS FILE EXISTS TWICE, byte for byte:
// App/Sources/Intents and WidgetExtension/Sources/Intents (validate_config.py fails if they differ), because a control can
// open the app only when "the Target Membership of the app intent [is] set to both the app and the widget extension"
// (WidgetKit, "Creating controls to perform actions across the system", checked 2026-12-28).
// Foreground (`.foreground(.immediate)`: "bring the app to the foreground before the action runs"): opens the Tasks tab with
// the new-task editor. On a locked iPhone the system asks to unlock first.
import AppIntents
import Foundation
import TimetableUI

/// "Add homework": opens the app on the new-task editor.
struct AddHomeworkIntent: AppIntent {
    static var title: LocalizedStringResource { "intent.addHomework.title" }
    static var description: IntentDescription? { IntentDescription("intent.addHomework.description") }
    static var supportedModes: IntentModes { .foreground(.immediate) }

    func perform() async throws -> some IntentResult {
        await Self.open()
        return .result()
    }

    @MainActor
    private static func open() async {
        await IntentHost.services()?.openNewTask()
    }
}
