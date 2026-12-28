package sk.simondev.tabula.widgets

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import sk.simondev.tabula.logic.widgets.WidgetSnapshotBuildCache
import sk.simondev.tabula.logic.widgets.WidgetSnapshotStore
import sk.simondev.tabula.state.AppModel
import java.io.IOException
import kotlin.time.Duration.Companion.milliseconds

/** The one snapshot build per change, shared by the widget writer and the live updates. */
class WidgetSnapshotSource(private val context: Context, private val model: AppModel) {
    private val cache = WidgetSnapshotBuildCache()

    /** The catalog language in use; `Locale.language` is "sr" for both Serbian scripts. */
    private val language get() = context.getString(sk.simondev.tabula.l10n.R.string.catalog_language)

    /** The snapshot for the model's current state; null while the store is loading or failed to load (nothing may be written or planned then). */
    fun current(): WidgetSnapshot? {
        if (model.isLoading || model.problem != null) return null
        val locale = model.environment.locale()
        return cache.snapshot(
            model.database, model.now, model.calendarContext, model.entitlements.tier, locale, language, model.resolvers.values.toList(),
        )
    }

    /** [current], built off the main thread: a build resolves days ahead, which must not hold up the first frames of the app. */
    suspend fun prepared(): WidgetSnapshot? {
        if (model.isLoading || model.problem != null) return null
        val locale = model.environment.locale()
        val database = model.database; val now = model.now; val context = model.calendarContext; val resolvers = model.resolvers.values.toList(); val language = language
        return withContext(Dispatchers.Default) { cache.snapshot(database, now, context, model.entitlements.tier, locale, language, resolvers) }
    }
}

/**
 * Writes the widget snapshot after every accepted change, at launch, on day / zone / language changes and before the app leaves the screen, then
 * redraws the widgets and hands the file to the watch. Unchanged content is not written. Seed runs write nothing: sample data must not reach the
 * Home Screen or the watch.
 */
class WidgetSnapshotWriter(private val context: Context, private val model: AppModel, private val watch: WatchSnapshotSender) {
    val source = WidgetSnapshotSource(context, model)
    private val isLive = model.environment.seed == null
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var pending: Job? = null
    private val writing = Mutex()
    /** What the widgets already have. Read from the file once, so a launch with unchanged data writes nothing. */
    private var lastWritten: WidgetSnapshot? = null
    private var hasReadPrevious = false

    init {
        if (isLive) model.observe {
            pending?.cancel()
            pending = scope.launch { delay(800.milliseconds); scope.launch { write() } }
        }
    }

    /** A change made just before leaving the app reaches the widgets. */
    fun flushNow() {
        if (pending?.isActive != true) return
        pending?.cancel()
        scope.launch { write() }
    }

    /** Returns when the file is written and the widgets were asked to redraw. */
    suspend fun flushAndWait() {
        pending?.cancel()
        write()
    }

    private suspend fun write() = writing.withLock {
        val snapshot = source.prepared()
        if (!isLive || snapshot == null) return@withLock
        withContext(Dispatchers.IO) {
            if (!hasReadPrevious) lastWritten = WidgetSnapshotStore.read(context.filesDir)
            hasReadPrevious = true
            if (snapshot.contentOnly != lastWritten?.contentOnly) try {
                WidgetSnapshotStore.write(WidgetSnapshotStore.encode(snapshot), context.filesDir)
                lastWritten = snapshot
            } catch (error: IOException) {
                Log.e("Tabula", "widget snapshot not written", error)   // tried again at the next trigger
                return@withContext
            }
            // Also when unchanged: a watch paired or set up after the last change still gets it.
            try {
                watch.send(WidgetSnapshotStore.file(context.filesDir).readBytes())
            } catch (error: IOException) {
                Log.e("Tabula", "widget snapshot not read for the watch", error)
            }
        }
        // Also when nothing changed: the clock, the zone or the language may have.
        WidgetRedraw.now(context)
    }
}
