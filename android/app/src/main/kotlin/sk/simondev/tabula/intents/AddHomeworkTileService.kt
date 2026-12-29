package sk.simondev.tabula.intents

import android.annotation.SuppressLint
import android.app.PendingIntent
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.service.quicksettings.TileService
import sk.simondev.tabula.MainActivity

/** The Quick Settings tile "Add Homework" (iOS: the control): the same screen as the launcher shortcut, after unlocking. */
class AddHomeworkTileService : TileService() {
    override fun onClick() {
        super.onClick()
        if (isLocked) unlockAndRun(::open) else open()
    }

    @SuppressLint("StartActivityAndCollapseDeprecated")   // the only one before Android 14
    private fun open() {
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("tabula://open/new-task"), this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (Build.VERSION.SDK_INT >= 34) startActivityAndCollapse(PendingIntent.getActivity(this, 0, intent, PendingIntent.FLAG_IMMUTABLE))
        else @Suppress("DEPRECATION") startActivityAndCollapse(intent)
    }
}
