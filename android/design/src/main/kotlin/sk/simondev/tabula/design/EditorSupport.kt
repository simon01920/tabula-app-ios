package sk.simondev.tabula.design

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue

/**
 * `EditorScaffold`: a sheet page with Cancel / Save and a [Form]. [content] gets the draft and a function that changes
 * it. Unsaved edits ([startsDirty], [isBusy] too) block the swipe down and make Cancel and back ask first. [onSave]
 * applies the draft and closes the sheet itself (`LocalDismiss`). [result]: sections shown first (a refused save).
 */
@Composable
fun <Draft> EditorScaffold(
    title: String, initial: Draft, canSave: (Draft) -> Boolean, onSave: (Draft) -> Unit,
    isBusy: Boolean = false, startsDirty: Boolean = false, confirmTitle: String = l10n("editor.common.save"),
    result: (@Composable () -> Unit)? = null,
    content: @Composable (draft: Draft, edit: (Draft) -> Unit) -> Unit,
) {
    // null = unchanged, so a new `initial` still shows.
    var edited by remember { mutableStateOf<Draft?>(null) }
    var confirming by remember { mutableStateOf(false) }
    val current = edited ?: initial
    val guarded = isBusy || startsDirty || (edited != null && edited != initial)
    val dismiss = LocalDismiss.current
    InteractiveDismissDisabled(guarded) { confirming = true }
    NavigationPage(
        title,
        leading = { ToolbarButton(null, l10n("editor.common.cancel"), { if (guarded) confirming = true else dismiss() }) },
        trailing = { ToolbarButton(null, confirmTitle, { onSave(current) }, enabled = !isBusy && canSave(current), bold = true) },
    ) {
        CompositionLocalProvider(LocalEditorErrorsVisible provides (edited != null)) {
            Form { result?.invoke(); content(current) { edited = it } }
        }
    }
    ConfirmationDialog(
        l10n("editor.common.discard.title"), confirming, { confirming = false },
        l10n(if (isBusy) "editor.common.discard.busyMessage" else "editor.common.discard.message"),
        listOf(
            AlertAction(l10n("editor.common.discard"), AlertAction.Role.Destructive) { dismiss() },
            AlertAction(l10n("editor.common.keepEditing"), AlertAction.Role.Cancel),
        ),
    )
}
