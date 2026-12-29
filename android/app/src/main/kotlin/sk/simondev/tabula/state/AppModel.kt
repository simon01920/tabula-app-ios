package sk.simondev.tabula.state

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.entitlements.EntitlementsProvider
import sk.simondev.tabula.core.model.AppSettings
import sk.simondev.tabula.core.model.EntityID
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.Timetable
import sk.simondev.tabula.core.model.ValidationIssue
import sk.simondev.tabula.core.model.validate
import sk.simondev.tabula.core.schedule.ScheduleResolver
import sk.simondev.tabula.core.sync.HybridLogicalClock
import sk.simondev.tabula.environment.AppEnvironment
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.formatting.TimetableFormatter
import sk.simondev.tabula.logic.state.sessionCleanUp
import sk.simondev.tabula.logic.state.ActiveTimetable
import sk.simondev.tabula.logic.state.CalendarEnvironment
import sk.simondev.tabula.logic.state.ClockBootstrap
import sk.simondev.tabula.logic.state.DatabaseMutation
import sk.simondev.tabula.logic.state.DerivedStateInputs
import sk.simondev.tabula.logic.state.DerivedStateRebuild
import sk.simondev.tabula.logic.state.EnvironmentFingerprint
import sk.simondev.tabula.logic.state.ForegroundRefreshPolicy
import sk.simondev.tabula.logic.state.MutationError
import sk.simondev.tabula.logic.state.MutationValidation
import sk.simondev.tabula.logic.state.MutationVerdict
import sk.simondev.tabula.logic.state.SaveOutcome
import sk.simondev.tabula.logic.state.ShellPhase
import sk.simondev.tabula.logic.state.StoreBanner
import sk.simondev.tabula.logic.state.StoreLoadOutcome
import sk.simondev.tabula.logic.state.StoreProblem
import java.time.Duration
import java.time.Instant

/** What [AppModel.apply] did. */
sealed interface ApplyResult {
    /** Applied (save scheduled). [warnings] are validation warnings the change introduced (show, never block). */
    data class Applied(val warnings: List<ValidationIssue>) : ApplyResult
    /** Refused: the change would introduce validation errors; nothing changed. */
    data class Rejected(val errors: List<ValidationIssue>) : ApplyResult
    /** Refused: the store is read-only (newer app version) or not loaded. */
    data object ReadOnly : ApplyResult
    /** The mutation itself failed (e.g. deleting an unknown ID); nothing changed. */
    data class Failed(val error: MutationError) : ApplyResult
}

/** Who asked for a change. */
enum class ApplyOrigin {
    /** The user saved a task or exam (editor Save, quick add, onboarding finish): the re-plan after it may offer the notification pre-explainer. */
    userSave,
    /** Everything else (toggles, completion, deletes, settings, notification actions). */
    other,
    /** Data merged from the cloud. Never rejected for validation errors: it already exists on another device, and a batch may reference entities of a later batch. */
    sync,
}

/** What [AppModel.observe] reports. */
sealed interface AppModelChange {
    /** The store finished loading. */
    data object Loaded : AppModelChange
    /** An accepted [AppModel.apply], with its origin. */
    data class Data(val origin: ApplyOrigin) : AppModelChange
    /** Calendar context and formatters were rebuilt (zone, locale, clock change, app in front again). */
    data object Environment : AppModelChange
}

/**
 * The app's single source of truth: owns the [TabulaDatabase] snapshot, applies every change through [apply] (stamp → validate →
 * debounced serial save) and exposes derived, read-only state for views. Main thread only.
 */
class AppModel(val environment: AppEnvironment) {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    // Stored state

    /** The current snapshot; null before loading finished or when nothing is stored yet. */
    var database by mutableStateOf<TabulaDatabase?>(null, referentialEqualityPolicy())
        private set
    var isLoading by mutableStateOf(true)
        private set
    /** Set when nothing can be shown (blocking screen; onboarding is never offered then). */
    var problem by mutableStateOf<StoreProblem?>(null)
        private set
    /** Banners in display order; the first is shown. */
    var banners by mutableStateOf<List<StoreBanner>>(emptyList())
        private set
    /** True while the stored file belongs to a newer app version. */
    var isReadOnly by mutableStateOf(false)
        private set
    /** Warnings introduced by the last accepted change. */
    var lastWarnings by mutableStateOf<List<ValidationIssue>>(emptyList())
        private set
    var lastSaveOutcome: SaveOutcome? = null
        private set
    var lastMutationLabel: String? = null
        private set

    // Derived state: each value is assigned only when its inputs changed.

    var calendarContext by mutableStateOf(CalendarEnvironment.context(AppSettings.untouchedDefaults, environment.deviceTimeZone(), environment.locale()))
        private set
    var formatter by mutableStateOf(TimetableFormatter(AppSettings.untouchedDefaults, calendarContext, environment.locale(), IcuTextFormats))
        private set
    var renderer by mutableStateOf(LocalizedTextRenderer(formatter, environment.catalogLookup))
        private set
    /** The local date of [now]. Stored, so views redraw when it changes (midnight, clock and zone changes, app in front again). */
    var today by mutableStateOf(calendarContext.localDate(of = environment.nowProvider.now()))
        private set
    /** One resolver per live timetable. */
    var resolvers by mutableStateOf<Map<EntityID<Timetable>, ScheduleResolver>>(emptyMap(), referentialEqualityPolicy())
        private set

