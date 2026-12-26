package sk.simondev.tabula.widgets

import android.content.Context
import android.util.Log
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import sk.simondev.tabula.logic.widgets.WatchSnapshotTransfer

/**
 * Sends the widget snapshot to a Wear OS watch: one data item, latest wins. The data layer keeps it for a watch that connects or installs
 * the app later and does nothing when the bytes did not change. Without Google Play services or the Wear OS app the call fails and only logs.
 */
class WatchSnapshotSender(private val context: Context) {
    fun send(data: ByteArray) {
        if (!WatchSnapshotTransfer.canSend(data)) return
        val request = PutDataMapRequest.create(WatchSnapshotTransfer.path).apply { dataMap.putByteArray(WatchSnapshotTransfer.key, data) }
        Wearable.getDataClient(context).putDataItem(request.asPutDataRequest().setUrgent())
            .addOnSuccessListener { Log.d("Tabula", "snapshot in the data layer for a watch") }
            .addOnFailureListener { Log.i("Tabula", "snapshot not sent to a watch: ${it.message}") }
    }
}
