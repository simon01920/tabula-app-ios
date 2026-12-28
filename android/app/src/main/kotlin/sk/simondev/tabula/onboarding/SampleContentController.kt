package sk.simondev.tabula.onboarding

import android.content.SharedPreferences
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import sk.simondev.tabula.core.model.TabulaDatabase
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.core.support.TabulaJSON
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.logic.formatting.LocalizedTextRenderer
import sk.simondev.tabula.logic.onboarding.*
import sk.simondev.tabula.state.AppModel
import sk.simondev.tabula.state.ApplyResult

/** [OnboardingLocalStore] in the app's preferences: on this device only, never in the synced database. */
private class PreferencesOnboardingLocalStore(private val preferences: SharedPreferences) : OnboardingLocalStore {
    // An unreadable record means no banner; the sample then stays as ordinary data.
    override fun loadSample() = preferences.getString(OnboardingLocalStore.sampleKey, null)
        ?.let { runCatching { TabulaJSON.decode(SampleContentRecord, it.toByteArray()) }.getOrNull() }
    override fun saveSample(record: SampleContentRecord?) = preferences.edit { putString(OnboardingLocalStore.sampleKey, record?.let { TabulaJSON.encodeToString(it) }) }
    override fun loadPendingProfile() = preferences.getString(OnboardingLocalStore.pendingProfileKey, null)?.let(::UserProfile)
    override fun savePendingProfile(profile: UserProfile?) = preferences.edit { putString(OnboardingLocalStore.pendingProfileKey, profile?.rawValue) }
}

/** The sample content "Just look around" created, until the user removes or keeps it. */
class SampleContentController(private val model: AppModel) {
    val localStore: OnboardingLocalStore = PreferencesOnboardingLocalStore(model.environment.preferences)

    /** The sample content still offered for removal. */
    var record by mutableStateOf(localStore.loadSample())
        private set

    /** Records (or forgets, null) the sample content. */
    fun remember(record: SampleContentRecord?) {
        this.record = record
        localStore.saveSample(record)
    }

    /** The record while its timetable is live in [database]. */
    fun activeRecord(database: TabulaDatabase?): SampleContentRecord? = record?.takeIf { database != null && SampleContent.isActive(it, database) }

    /** Removes the sample content; false when the change was refused (nothing changed, the banner stays). */
    fun remove(): Boolean {
        val database = model.database
        val mutation = SampleContent.removalMutation(record ?: return false, database ?: return false)
        if (mutation != null && model.apply(mutation) !is ApplyResult.Applied) return false
        remember(null)   // removed, or already gone
        return true
    }

    /** Screenshot route: marks the active timetable as sample content. */
    fun markActiveTimetableAsSample() {
        val database = model.database ?: return
        remember(SampleContent.record((model.activeTimetable ?: return).id, database))
    }
}

/** "This is sample data · Remove" above the tabs, with a confirmation; closing it keeps the sample as ordinary data. */
@Composable
fun SampleDataBanner() {
    val model = appModel
    val samples = LocalServices.current.sampleContent
    var confirming by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    val record = samples.activeRecord(model.database)
    if (record != null) Row(
        Modifier.fillMaxWidth().background(Color.bar).padding(top = LocalSafeArea.current.top).padding(horizontal = 16.dp, vertical = 6.dp),
        Arrangement.spacedBy(8.dp),
    ) {
        AdaptiveStack(Modifier.weight(1f), spacing = 10.dp) {
            Label(l10n("sample.banner.title"), "sparkles", Modifier.expands(), Font.subheadline.semibold())
            Button({ confirming = true }, style = ButtonStyle.Bordered) { Text(l10n("sample.banner.remove"), TallRow.padding(vertical = 12.dp)) }
        }
        IconButton("xmark", l10n("store.banner.dismiss"), { samples.remember(null) }, Modifier.align(Alignment.Top), font = Font.subheadline, hint = l10n("sample.banner.dismiss.hint"))
    }
    ConfirmationDialog(
        l10n("sample.remove.title"), confirming, { confirming = false }, record?.let { r -> model.database?.let { removalMessage(SampleContent.impact(r, it), model.renderer) } },
        listOf(
            AlertAction(l10n("sample.remove.confirm"), AlertAction.Role.Destructive) { if (!samples.remove()) failed = true },
            AlertAction(l10n("editor.common.cancel"), AlertAction.Role.Cancel),
        ),
    )
    Alert(l10n("sample.remove.failed.title"), failed, { failed = false }, l10n("onboarding.error.message"), listOf(AlertAction(l10n("onboarding.error.ok"))))
}

/** "Everything you created yourself stays" only while removing deletes no addition or edit of the user. */
private fun removalMessage(impact: SampleContent.RemovalImpact, renderer: LocalizedTextRenderer): String = listOfNotNull(
    renderer.string(if (impact.keepsAllUserWork) "sample.remove.message" else "sample.remove.message.scope"),
    if (impact.addedByUser > 0) renderer.format("sample.remove.addedByUser", impact.addedByUser) else null,
    if (impact.changedByUser > 0) renderer.format("sample.remove.changedByUser", impact.changedByUser) else null,
    if (impact.unlinkedItems > 0) renderer.format("sample.remove.unlinked", impact.unlinkedItems) else null,
).joinToString("\n\n")
