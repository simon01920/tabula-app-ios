// "Add Homework" outside the app (STUDENT_TOOLS.md §6).
//   Lock Screen widget  every build: `accessoryCircular`, opens the new-task editor by URL (`tabula://open/new-task`). Free,
//                       so it has no `WidgetProGate`.
//   Control             Control Centre, Lock Screen, Action button: only with `TABULA_APP_INTENTS` (its button runs an App
//                       Intent, which needs Xcode's metadata, RISKS #19).
// APIs (iOS 27 SDK interface + docs, checked 2026-12-28): ControlWidget, StaticControlConfiguration(kind:content:),
//   ControlWidgetButton(action:label:), displayName(_:), description(_:) (all iOS 18), AccessoryWidgetBackground (iOS 16).
import AppIntents
import SwiftUI
import TimetableUI
import WidgetKit

struct AddHomeworkEntry: TimelineEntry {
    let date: Date
}

/// The widget never changes: one entry, no reloads.
struct AddHomeworkProvider: TimelineProvider {
    func placeholder(in context: Context) -> AddHomeworkEntry { AddHomeworkEntry(date: .now) }

    func getSnapshot(in context: Context, completion: @escaping (AddHomeworkEntry) -> Void) {
        completion(AddHomeworkEntry(date: .now))
    }

    func getTimeline(in context: Context, completion: @escaping (Timeline<AddHomeworkEntry>) -> Void) {
        completion(Timeline(entries: [AddHomeworkEntry(date: .now)], policy: .never))
    }
}

struct AddHomeworkWidget: Widget {
    var body: some WidgetConfiguration {
        StaticConfiguration(kind: "sk.simondev.tabula.widget.addHomework", provider: AddHomeworkProvider()) { _ in
            AddHomeworkWidgetView()
                .containerBackground(.background, for: .widget)
                .widgetURL(ItemLinkURL.url(for: .newTask))
        }
        .configurationDisplayName("intent.addHomework.title")
        .description("intent.addHomework.description")
        .supportedFamilies([.accessoryCircular])
    }
}

#if TABULA_APP_INTENTS
struct AddHomeworkControl: ControlWidget {
    var body: some ControlWidgetConfiguration {
        StaticControlConfiguration(kind: "sk.simondev.tabula.control.addHomework") {
            ControlWidgetButton(action: AddHomeworkIntent()) {
                Label("intent.addHomework.title", systemImage: AddHomeworkWidgetView.symbolName)
            }
        }
        .displayName("intent.addHomework.title")
        .description("intent.addHomework.description")
    }
}
#endif
