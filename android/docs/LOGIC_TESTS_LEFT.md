# Swift logic tests without a Kotlin port yet

From `Packages/TimetableUI/Tests/TimetableUITests`. Everything not listed here is ported in `android/logic/src/test`.

| Swift file | Waits for |
|---|---|
| `WidgetB1Tests`, `WidgetSnapshotTests`, `WidgetTimelineTests`, `WidgetPipelinePerformanceTests`, `WidgetU7Tests` | `logic.widgets` (CORE-B) |
| `LiveActivityTests` | live update planner (CORE-B) |
| `WatchPresentationTests` | watch presentation (CORE-B) |
| `IntentB3Tests` | `logic.intents` (CORE-B) |
| `AbsenceMutationTests.replacingOnImportRemovesTheAbsences` | add next to `ShareImportFlowTests` (CORE-B) |

Do not apply on Android:
- `StrandedStoreMigrationTests` (moves a store into the iOS App Group), `ScreenRouteTests` (dead iOS code),
  `EditorBasicsTests.dateBridgeRoundTrips` (`LocalDateBridge` feeds iOS date pickers).
- `LessonTileStyleTests.appearanceMapping`, `RGBA` (SwiftUI colour types).
- `SampleContentTests`: the record without stamps (written only by older iOS builds) and the `UserDefaults` store.