    private var clock = environment.clockStore.load() ?: HybridLogicalClock.withRandomNode()
    private var issues: List<ValidationIssue> = emptyList()
    private var generation = 0
    private var saveTask: Job? = null
    private var loadTask: Deferred<Unit>? = null
    private var dayRolloverTask: Job? = null
    private var derivedInputs: DerivedStateInputs? = null
    private var derivedFingerprint: EnvironmentFingerprint? = null
    var lastEnvironmentRefreshAt by mutableStateOf<Instant?>(null)
        private set
    private var sceneWasInBackground = true
    private val observers = mutableListOf<(AppModelChange) -> Unit>()

    /** [action] runs after the store loaded, after every accepted change and after every environment refresh, in the order of registration. */
    fun observe(action: (AppModelChange) -> Unit) { observers += action }

    private fun report(change: AppModelChange) = observers.forEach { it(change) }

    // Read API

    /** "Now" (fixed in screenshots). */
    val now: Instant get() = environment.nowProvider.now()
    val isClockFixed: Boolean get() = environment.nowProvider.isFixed
    val entitlements: EntitlementsProvider get() = environment.entitlements
    val settings: AppSettings get() = database?.settings ?: AppSettings.untouchedDefaults
    val phase: ShellPhase get() = ShellPhase.derive(isLoading, problem, database)
    /** The timetable the app shows (settings' active one, else the first). */
    val activeTimetable: Timetable? get() = database?.let(ActiveTimetable::resolve)
    /** Live timetables in display order. */
    val timetables: List<Timetable> get() = database?.let(ActiveTimetable::ordered).orEmpty()
    fun resolver(timetableID: EntityID<Timetable>): ScheduleResolver? = resolvers[timetableID]

    // Lifecycle

    /** Loads the store once. Concurrent callers (the activity, a notification action or a worker that started the process) await the same load. */
    suspend fun load() {
        val task = loadTask ?: scope.async { performLoad() }.also { loadTask = it }
        task.await()
    }

    private suspend fun performLoad() {
        val outcome = environment.persistence.load()
        // The slow part runs beside the launch screen's first frames, not in them.
        val stored = (outcome as? StoreLoadOutcome.Loaded)?.database
        val zone = environment.deviceTimeZone(); val locale = environment.locale()
        val (found, ready) = withContext(Dispatchers.Default) {
            val context = CalendarEnvironment.context(stored?.settings ?: AppSettings.untouchedDefaults, zone, locale)
            stored?.validate().orEmpty() to (context to stored?.let { resolvers(it, context) }.orEmpty())
        }
        when (outcome) {
            is StoreLoadOutcome.Loaded -> { database = outcome.database; banners = outcome.banners; isReadOnly = outcome.isReadOnly }
            StoreLoadOutcome.Empty -> database = null
            is StoreLoadOutcome.Failed -> problem = outcome.problem
        }
        clock = ClockBootstrap.resume(environment.clockStore.load(), database, now)
        environment.clockStore.save(clock)
        issues = found
        rebuildDerived(ready = ready)
        isLoading = false
        report(AppModelChange.Loaded)
        cleanUpSessions()
    }

    /**
     * Deletes revision sessions that became pointless (after loading and on a new day). Usually there are none, and nothing is written; [apply]
     * refuses in read-only mode.
     */
    private fun cleanUpSessions() {
        database?.let { DatabaseMutation.sessionCleanUp(it, now) }?.let { apply(it) }
    }

    /** Writes pending changes now (the app leaves the screen). */
    suspend fun flush() {
        saveTask?.cancel()
        saveTask = null
        persist()
    }

    /** [flush], and whether the current snapshot is on disk: sync must never record that the cloud holds something that is not saved here. */
    suspend fun flushForSync(): Boolean {
        flush()
        return lastSaveOutcome.let { it is SaveOutcome.Saved || it is SaveOutcome.SkippedStale } || database == null
    }

    // Write API

