package sk.simondev.tabula.widgets

import androidx.compose.runtime.setValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.getValue
import android.app.AlarmManager
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.content.edit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import sk.simondev.tabula.R
import sk.simondev.tabula.TabulaApplication
import sk.simondev.tabula.core.entitlements.ProFeature
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.environment.devicePreferences
import sk.simondev.tabula.logic.theme.LessonTileStyle
import sk.simondev.tabula.logic.widgets.*
import sk.simondev.tabula.reminders.ReminderNotifications
import sk.simondev.tabula.reminders.async
import sk.simondev.tabula.state.AppModel
import java.time.Duration
import java.time.Instant
import java.util.UUID
import kotlin.time.Duration.Companion.milliseconds
import sk.simondev.tabula.settings.LiveActivityPreferences as StoredPreferences

/** The app's live updates. Kept on disk: a posted notification cannot be read back, and after a reboot they are posted again. */
data class LiveActivityRecords(
    val lessons: List<LessonActivityExisting> = emptyList(),
    val exams: List<ExamActivityExisting> = emptyList(),
    /** Start dates of the scheduled ones, by id. */
    val starts: Map<String, Instant> = emptyMap(),
    /** When the plan has to be made again. */
    val nextEvaluation: Instant? = null,
) : JSONEncodable {
    val isEmpty get() = lessons.isEmpty() && exams.isEmpty()

    fun without(id: String) = copy(lessons = lessons.filter { it.id != id }, exams = exams.filter { it.id != id }, starts = starts - id)

    /** The scheduled ones whose time has come are shown from now on. */
    fun started(id: String) = copy(
        lessons = lessons.map { if (it.id == id) it.copy(status = LiveActivityStatus.active) else it },
        exams = exams.map { if (it.id == id) it.copy(status = LiveActivityStatus.active) else it }, starts = starts - id,
    )

    override fun toJSON() = jsonObject("lessons" to lessons, "exams" to exams, "starts" to starts, "next" to nextEvaluation)

    companion object : JSONDecodable<LiveActivityRecords> {
        override fun fromJSON(json: JSONValue) = LiveActivityRecords(
            json.need("lessons", Decode.list(LiveActivityExisting.json(LessonActivityAttributes, LessonActivityAttributes.ContentState))),
            json.need("exams", Decode.list(LiveActivityExisting.json(ExamActivityAttributes, ExamActivityAttributes.ContentState))),
            json.need("starts", Decode.map(Decode.instant)), json.opt("next", Decode.instant),
        )
    }
}

/**
 * Runs the lesson and exam-day live updates: ongoing notifications (Android 16: a promoted one with a status-bar chip and a progress line). The decisions
 * are the pure [LiveActivityPlanner]'s; this class gathers the input, carries out the steps and decides WHEN to run: launch, data changes, app in
 * front, day / zone / clock changes, the settings, and an alarm at the plan's next boundary, which also works when the process is gone.
 *
 * As on iOS a live update starts only while the app is in front, or at the time "Start automatically" scheduled. Seed runs never reach the system.
 */
class LiveActivityController(private val context: Context, private val model: AppModel, private val snapshots: WidgetSnapshotSource) {
    private val device = context.devicePreferences
    private val isLive = model.environment.seed == null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pending: Job? = null
    private var preferences = loadPreferences()
    /** The app is in front (`MainActivity`). */
    var isAppActive = false

    private var ledger: LiveActivityLedger
        get() = LiveActivityLedger.decode(device.getString("live.ledger", null))
        set(value) = device.edit { putString("live.ledger", TabulaJSON.encodeToString(value)) }

    private var records: LiveActivityRecords
        get() = try {
            device.getString("live.records", null)?.let { TabulaJSON.decode(LiveActivityRecords, it.toByteArray()) } ?: LiveActivityRecords()
        } catch (_: DecodingError) {
            LiveActivityRecords()
        }
        set(value) = device.edit { putString("live.records", TabulaJSON.encodeToString(value)) }

