package sk.simondev.tabula.sharing

import android.content.Context
import android.graphics.Bitmap
import android.net.ConnectivityManager
import com.google.zxing.WriterException
import com.google.zxing.qrcode.decoder.ErrorCorrectionLevel
import com.google.zxing.qrcode.encoder.Encoder
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.share.ShortCode
import sk.simondev.tabula.logic.sharing.ShareService
import sk.simondev.tabula.logic.sharing.ShareServiceException
import sk.simondev.tabula.logic.sharing.ShareServiceProblem
import java.io.IOException
import java.net.HttpURLConnection
import java.net.SocketTimeoutException
import java.net.URL

/**
 * The share service's client. No cookies, no cache, no device details: only the envelope is sent. Both functions throw [ShareServiceException].
 */
class ShareServiceClient(private val context: Context) {
    /** Stores [envelope] for 30 days and returns its code. */
    suspend fun upload(envelope: String): ShortCode = send(ShareService.uploadURL, ShareService.uploadBody(envelope), ShareService::decodeUpload)

    /** The envelope stored under [code]. */
    suspend fun fetch(code: ShortCode): String = send(ShareService.fetchURL(code), null, ShareService::decodeFetch)

    private suspend fun <T> send(url: String, body: ByteArray?, decode: (Int, ByteArray) -> T): T = withContext(Dispatchers.IO) {
        val connection = URL(url).openConnection() as HttpURLConnection
        try {
            connection.connectTimeout = ShareService.requestTimeoutSeconds * 1000
            connection.readTimeout = ShareService.requestTimeoutSeconds * 1000
            connection.useCaches = false
            connection.setRequestProperty("User-Agent", "Tabula") // the system's names the device
            if (body != null) {
                connection.doOutput = true // POST
                connection.setRequestProperty("Content-Type", "application/json")
                connection.setFixedLengthStreamingMode(body.size)
                connection.outputStream.use { it.write(body) }
            } else {
                connection.setRequestProperty("Accept", "application/json")
            }
            val status = connection.responseCode
            // One byte more than allowed, so the decoder sees that it is too long.
            val data = (if (status < 400) connection.inputStream else connection.errorStream)?.use { it.readNBytes(ShareService.maxResponseBytes + 1) } ?: ByteArray(0)
            decode(status, data)
        } catch (_: SocketTimeoutException) {
            throw ShareServiceException(ShareServiceProblem.timedOut)
        } catch (_: IOException) {
            val isOnline = context.getSystemService(ConnectivityManager::class.java).activeNetwork != null
            throw ShareServiceException(if (isOnline) ShareServiceProblem.unavailable else ShareServiceProblem.offline)
        } finally {
            connection.disconnect()
        }
    }
}

object QRCodeRenderer {
    /** A QR code of [text], one pixel per module; null when it does not fit one code. */
    suspend fun image(text: String): Bitmap? = withContext(Dispatchers.Default) {
        try {
            // M (15 % recovery) whenever it fits (2331 bytes at version 40), else L (2953 bytes, `SharePlan.qrByteCapacity`).
            val matrix = Encoder.encode(text, if (text.toByteArray().size <= 2331) ErrorCorrectionLevel.M else ErrorCorrectionLevel.L).matrix
            val pixels = IntArray(matrix.width * matrix.height) { if (matrix.get(it % matrix.width, it / matrix.width).toInt() == 1) 0xFF000000.toInt() else -1 }
            Bitmap.createBitmap(pixels, matrix.width, matrix.height, Bitmap.Config.ARGB_8888)
        } catch (_: WriterException) {
            null
        }
    }
}
