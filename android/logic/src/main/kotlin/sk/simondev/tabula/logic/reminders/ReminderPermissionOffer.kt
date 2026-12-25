package sk.simondev.tabula.logic.reminders

/**
 * Decides whether the shell offers the notification pre-explainer after a re-plan: the first time a reminder would be scheduled, never at launch.
 *
 * The app arms the offer when the user saves a task or exam (editor, quick add, "Add homework", onboarding finish). The re-plan that follows asks
 * [shouldOffer]. After the user closed any pre-explainer without allowing it is never offered again ([ReminderPermissionOfferStore], per install,
 * never synced). The explicit entry points (Settings, rule editor, health check) still show the explainer.
 */
object ReminderPermissionOffer {
    /** What caused the re-plan, as far as the offer cares. */
    enum class Trigger {
        /** The user saved a task or exam (editor, quick add, lesson detail "Add homework", onboarding finish). */
        userSave,
        /** The store loaded at launch. */
        launch,
        /** The app came to the front, or the time zone / locale / day changed. */
        foreground,
        /** The background wake-up. */
        backgroundRefresh,
        /** A notification action (Mark done, Snooze). */
        notificationAction,
        /** Anything else: other data changes, the in-app timer, permission changes, manual. */
        other,
    }

    /**
     * True when the pre-explainer should be offered now. [alreadyDeclined]: the user closed an earlier offer without allowing.
     * [plannedRequestCount]: planner requests (notifications + loud alarms) in the plan, before any add failed.
     */
    fun shouldOffer(authorization: NotificationAuthorization, trigger: Trigger, alreadyDeclined: Boolean, plannedRequestCount: Int): Boolean =
        trigger == Trigger.userSave && authorization == NotificationAuthorization.notDetermined && !alreadyDeclined && plannedRequestCount > 0

    /** True when closing the offer counts as "Not Now": the permission is still not determined afterwards. */
    fun closingRecordsDecline(authorizationAfterClose: NotificationAuthorization): Boolean =
        authorizationAfterClose == NotificationAuthorization.notDetermined

    /**
     * Any pre-explainer closed: records the decline in [store] when the permission is still not determined. Returns true when it did, so the
     * caller drops an offer that is armed but not shown yet (the user must not see the same explainer twice in a row).
     */
    fun recordClose(authorizationAfterClose: NotificationAuthorization, store: ReminderPermissionOfferStore): Boolean {
        if (!closingRecordsDecline(authorizationAfterClose)) return false
        store.recordDeclined()
        return true
    }
}

/** Remembers that the user declined the in-context offer (per install, never synced). */
interface ReminderPermissionOfferStore {
    val isDeclined: Boolean
    fun recordDeclined()
}

/** In memory (tests, `-TabulaSeed`). */
class InMemoryReminderPermissionOfferStore(declined: Boolean = false) : ReminderPermissionOfferStore {
    @Volatile override var isDeclined = declined
        private set
    override fun recordDeclined() { isDeclined = true }
}
