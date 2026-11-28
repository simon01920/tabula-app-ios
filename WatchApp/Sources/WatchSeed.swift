#if DEBUG
// DEBUG screenshot seed for the watch app (.github/workflows/ui-screenshots.yml, `watch: true`): launched with
// `-TabulaSeed secondary` (any seed with data; `-TabulaNow` / `-TabulaTimeZone` as on the iPhone), the watch shows the
// iPhone's widget snapshot of that scenario at the scenario's reference instant, in its zone and the launch language
// (-AppleLanguages), with no paired iPhone. Never written to the App Group cache; WatchConnectivity deliveries are
// ignored while it is active. Release builds compile none of this.
import Foundation
import TimetableCore
import TimetableUI

enum WatchSeed {
    /// The seeded snapshot and the frozen clock and zone it is shown at.
    struct Frozen {
        let snapshot: WidgetSnapshot
        let now: Date
        let timeZone: TimeZone
    }

    static func make(arguments: [String] = ProcessInfo.processInfo.arguments) -> Frozen? {
        let options = LaunchOptions(arguments: LaunchArguments(arguments), allowsDeveloperOverrides: true)
        guard let kind = options.seed else { return nil }
        let scenario = SampleScenarios.make(kind)
        guard var database = scenario.database else { return nil }
        let language = Bundle.main.preferredLocalizations.first
        if kind != .preview, kind != .previewBlank {
            database = ScenarioLocalization.localized(database, language: language)
        }
        var now = scenario.referenceNow
        if case .fixed(let date)? = options.clock { now = date }
        let zone = options.timeZone ?? scenario.timeZone
        let context = CalendarContext(timeZone: zone, firstWeekday: scenario.localeFirstWeekday)
        let snapshot = WidgetSnapshotBuilder.make(database: database, now: now, context: context, tier: .pro,
                                                  locale: .current, languageCode: language)
        return Frozen(snapshot: snapshot, now: now, timeZone: zone)
    }
}
#endif