    /** Held here: the preferences keep only a weak reference. */
    private val settingsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key?.startsWith("tabula.liveActivity.") == true) preferencesChanged()
    }

    init {
        if (isLive) {
            model.observe { requestRefresh() }
            model.environment.preferences.registerOnSharedPreferenceChangeListener(settingsListener)
        }
    }

    /** For the developer screen. */
    var lastRun by mutableStateOf("not yet")
        private set
    val systemEnabled get() = isSystemEnabled()
    val nextEvaluation: Instant? get() = records.nextEvaluation
    val hasRunningActivity get() = displays(Instant.now()).isNotEmpty()

    /** A background refresh should come no later than this while a live update runs. */
    val backgroundRefreshHint: Instant? get() = if (isLive) records.takeIf { !it.isEmpty }?.nextEvaluation else null

    private fun loadPreferences() = StoredPreferences.load(model).let { LiveActivityPreferences(it.lessonEnabled, it.examEnabled, it.autoStart) }

    /** One switched on again may start right away, also when it already ran today. */
    private fun preferencesChanged() {
        val new = loadPreferences()
        if (new == preferences) return
        ledger = ledger.applyingPreferenceChange(preferences, new, model.today)
        preferences = new
        requestRefresh()
    }

    private fun requestRefresh() {
        pending?.cancel()
        pending = scope.launch { delay(600.milliseconds); refresh() }
    }

    private fun isSystemEnabled(): Boolean {
        val manager = context.getSystemService(NotificationManager::class.java)
        val isEnabled = manager.areNotificationsEnabled() &&
            manager.getNotificationChannel(ReminderNotifications.liveChannel)?.importance != NotificationManager.IMPORTANCE_NONE
        // Turned on again: the ones the system took away were not dismissed by the user.
        if (isEnabled && !device.getBoolean("live.enabled", true)) ledger = ledger.systemReenabled(model.today)
        device.edit { putBoolean("live.enabled", isEnabled) }
        return isEnabled
    }

    /** Plans and draws now; the snapshot it reads is built off the main thread first. */
    suspend fun refresh() {
        if (isLive) snapshots.prepared()
        refreshNow()
        if (isLive) WidgetRedraw.rearm(context)
    }

    /** One run: start what was scheduled, plan, carry out the steps, draw. Main thread, without suspension, so runs never overlap. */
    private fun refreshNow() {
        if (!isLive || model.isLoading || model.problem != null) return
        val now = model.now
        val snapshot = snapshots.current() ?: return
        val due = records.starts.filterValues { it <= now }.keys
        var current = due.fold(records) { all, id -> all.started(id) }
        val plan = LiveActivityPlanner(model.renderer).plan(LiveActivityPlanInput(
            LiveActivitySources.of(snapshot, model.database, now, model.calendarContext), now, canStart = isAppActive, systemEnabled = isSystemEnabled(),
            entitled = model.entitlements.isAllowed(ProFeature.liveActivity), preferences, ledger, current.lessons, current.exams,
        ))
        for (step in plan.lessonSteps) current = when (step) {
            is LiveActivityStep.Start -> current.copy(lessons = current.lessons + LiveActivityExisting(newID(), step.attributes, LiveActivityStatus.active, step.content))
            is LiveActivityStep.Schedule -> newID().let { id ->
                current.copy(
                    lessons = current.lessons + LiveActivityExisting(id, step.attributes, LiveActivityStatus.pending, step.content), starts = current.starts + (id to step.at),
                )
            }
            is LiveActivityStep.Update -> current.copy(lessons = current.lessons.map { if (it.id == step.id) it.copy(content = step.content) else it })
            is LiveActivityStep.End -> { end(step.id, step.content?.let { presenter(it.state.style).lesson(it.state, now) }, step.dismissal, now); current.without(step.id) }
        }
        for (step in plan.examSteps) current = when (step) {
            is LiveActivityStep.Start -> current.copy(exams = current.exams + LiveActivityExisting(newID(), step.attributes, LiveActivityStatus.active, step.content))
            is LiveActivityStep.Schedule -> newID().let { id ->
                current.copy(
                    exams = current.exams + LiveActivityExisting(id, step.attributes, LiveActivityStatus.pending, step.content), starts = current.starts + (id to step.at),
                )
            }
            is LiveActivityStep.Update -> current.copy(exams = current.exams.map { if (it.id == step.id) it.copy(content = step.content) else it })
            is LiveActivityStep.End -> {
                val exam = current.exams.first { it.id == step.id }.attributes.examID
                end(step.id, step.content?.let { presenter(it.state.style).exam(it.state, exam, now) }, step.dismissal, now)
                current.without(step.id)
            }
        }
        ledger = ledger.applying(plan.ledgerChanges)
        records = current.copy(nextEvaluation = plan.nextEvaluation)
        lastRun = "$now · ${plan.lessonSteps.size} lesson + ${plan.examSteps.size} exam steps"
        if (!plan.isEmpty) Log.i("Tabula", "live updates: ${plan.lessonSteps.size} lesson + ${plan.examSteps.size} exam steps, next ${plan.nextEvaluation}")
        draw(alerting = due)
        arm()
    }

    private fun newID() = UUID.randomUUID().toString()

    /** The user swiped it away: gone for today (the ledger still has it). */
    fun dismissed(id: String) {
        records = records.without(id)
        arm()
    }

    /** At the next boundary the plan changes; a scheduled one starts. Wakes the phone: the lock screen may be showing it. */
    private fun arm() {
        val at = (records.starts.values + listOfNotNull(records.takeIf { !it.isEmpty }?.nextEvaluation)).minOrNull()
        val intent = LiveActivityReceiver.intent(context, LiveActivityReceiver.boundary, "boundary")
        val alarms = context.getSystemService(AlarmManager::class.java)
        when {
            at == null -> alarms.cancel(intent)
            alarms.canScheduleExactAlarms() -> alarms.setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent)
            else -> alarms.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at.toEpochMilli(), intent)
        }
    }

    // Drawing

    private fun presenter(style: LiveActivityStyle) = LiveActivityPresenter(style, model.environment.catalogLookup, IcuTextFormats)

    private fun displays(now: Instant): Map<String, LiveActivityDisplay> = records.let { all ->
        all.lessons.filter { it.status != LiveActivityStatus.pending }.associate { it.id to presenter(it.content.state.style).lesson(it.content.state, now) } +
            all.exams.filter { it.status != LiveActivityStatus.pending }
                .associate { it.id to presenter(it.content.state.style).exam(it.content.state, it.attributes.examID, now) }
    }

    /** Posts the running ones as they look now. Needs no timetable: the content carries everything. */
    fun draw(alerting: Set<String> = emptySet()) {
        if (!isLive) return
        val now = Instant.now()
        for ((id, display) in displays(now)) ReminderNotifications.notify(context, tag(id), liveNotification(context, id, display, now, alerts = id in alerting))
    }

    /** The minutes in the chip and the progress move on. */
    fun nextDraw(now: Instant): Instant? =
        if (isLive) displays(now).values.mapNotNull { it.countdown?.let { countdown -> nextMinute(now, countdown.end) } }.minOrNull() else null

    private fun end(id: String, final: LiveActivityDisplay?, dismissal: LiveActivityDismissal, now: Instant) {
        if (final != null && dismissal is LiveActivityDismissal.After) {
            ReminderNotifications.notify(
                context, tag(id), liveNotification(context, id, final, now, timeout = Duration.between(now, dismissal.date)),
            )
        } else {
            context.getSystemService(NotificationManager::class.java).cancel(tag(id), 1)
        }
    }

    private fun tag(id: String) = "live.$id"
}

