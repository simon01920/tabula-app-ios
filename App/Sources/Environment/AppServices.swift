// The app's object graph (PHASE2_PLAN §0.5 dependency container, extended in Phase 3 Stage A): the model, the
// navigation state, the reminder coordinator and the notification delegate. Owned by the UIKit app delegate so it
// exists before the app finishes launching — a notification action or a background refresh can launch the app without
// any window, and the delegate must be set by then (UNUserNotificationCenter.delegate docs).
// APIs: SwiftUI.UIApplicationDelegateAdaptor (iOS 14; "define it only in your App declaration, and only once"),
//       UIApplicationDelegate.application(_:willFinishLaunchingWithOptions:), UNUserNotificationCenter.current().delegate
//       (weak — retained here). Docs checked 2026-10-10.
import Foundation
import TimetableUI
import UIKit
import UserNotifications

@MainActor
final class AppServices {
    let model: AppModel
    let navigation: AppNavigation
    let reminders: ReminderCoordinator
    let notificationDelegate: NotificationResponseDelegate
    /// Widget snapshot writer (Phase 4 A): App Group snapshot + WidgetKit reload after every change.
    let widgets: WidgetSnapshotWriter
    /// Lesson + exam-day Live Activities (Phase 4 B2): start / schedule / update / end after every change.
    let liveActivities: LiveActivityController
    /// What App Intents run in this process (Phase 4 B3): Mark done, "What's next?", "Add homework".
    let intents: AppIntentHost
    /// The "Just look around" sample-data record and its Remove banner (Phase 4U U6).
    let sampleContent: SampleContentController
    /// Calendar links that refresh by themselves (CALENDAR_LINKS.md); seed runs keep it in memory.
    let calendarLinks: CalendarLinkSync
    /// The EduPage connection (SCHOOL_SYNC.md); seed runs keep it in memory and talk to the made-up fixture school.
    let edupage: EduPageSync
    /// The MAIS connection (SCHOOL_SYNC_MAIS.md); seed runs keep it in memory and talk to the made-up fixture university.
    let mais: MAISSync
    /// The AIS connection (SCHOOL_SYNC_AIS.md); seed runs keep it in memory and talk to the made-up fixture universities.
    let ais: AISSync
    /// The Bakaláři connection (SCHOOL_SYNC_BAKALARI.md); seed runs keep it in memory and talk to the invented fixture school.
    let bakalari: BakalariSync
    /// The ПС-Розклад connection (SCHOOL_SYNC_ROZKLAD.md); seed runs keep it in memory and talk to the invented fixture server.
    let rozklad: RozkladSync
    /// The Optivum connection (SCHOOL_SYNC_OPTIVUM.md); seed runs keep it in memory and read the invented fixture plan.
    let optivum: OptivumSync
    #if TABULA_CLOUDKIT
    /// iCloud sync (Phase 6 S1); `nil` for seed runs. Only in paid builds (TABULA_CLOUDKIT, RISKS #34).
    let cloudSync: CloudSyncController?
    #endif

