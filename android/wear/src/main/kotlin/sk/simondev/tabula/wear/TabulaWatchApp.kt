package sk.simondev.tabula.wear

import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Log
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.wear.compose.foundation.AmbientMode
import androidx.wear.compose.foundation.rememberAmbientModeManager
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataClient
import com.google.android.gms.wearable.DataEvent
import com.google.android.gms.wearable.DataEventBuffer
import com.google.android.gms.wearable.DataItem
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import sk.simondev.tabula.design.TabulaTheme
import sk.simondev.tabula.design.l10nContext
import sk.simondev.tabula.environment.IcuTextFormats
import sk.simondev.tabula.logic.widgets.WatchPresenter
import sk.simondev.tabula.logic.widgets.WatchSnapshotTransfer
import java.io.IOException
import java.time.Instant
import java.time.ZoneId
import java.time.temporal.ChronoUnit
import java.util.concurrent.ExecutionException

// Tabula for Wear OS: read-only. The phone sends its widget snapshot through the data layer (`widgets/WatchSnapshotSender.kt` in :app);
// [WatchSessionReceiver] validates it, stores it ([WatchCache], the offline cache) and redraws the complications. The screen draws only from
// the cache, re-evaluated every minute; the live remaining time counts every second while the screen is awake.

/** The cached snapshot changed: screens read it again. */
internal object WatchModel {
    val revision = MutableStateFlow(0)

    /** Stores what the phone sent (validated) and redraws; synchronous, so a woken process does not end in between. */
    fun receive(context: Context, data: ByteArray?) {
        try {
            if (!WatchCache.store(data, context.filesDir)) return
        } catch (error: IOException) {
            Log.e("Tabula", "watch snapshot not stored", error)   // the next delivery or launch tries again
            return
        }
        NowNextComplication.refresh(context)
        revision.update { it + 1 }
    }

    /** What arrived while nothing was listening (the data layer keeps the last item). Blocks: call off the main thread. */
    fun fetch(context: Context) {
        val uri = Uri.Builder().scheme("wear").path(WatchSnapshotTransfer.path).build()
        try {
            val items = Tasks.await(Wearable.getDataClient(context).getDataItems(uri, DataClient.FILTER_LITERAL))
            val newest = try { WatchCache.newest(items.map(::bytes)) } finally { items.release() }
            receive(context, newest)
        } catch (error: ExecutionException) {
            Log.w("Tabula", "data layer not available", error)   // the cache stays
        }
    }

    fun bytes(item: DataItem): ByteArray? = DataMapItem.fromDataItem(item).dataMap.getByteArray(WatchSnapshotTransfer.key)
}

/** Woken by Google Play services when the phone's snapshot changes; runs on a background thread. */
class WatchSessionReceiver : WearableListenerService() {
    override fun onDataChanged(events: DataEventBuffer) {
        for (event in events) {
            if (event.type != DataEvent.TYPE_CHANGED || event.dataItem.uri.path != WatchSnapshotTransfer.path) continue
            Log.i("Tabula", "snapshot from the data layer")
            WatchModel.receive(this, WatchModel.bytes(event.dataItem))
        }
    }
}

class WatchActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        WatchSeed.store(this, intent)
        val seed = WatchSeed.make(this, intent)
        if (seed == null) lifecycleScope.launch(Dispatchers.IO) {
            repeatOnLifecycle(Lifecycle.State.STARTED) { WatchModel.fetch(applicationContext) }
        }
        setContent { WatchRootView(seed) }
    }
}

/** The seeded (debug) or cached snapshot, presented for the current minute. */
@Composable
internal fun WatchRootView(seed: WatchSeed.Frozen?) {
    val context = androidx.compose.ui.platform.LocalContext.current
    val revision by WatchModel.revision.collectAsState()
    val snapshot = remember(seed, revision) { if (seed != null) seed.snapshot else WatchCache.read(context.filesDir) }

    // Wear OS 6: the app stays on screen in ambient mode. Older versions show the system's blurred picture of it.
    val ambient = if (Build.VERSION.SDK_INT < 36) null else rememberAmbientModeManager()
    val isAmbient = ambient?.currentAmbientMode is AmbientMode.Ambient
    var clock by remember { mutableStateOf(Instant.now()) }
    val owner = LocalLifecycleOwner.current
    LaunchedEffect(isAmbient, owner) {
        clock = Instant.now()
        if (isAmbient) while (true) ambient?.withAmbientTick { clock = Instant.now() }   // about once a minute
        else owner.lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            while (true) {
                delay(1000 - System.currentTimeMillis() % 1000)
                clock = Instant.now()
            }
        }
    }
    val now = seed?.now ?: clock

    TabulaTheme(isDark = true, language = seed?.language ?: WatchCache.language(snapshot)) {
        val strings = l10nContext
        val zone = seed?.zone ?: ZoneId.systemDefault()
        val minute = now.truncatedTo(ChronoUnit.MINUTES)   // lesson times are whole minutes
        val display = remember(snapshot, minute, zone, strings) {
            WatchPresenter.display(snapshot, minute, zone, WatchCache.lookup(strings, null), IcuTextFormats)
        }
        WatchHomeView(display, now, isAmbient)
    }
}
