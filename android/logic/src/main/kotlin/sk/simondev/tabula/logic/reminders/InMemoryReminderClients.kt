package sk.simondev.tabula.logic.reminders

import kotlinx.coroutines.flow.MutableStateFlow
import java.util.UUID

// In-memory notifications and alarms, for tests and for the app in `-TabulaSeed` screenshot mode, so screenshots never schedule anything on
// the real device. They mimic the behaviour the adapter relies on: adding a request with an existing id replaces it; removing unknown ids is
// a no-op; alarms past a (configurable) limit are refused, and everything is refused unless authorised.

/** Fake notification centre. */
class InMemoryNotificationCenterClient(
    authorization: NotificationAuthorization = NotificationAuthorization.authorized,
    timeSensitive: NotificationSettingState = NotificationSettingState.enabled,
    /** What [requestAuthorization] grants. */
    private val grantOnRequest: NotificationAuthorization = NotificationAuthorization.authorized,
) : NotificationCenterClient {
    val requests = LinkedHashMap<String, NotificationRequestSpec>()
    /** Pending requests added by "someone else" (other features): only ids and userInfo. */
    private val foreign = HashMap<String, PendingNotificationInfo>()
    var categories: List<NotificationCategorySpec> = emptyList()
        private set
    /** Delivered notifications still shown. */
    private val delivered = HashMap<String, PendingNotificationInfo>()
    var addCount = 0
        private set
    var snapshot = NotificationSettingsSnapshot(
        authorization, timeSensitive, alert = NotificationSettingState.enabled, sound = NotificationSettingState.enabled,
    )
    /** Ids whose [add] fails (to test retry). */
    var failingIDs: Set<String> = emptySet()

    override suspend fun pendingRequests(): List<PendingNotificationInfo> =
        (requests.values.map { PendingNotificationInfo(it.id, it.fireDate, it.userInfo) } + foreign.values).sortedBy { it.id }

    override suspend fun add(request: NotificationRequestSpec): NotificationAddOutcome {
        if (request.id in failingIDs) return NotificationAddOutcome.Failed("simulated failure")
        foreign -= request.id
        requests[request.id] = request
        addCount += 1
        return NotificationAddOutcome.Added
    }

    override suspend fun removePending(ids: List<String>) {
        requests -= ids.toSet()
        foreign -= ids.toSet()
    }

    override suspend fun deliveredNotifications(): List<PendingNotificationInfo> = delivered.values.sortedBy { it.id }
    override suspend fun removeDelivered(ids: List<String>) { delivered -= ids.toSet() }
    override suspend fun settings(): NotificationSettingsSnapshot = snapshot

    override suspend fun requestAuthorization(): NotificationAuthorization {
        if (snapshot.authorization == NotificationAuthorization.notDetermined) snapshot = snapshot.copy(authorization = grantOnRequest)
        return snapshot.authorization
    }

    override suspend fun registerCategories(categories: List<NotificationCategorySpec>) { this.categories = categories }

    // Test helpers

    fun seedForeign(info: PendingNotificationInfo) { foreign[info.id] = info }

    /** Simulates delivery: the request leaves the pending list and is shown. */
    fun deliver(id: String) {
        requests.remove(id)?.let { delivered[id] = PendingNotificationInfo(id, userInfo = it.userInfo) }
    }
}

/** Fake loud alarms. */
class InMemoryAlarmClient(
    authorization: AlarmAuthorization = AlarmAuthorization.authorized,
    /** Total alarms (own + foreign) after which [schedule] answers `LimitReached`; null = unlimited. */
    var limit: Int? = null,
    private val grantOnRequest: AlarmAuthorization = AlarmAuthorization.authorized,
) : AlarmClient {
    val alarms = LinkedHashMap<UUID, AlarmSpec>()
    /** State per alarm (absent = scheduled). */
    private val states = HashMap<UUID, ScheduledAlarmInfo.State>()
    /** Alarms scheduled by "someone else". */
    val foreign = LinkedHashSet<UUID>()
    val cancelled = ArrayList<UUID>()
    var scheduleCount = 0
        private set
    private val authorization = MutableStateFlow(authorization)

    override suspend fun authorization(): AlarmAuthorization = authorization.value

    override suspend fun requestAuthorization(): AlarmAuthorization {
        if (authorization.value == AlarmAuthorization.notDetermined) authorization.value = grantOnRequest
        return authorization.value
    }

    override suspend fun scheduledAlarms(): List<ScheduledAlarmInfo> =
        (alarms.keys + foreign).map { ScheduledAlarmInfo(it, states[it] ?: ScheduledAlarmInfo.State.scheduled) }

    override suspend fun schedule(alarm: AlarmSpec): AlarmScheduleOutcome {
        if (authorization.value != AlarmAuthorization.authorized) return AlarmScheduleOutcome.NotAuthorized
        if (alarm.id !in alarms && limit?.let { alarms.size + foreign.size >= it } == true) return AlarmScheduleOutcome.LimitReached
        alarms[alarm.id] = alarm
        states -= alarm.id
        scheduleCount += 1
        return AlarmScheduleOutcome.Scheduled
    }

    override suspend fun cancel(id: UUID) {
        fire(id)
        foreign -= id
        cancelled += id
    }

    override fun authorizationUpdates() = authorization

    // Test helpers

    fun setAuthorization(value: AlarmAuthorization) { authorization.value = value }

    /** Simulates the alarm firing and being stopped (one-shot alarms are gone afterwards). */
    fun fire(id: UUID) {
        alarms -= id
        states -= id
    }

    /** Simulates `alerting` (ringing) or `countdown` (snoozed). */
    fun setState(id: UUID, state: ScheduledAlarmInfo.State) { states[id] = state }
}