    /**
     * Applies a change: stamps it, validates (new errors block, new warnings are returned), updates the snapshot and schedules a save.
     * Never touches the database when it returns anything but [ApplyResult.Applied].
     */
    fun apply(mutation: DatabaseMutation, origin: ApplyOrigin = ApplyOrigin.other): ApplyResult {
        if (isReadOnly || problem != null || isLoading) return ApplyResult.ReadOnly
        if (database == null && !mutation.replacesDatabase) return ApplyResult.ReadOnly
        lastMutationLabel = mutation.label
        val candidate = try {
            mutation.apply(database ?: DatabaseMutation.emptyBase, clock, now)
        } catch (error: MutationError) {
            return ApplyResult.Failed(error)
        }
        if (origin == ApplyOrigin.sync && candidate.database == database) return ApplyResult.Applied(emptyList())   // nothing new: no save, no re-plan
        val candidateIssues = candidate.database.validate()
        val verdict = MutationValidation.verdict(mutation, issues, candidateIssues)
        if (verdict is MutationVerdict.Rejected && origin != ApplyOrigin.sync) {
            show(StoreBanner.ChangeRejected)
            return ApplyResult.Rejected(verdict.newErrors)
        }
        val warnings = (verdict as? MutationVerdict.Accepted)?.newWarnings.orEmpty()
        clock = candidate.clock
        environment.clockStore.save(clock)
        database = candidate.database
        issues = candidateIssues
        lastWarnings = warnings
        generation += 1
        rebuildDerived()
        scheduleSave()
        report(AppModelChange.Data(origin))
        return ApplyResult.Applied(warnings)
    }

    /** Hides the first banner (if dismissible). */
    fun dismissBanner() {
        if (banners.firstOrNull()?.isDismissible == true) banners = banners.drop(1)
    }

    // Internals

    private fun show(banner: StoreBanner) {
        val others = banners - banner
        val index = if (others.firstOrNull()?.isDismissible == false) 1 else 0
        banners = others.take(index) + banner + others.drop(index)
    }

    private fun scheduleSave() {
        saveTask?.cancel()
        saveTask = scope.launch { delay(environment.saveDebounce); persist() }
    }

    private suspend fun persist() {
        val database = database
        if (database == null || isReadOnly) return
        val outcome = environment.persistence.save(database, generation)
        lastSaveOutcome = outcome
        when (outcome) {
            is SaveOutcome.Saved -> banners = banners - StoreBanner.SaveFailed
            is SaveOutcome.SkippedStale -> {}
            SaveOutcome.ReadOnly -> { isReadOnly = true; show(StoreBanner.ReadOnly(database.schemaVersion)) }
            is SaveOutcome.Failed -> show(StoreBanner.SaveFailed)
        }
    }

    private fun resolvers(database: TabulaDatabase, context: CalendarContext) = ScheduleResolver.all(database, context).associateBy { it.timetable.id }

    /**
     * Rebuilds only what changed. [forceEnvironment] rebuilds context and formatter even when the inputs compare equal. [ready]: resolvers
     * already built for a context.
     */
    private fun rebuildDerived(forceEnvironment: Boolean = false, ready: Pair<CalendarContext, Map<EntityID<Timetable>, ScheduleResolver>>? = null) {
        val settings = settings
        val zone = environment.deviceTimeZone()
        val locale = environment.locale()
        val inputs = DerivedStateInputs.of(settings, database, zone, locale)
        val rebuild = DerivedStateRebuild.needed(derivedInputs, inputs, forceEnvironment)
        derivedInputs = inputs
        derivedFingerprint = EnvironmentFingerprint.of(settings, zone, locale, now)
        if (rebuild.context) calendarContext = inputs.context
        if (rebuild.formatter) {
            formatter = TimetableFormatter(settings, inputs.context, locale, IcuTextFormats)
            renderer = LocalizedTextRenderer(formatter, environment.catalogLookup)
        }
        today = inputs.context.localDate(of = now)
        scheduleDayRollover(inputs.context)
        if (rebuild.resolvers) resolvers = ready?.takeIf { it.first == inputs.context }?.second ?: database?.let { resolvers(it, inputs.context) }.orEmpty()
    }

    /** Refreshes at the next midnight of the context's zone, which can differ from the device's. */
    private fun scheduleDayRollover(context: CalendarContext) {
        if (isClockFixed) return
        dayRolloverTask?.cancel()
        val wait = Duration.between(now, context.startOfNextDay(after = now)).toMillis() + 1000   // safely past midnight
        dayRolloverTask = scope.launch { delay(wait); refreshEnvironment() }
    }

    /** Rebuilds the calendar context and formatters: time zone, locale, first weekday or 12/24 h changed. */
    fun refreshEnvironment(forceEnvironment: Boolean = false) {
        if (isLoading) return   // the load builds everything
        rebuildDerived(forceEnvironment)
        lastEnvironmentRefreshAt = now
        report(AppModelChange.Environment)
        cleanUpSessions()   // the midnight refresh and every return to the app come through here
    }

    /**
     * The app is in front. After a stay in the background this always refreshes; after a short interruption (notification shade, a dialog)
     * only when zone, locale, clock, week start or day changed, or the last refresh is 5 minutes old.
     */
    fun sceneDidBecomeActive() {
        val returning = sceneWasInBackground
        sceneWasInBackground = false
        val current = EnvironmentFingerprint.of(settings, environment.deviceTimeZone(), environment.locale(), now)
        if (ForegroundRefreshPolicy.shouldRefresh(returning, derivedFingerprint, lastEnvironmentRefreshAt, current, now)) refreshEnvironment(returning)
    }

    fun sceneDidEnterBackground() { sceneWasInBackground = true }
}
