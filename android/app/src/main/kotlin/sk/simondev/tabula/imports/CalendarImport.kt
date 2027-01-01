package sk.simondev.tabula.imports

import android.content.ContentResolver
import android.net.Uri
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.calendar.CalendarContext
import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.imports.ICSImport
import sk.simondev.tabula.core.imports.ICSImportError
import sk.simondev.tabula.core.imports.ICSLink
import sk.simondev.tabula.core.imports.ICSLinkProblem
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.network.readAtMost
import sk.simondev.tabula.logic.sharing.ShareImportSummary
import sk.simondev.tabula.sharing.ResolvedShare
import sk.simondev.tabula.sharing.clipboardText
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Calendar import (STUDENT_TOOLS.md §4): an .ics file or link → `ICSImport` (core) → `ShareImportPreview` (Add as New / Replace with backup). A stage
 * of the photo import's sheet, so every import entry has it. A link can be private: it lives in the text field only, and is never logged or stored.
 */
class CalendarImport(val resolved: ResolvedShare, val notices: List<LocalizedText>) {
    sealed interface Source {
        data class File(val uri: Uri) : Source
        class Link(val url: String) : Source   // no data class: its text would show the link
    }

    /** Where the lessons go: the timetable's zone and the texts a file may lack. */
    class Options(val context: CalendarContext, val today: LocalDate, val language: String, val name: String, val breakName: String)

    /** Why nothing was read: the catalog key of the message. */
    class Problem(val key: String) : Exception(key)

    companion object {
        /** Loads and reads [source], off the main thread. Throws [Problem]. */
        suspend fun read(resolver: ContentResolver, source: Source, options: Options): CalendarImport = withContext(Dispatchers.Default) {
            try {
                parse(
                    when (source) {
                        is Source.File -> withContext(Dispatchers.IO) { readPicked(resolver, source.uri) }
                        is Source.Link -> try {
                            HttpsFetch.data(source.url, ICSImport.maxBytes)
                        } catch (_: HttpsFetch.TooLarge) {
                            throw ICSImportError.TooLarge
                        } catch (_: IOException) {
                            throw Problem("import.calendar.error.download")
                        }
                    },
                    options,
                )
            } catch (error: ICSImportError) {
                throw Problem(error.l10nKey)
            }
        }

        /** Throws [ICSImportError]. */
        fun parse(data: ByteArray, options: Options): CalendarImport {
            val result = ICSImport.result(data, options.context.timeZone, options.today, listOf(options.language), options.name, options.breakName)
            return CalendarImport(ResolvedShare(result.payload, ShareImportSummary.of(result.payload, options.context)), result.notices.map { it.text })
        }

        /** One byte over the limit is enough to be refused as too large. A file that cannot be read counts as damaged. */
        private fun readPicked(resolver: ContentResolver, uri: Uri): ByteArray = try {
            (resolver.openInputStream(uri) ?: throw FileNotFoundException()).use { it.readAtMost(ICSImport.maxBytes + 1) }
        } catch (_: IOException) {
            throw ICSImportError.Damaged
        } catch (_: SecurityException) {
            throw ICSImportError.Damaged
        }
    }
}

/** "Calendar Link", pushed from the import choices: paste or type, then Open Calendar. [open] gets the checked HTTPS address. */
@Composable
fun CalendarLinkView(isLoading: Boolean, open: (String) -> Unit, onProblem: (ICSLinkProblem) -> Unit) {
    val context = LocalContext.current
    var text by remember { mutableStateOf("") }
    fun submit() {
        if (text.isEmpty() || isLoading) return
        try {
            open(ICSLink.url(text))
        } catch (problem: ICSLinkProblem) {
            onProblem(problem)
        }
    }
    NavigationPage(l10n("import.calendar.link")) {
        Disabled(isLoading) {
            Form {
                Section(l10n("import.calendar.link.field"), l10n("import.calendar.link.footer")) {
                    TextField(
                        text, { text = it }, l10n("import.calendar.link.field"), Modifier.fillMaxWidth(),
                        keyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Go), onSubmit = ::submit,
                    )
                    Button(l10n("share.import.link.paste"), { context.clipboardText()?.let { text = it } }, icon = "doc.on.clipboard", style = ButtonStyle.BorderedProminent)
                    ButtonRow(l10n("import.calendar.link.open"), ::submit, enabled = text.isNotEmpty() && LocalEnabled.current)
                }
            }
        }
        if (isLoading) Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView(size = ControlSize.Large) }
    }
}
