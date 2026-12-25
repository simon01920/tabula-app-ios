package sk.simondev.tabula.settings

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.net.Uri

/**
 * Targets of the About & Feedback rows.
 *
 * PLACEHOLDERS (as on iOS): there is no support mailbox, privacy page or store listing yet. Replace them before release.
 * The Rate row is absent while [reviewURL] is null (a row with nothing to show is not shown).
 */
object AppLinks {
    /** PLACEHOLDER mailbox (the reserved `.invalid` top-level domain never resolves). */
    const val feedbackEmail = "feedback@tabula-app.invalid"
    /** PLACEHOLDER privacy policy page. */
    const val privacyPolicyURL = "https://tabula-app.invalid/privacy"
    /** PLACEHOLDER until the Play listing exists. */
    val reviewURL: String? = null

    /** `mailto:` link for the feedback row; the subject names the app version. */
    fun feedbackURL(version: String?): String =
        "mailto:$feedbackEmail" + (version?.let { "?subject=" + Uri.encode("Tabula $it") } ?: "")
}

/** `openURL` and settings pages: a device without an app for [intent] does nothing, as on iOS. */
fun Context.startSafely(intent: Intent) {
    try {
        startActivity(intent)
    } catch (_: ActivityNotFoundException) {
    } catch (_: SecurityException) {
    }
}