/** One live update as a notification. */
internal fun liveNotification(
    context: Context, id: String, display: LiveActivityDisplay, now: Instant, alerts: Boolean = false, timeout: Duration? = null,
): android.app.Notification {
    val subject = display.subject
    val color = subject?.let { LessonTileStyle.of(it.color).background.argb }
    val text = listOfNotNull(display.caption, display.detail).joinToString(" · ")
    val ticks = display.countdown?.mode == WidgetCountdown.Mode.timer
    val isOver = display.phase == LiveActivityDisplay.Phase.finished
    val builder = NotificationCompat.Builder(context, ReminderNotifications.liveChannel)
        .setSmallIcon(R.drawable.ic_notification)
        .setContentTitle(display.title)
        .setContentText(text)
        .setContentIntent(ReminderNotifications.openIntent(context, display.link))
        .setDeleteIntent(LiveActivityReceiver.intent(context, LiveActivityReceiver.dismissed, id))
        .setCategory(NotificationCompat.CATEGORY_PROGRESS)
        .setOngoing(!isOver).setRequestPromotedOngoing(!isOver)
        // Only a start the user scheduled makes a sound.
        .setSilent(!alerts).setOnlyAlertOnce(!alerts)
        .setSortKey(if (display.isExam) "0" else "1")
        .setShowWhen(false)
    if (subject != null) builder.setLargeIcon(subjectBadge(context, subject, 48f))
    if (color != null) builder.setColor(color)
    if (timeout != null) builder.setTimeoutAfter(timeout.toMillis())
    display.countdown?.let { countdown ->
        // Seconds only under an hour and never for an exam: then our "in 1 h 30 min", drawn again every minute (Android would say "in 1h").
        if (ticks) builder.setWhen(countdown.end.toEpochMilli()).setShowWhen(true).setUsesChronometer(true).setChronometerCountDown(true)
        // The chip has room for about 7 characters.
        builder.setShortCriticalText(countdown.durationText.takeIf { it.length <= 7 } ?: display.compactText)
    }
    // The next lesson: beside the app's name where the progress line takes the style, else as a second line.
    val besideName = Build.VERSION.SDK_INT >= 36
    builder.setSubText(listOfNotNull(display.countdown?.phrase.takeIf { !ticks }, display.next.takeIf { besideName }).joinToString(" · ").ifEmpty { null })
    if (display.next != null && !besideName) builder.setStyle(NotificationCompat.BigTextStyle().bigText("$text\n${display.next}"))
    if (display.progress != null) {
        val done = (display.progressValue(now) * progressSteps).toInt()
        if (Build.VERSION.SDK_INT >= 36) builder.setStyle(
            NotificationCompat.ProgressStyle().setProgress(done)
                .addProgressSegment(NotificationCompat.ProgressStyle.Segment(progressSteps).apply { if (color != null) setColor(color) }),
        ) else builder.setProgress(progressSteps, done, false)
    }
    return builder.build()
}

private const val progressSteps = 1000

/** The plan's next boundary, and live updates the user swiped away. Not exported. */
class LiveActivityReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val services = (context.applicationContext as TabulaApplication).services
        when (intent.action) {
            boundary -> async { services.model.load(); services.liveActivities.refresh() }
            dismissed -> services.liveActivities.dismissed(intent.data!!.schemeSpecificPart)
        }
    }

    companion object {
        const val boundary = "sk.simondev.tabula.LIVE_BOUNDARY"
        const val dismissed = "sk.simondev.tabula.LIVE_DISMISSED"

        fun intent(context: Context, action: String, id: String): PendingIntent = PendingIntent.getBroadcast(
            context, 0, Intent(context, LiveActivityReceiver::class.java).setAction(action).setData(Uri.fromParts("tabula-live", id, null)),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
        )
    }
}
