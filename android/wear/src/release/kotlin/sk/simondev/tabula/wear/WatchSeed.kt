package sk.simondev.tabula.wear

import android.content.Context
import android.content.Intent
import sk.simondev.tabula.logic.widgets.WidgetSnapshot
import java.time.Instant
import java.time.ZoneId

/** Release builds ignore every extra (any app can start an exported activity). */
object WatchSeed {
    class Frozen(val snapshot: WidgetSnapshot?, val now: Instant, val zone: ZoneId, val language: String?)

    fun make(context: Context, intent: Intent): Frozen? = null

    fun store(context: Context, intent: Intent) {}
}
