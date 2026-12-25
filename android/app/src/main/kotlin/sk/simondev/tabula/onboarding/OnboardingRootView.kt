package sk.simondev.tabula.onboarding

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.unit.dp
import sk.simondev.tabula.core.model.UserProfile
import sk.simondev.tabula.design.*
import sk.simondev.tabula.environment.LocalServices
import sk.simondev.tabula.environment.appModel
import sk.simondev.tabula.environment.appNavigation
import sk.simondev.tabula.imports.PhotoImportView
import sk.simondev.tabula.logic.onboarding.OnboardingDraft
import sk.simondev.tabula.logic.onboarding.OnboardingStep
import sk.simondev.tabula.logic.onboarding.StartChoice
import sk.simondev.tabula.routing.AppNavigation
import sk.simondev.tabula.sharing.ShareImportView

/**
 * School type → how to start → your week → lesson times. Shown while there is no live timetable or onboarding was never
 * completed; finishing writes the result and the shell switches to the tabs on its own. [step] and [prefill]: screenshot routes.
 */
@Composable
fun OnboardingRootView(step: OnboardingStep = OnboardingStep.schoolType, prefill: (OnboardingDraft) -> OnboardingDraft = { it }) {
    val model = appModel
    val samples = LocalServices.current.sampleContent
    val flow = remember { OnboardingFlow(model.today, step, prefill, samples.localStore) }
    NavigationStack(flow.path, { flow.path = it }, { next ->
        when (next) {
            OnboardingStep.schoolType -> SchoolTypeStep(flow)
            OnboardingStep.start -> StartStep(flow)
            OnboardingStep.week -> WeekStep(flow)
            OnboardingStep.times -> TimesStep(flow)
        }
    }) { SchoolTypeStep(flow) }
    Alert(l10n("onboarding.error.title"), flow.failureShown, { flow.failureShown = false }, l10n("onboarding.error.message"), listOf(AlertAction(l10n("onboarding.error.ok"))))
    ShareImportDuringOnboarding(flow.draft.profile)
}

/**
 * "Import a Shared Timetable…" and share links both arrive as `pendingImport`; there is no root presenter yet. The request is
 * taken out at once, so the tabs never show it again after the import finished onboarding. A newer link replaces an open one.
 */
@Composable
private fun ShareImportDuringOnboarding(profile: UserProfile?) {
    val navigation = appNavigation
    var pending by remember { mutableStateOf<AppNavigation.PendingImport?>(null) }
    LaunchedEffect(navigation.pendingImport?.id) {
        val next = navigation.pendingImport ?: return@LaunchedEffect
        navigation.dropPendingImport()
        pending = next
    }
    Sheet(pending, { pending = null }) { androidx.compose.runtime.key(it.id) { ShareImportView(it.inbound, profile) } }
}

@Composable
private fun SchoolTypeStep(flow: OnboardingFlow) = StepScaffold(
    OnboardingStep.schoolType, l10n("onboarding.schoolType.title"), l10n("onboarding.schoolType.subtitle"),
    l10n("onboarding.action.continue"), flow.draft.canAdvance(OnboardingStep.schoolType), { flow.advance(OnboardingStep.schoolType) },
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        listOf(
            UserProfile.elementary to "backpack", UserProfile.secondary to "studentdesk", UserProfile.university to "graduationcap", UserProfile.other to "sparkles",
        ).forEach { (profile, icon) ->
            val key = "onboarding.profile.${profile.rawValue}"
            OnboardingChoiceRow(l10n(key), l10n("$key.detail"), icon, flow.draft.profile == profile) { flow.draft = flow.draft.selecting(profile) }
        }
    }
    if (flow.draft.profile != null) OnboardingAbsenceCard(flow)
    AppLanguageRow(flow)
}

/** "App language: English · Change": opens the system's language page of this app. The school type is remembered first. */
@Composable
private fun AppLanguageRow(flow: OnboardingFlow) {
    val model = appModel
    val context = LocalContext.current
    val current = model.renderer.format("onboarding.language.current", model.formatter.languageName(model.formatter.locale.language))
    Box(
        Modifier.fillMaxWidth().heightIn(min = 44.dp)
            .clickable(null, null, onClickLabel = l10n("onboarding.language.hint"), role = Role.Button) {
                flow.rememberProgressForLanguageChange()
                if (model.environment.seed == null) context.startActivity(
                    // Android 12 has no language per app: there it is the system's.
                    if (Build.VERSION.SDK_INT >= 33) Intent(Settings.ACTION_APP_LOCALE_SETTINGS, Uri.fromParts("package", context.packageName, null)) else Intent(Settings.ACTION_LOCALE_SETTINGS),
                )
            }.padding(horizontal = 4.dp),
        Alignment.CenterStart,
    ) {
        AdaptiveStack(Modifier.fillMaxWidth(), spacing = 8.dp) {
            Text(current, Modifier.expands(), Font.subheadline)
            Text(l10n("onboarding.language.change"), Modifier.clearAndSetSemantics {}, Font.subheadline, Color.ink)
        }
    }
}

@Composable
private fun StartStep(flow: OnboardingFlow) {
    val model = appModel
    val navigation = appNavigation
    val samples = LocalServices.current.sampleContent
    var importingPhoto by remember { mutableStateOf(false) }
    val isSample = flow.draft.start == StartChoice.sample
    fun choose(start: StartChoice) { flow.draft = flow.draft.copy(start = start) }
    StepScaffold(
        OnboardingStep.start, l10n("onboarding.start.title"), null, l10n(if (isSample) "onboarding.start.action.lookAround" else "onboarding.action.continue"),
        flow.draft.canAdvance(OnboardingStep.start), { if (isSample) flow.lookAround(model, samples) else flow.advance(OnboardingStep.start) },
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OnboardingChoiceRow(l10n("onboarding.start.setUp"), l10n("onboarding.start.setUp.detail"), "square.and.pencil", !isSample) { choose(StartChoice.blank) }
            OnboardingChoiceRow(l10n("onboarding.start.lookAround"), l10n("onboarding.start.lookAround.detail"), "binoculars", isSample) { choose(StartChoice.sample) }
        }
        // Not further start modes but actions: a finished import finishes onboarding.
        Column(Modifier.padding(horizontal = 4.dp)) {
            OnboardingTextButton(l10n("onboarding.start.import"), { navigation.openImport(null) }, "qrcode.viewfinder", Font.subheadline, l10n("onboarding.start.import.detail"))
            OnboardingTextButton(l10n("onboarding.start.importPhoto"), { importingPhoto = true }, "doc.viewfinder", Font.subheadline, l10n("onboarding.start.importPhoto.detail"))
        }
    }
    Sheet(importingPhoto, { importingPhoto = false }) { PhotoImportView(flow.draft.profile) }
}