    init(environment: AppEnvironment) {
        let model = AppModel(environment: environment)
        let navigation = AppNavigation()
        let engine = ReminderEngine(notifications: environment.reminders.notifications,
                                    alarms: environment.reminders.alarms, store: environment.reminders.stateStore)
        let reminders = ReminderCoordinator(engine: engine, model: model, navigation: navigation,
                                            backgroundScheduler: environment.reminders.backgroundScheduler,
                                            deviceState: environment.reminders.deviceState,
                                            offerStore: environment.reminders.offerStore)
        self.model = model
        self.navigation = navigation
        sampleContent = SampleContentController(localStore: environment.onboardingStore)
        if case .seed = environment.dataSource {
            calendarLinks = CalendarLinkSync(model: model, store: .inMemory)
            #if DEBUG
            edupage = EduPageSync(model: model, store: .inMemory, wire: EduPageFixtureWire())
            mais = MAISSync(model: model, store: .inMemory, wire: MAISFixtureWire(today: model.today), pause: .zero)
            ais = AISSync(model: model, store: .inMemory, wire: AISFixtureWire(today: model.today, delay: .zero))
            bakalari = BakalariSync(model: model, store: .inMemory, wire: BakalariFixtureWire(today: model.today))
            rozklad = RozkladSync(model: model, store: .inMemory, wire: RozkladFixtureWire())
            optivum = OptivumSync(model: model, store: .inMemory, wire: OptivumFixtureWire())
            #else
            mais = MAISSync(model: model, store: .inMemory, wire: EduPageURLSessionWire())
            ais = AISSync(model: model, store: .inMemory, wire: EduPageURLSessionWire())
            edupage = EduPageSync(model: model, store: .inMemory, wire: EduPageURLSessionWire())
            bakalari = BakalariSync(model: model, store: .inMemory, wire: BakalariURLSessionWire())
            rozklad = RozkladSync(model: model, store: .inMemory, wire: RozkladURLSessionWire())
            optivum = OptivumSync(model: model, store: .inMemory, wire: OptivumURLSessionWire())
            #endif
        } else {
            calendarLinks = CalendarLinkSync(model: model, store: .live)
            edupage = EduPageSync(model: model, store: .live, wire: EduPageURLSessionWire())
            mais = MAISSync(model: model, store: .live, wire: EduPageURLSessionWire())   // the same bytes-only wire (S3)
            ais = AISSync(model: model, store: .live, wire: EduPageURLSessionWire())
            bakalari = BakalariSync(model: model, store: .live("Bakalari"), wire: BakalariURLSessionWire())   // its own GET-only wire (S4)
            rozklad = RozkladSync(model: model, store: .live("Rozklad"), wire: RozkladURLSessionWire())   // the same, for RozkladRequest
            optivum = OptivumSync(model: model, store: .live("Optivum"), wire: OptivumURLSessionWire())   // the same, for OptivumRequest
        }
        self.reminders = reminders
        notificationDelegate = NotificationResponseDelegate { action, delivered in
            await reminders.handle(action, delivered)   // both live as long as the app (no cycle: the coordinator does not hold the delegate)
        }
        reminders.attach()
        AttachmentMaintenance.install(on: model)   // orphan attachment cleanup after load + changes (B3); chains onChange
        widgets = WidgetSnapshotWriter.install(on: model)   // widget snapshot after load + changes (Phase 4 A); chains onChange
        // Live Activities (Phase 4 B2); chains onChange; shares the widget snapshot build (Phase 10 WP2)
        let liveActivities = LiveActivityController.install(on: model, snapshots: widgets.source)
        self.liveActivities = liveActivities
        #if TABULA_CLOUDKIT
        cloudSync = CloudSyncController.install(on: model)   // fetch/send after load + changes; chains onChange
        #endif
        // A background refresh near the next lesson boundary / exam start while an activity runs.
        reminders.additionalRefreshDate = { [weak liveActivities] in liveActivities?.backgroundRefreshHint }
        // App Intents (Phase 4 B3): registered here, before launch finishes, so an intent that launched the app in the
        // background (widget checkbox, alarm "Done") finds the services; the widget extension never registers any.
        intents = AppIntentHost(model: model, reminders: reminders, navigation: navigation, widgets: widgets,
                                liveActivities: liveActivities)
        IntentHost.register(intents)
        // Final QA M1: the notification "Mark done" also ends an exam's Live Activity and writes the widget snapshot
        // before the delegate calls its completion handler.
        let widgets = self.widgets
        reminders.afterCompletion = { [weak liveActivities] in
            await liveActivities?.refreshNow()
            await widgets.flushAndWait()
        }
    }
}

/// UIKit app delegate: owns `AppServices` and installs the notification delegate before launch finishes.
@MainActor
final class TabulaAppDelegate: NSObject, UIApplicationDelegate {
    let services = AppServices(environment: .make(launchOptions: LaunchContext.options))

    func application(_ application: UIApplication,
                     willFinishLaunchingWithOptions launchOptions: [UIApplication.LaunchOptionsKey: Any]? = nil) -> Bool {
        UNUserNotificationCenter.current().delegate = services.notificationDelegate
        return true
    }
}
