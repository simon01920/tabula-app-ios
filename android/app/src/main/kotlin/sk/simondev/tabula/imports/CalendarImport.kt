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
import sk.simondev.tabula.core.imports.ICSImportResult
import sk.simondev.tabula.core.imports.ICSLink
import sk.simondev.tabula.core.imports.ICSLinkProblem
import sk.simondev.tabula.core.imports.ICSSingleChoice
import sk.simondev.tabula.core.imports.draft
import sk.simondev.tabula.core.imports.payload
import sk.simondev.tabula.core.imports.suggestedChoices
import sk.simondev.tabula.core.schoolsync.CalendarLinkFeed
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendar
import sk.simondev.tabula.core.support.LocalizedText
import sk.simondev.tabula.design.*
import sk.simondev.tabula.logic.network.HttpsFetch
import sk.simondev.tabula.logic.network.readAtMost
import sk.simondev.tabula.logic.sharing.ShareImportSummary
import sk.simondev.tabula.schoolsync.CalendarLinkGuideView
import sk.simondev.tabula.sharing.ResolvedShare
import sk.simondev.tabula.sharing.clipboardText
import java.io.FileNotFoundException
import java.io.IOException

/**
 * Calendar import (STUDENT_TOOLS.md §4): an .ics file or link → `ICSImport` (core) → `ShareImportPreview` (Add as New / Replace with backup). A stage
 * of the photo import's sheet, so every import entry has it. A link can be private: never logged; a one-time import does not
 * keep it, Keep Up to Date puts it in the encrypted store (CALENDAR_LINKS.md).
 */
class CalendarImport private constructor(
    /** Every event as a lesson: the name, and the preview when the file has no one-time events. */
    val resolved: ResolvedShare,
    /** What was read, for the one-time events (STUDENT_TOOLS.md §4.1). */
    val result: ICSImportResult,
    private val context: CalendarContext,
    val link: Link?,
) {
    val notices: List<LocalizedText> = result.notices.map { it.text }

    /** What one set of choices for the one-time events (`result.singles`) gives. */
    class Preview(
        val choices: List<ICSSingleChoice>,
        /** Null = the choices cannot be imported; [problemKey] says why. */
        val resolved: ResolvedShare?,
        val problemKey: String?,
        /** Of the chosen result, also when it cannot be imported. */
        val lessonCount: Int,
        val examCount: Int,
    )

    /** Slow for big files (the summary resolves a scratch timetable): call it off the main thread. */
    fun preview(choices: List<ICSSingleChoice>): Preview {
        val draft = result.draft(choices)
        fun make(resolved: ResolvedShare?, key: String?) = Preview(choices, resolved, key, draft.lessons.size, draft.exams.size)
        return try {
            val payload = result.payload(choices)
            make(if (payload == result.payload) resolved else ResolvedShare(payload, ShareImportSummary.of(payload, context)), null)
        } catch (error: ICSImportError) {
            make(null, error.l10nKey)
        }
    }

    /** The preview of the suggestions, worked out with the file. */
    val suggested: Preview = preview(result.suggestedChoices)

    /** A link that was read, for "Keep Up to Date" (memory only, while the sheet is open). No data class, see [Source.Link]. */
    class Link(val url: String, val calendar: ICSSchoolCalendar)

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
                val data = when (source) {
                    is Source.File -> withContext(Dispatchers.IO) { readPicked(resolver, source.uri) }
                    is Source.Link -> try {
                        HttpsFetch.data(source.url, ICSImport.maxBytes)
                    } catch (_: HttpsFetch.TooLarge) {
                        throw ICSImportError.TooLarge
                    } catch (_: IOException) {
                        throw Problem("import.calendar.error.download")
                    }
                }
                parse(data, options, (source as? Source.Link)?.url)
            } catch (error: ICSImportError) {
                throw Problem(error.l10nKey)
            }
        }

        /** [link]: where [data] came from. Throws [ICSImportError]. */
        fun parse(data: ByteArray, options: Options, link: String? = null): CalendarImport {
            val result = ICSImport.result(data, options.context.timeZone, options.today, listOf(options.language), options.name, options.breakName)
            return CalendarImport(ResolvedShare(result.payload, ShareImportSummary.of(result.payload, options.context)), result, options.context,
                link?.let { url -> runCatching { Link(url, CalendarLinkFeed.read(data, listOf(options.language))) }.getOrNull() },
            )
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
fun CalendarLinkView(isLoading: Boolean, open: (String) -> Unit, leading: (@Composable () -> Unit)? = null, onProblem: (ICSLinkProblem) -> Unit) {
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
    NavigationPage(l10n("import.calendar.link"), leading = leading) {
        Disabled(isLoading) {
            Form {
                Section(l10n("import.calendar.link.field"), l10n("import.calendar.link.footer")) {
                    TextField(
                        text, { text = it }, l10n("import.calendar.link.field"), Modifier.fillMaxWidth(), prompt = "https://",   // the same in every language
                        keyboard = KeyboardOptions(KeyboardCapitalization.None, autoCorrectEnabled = false, KeyboardType.Uri, ImeAction.Go), onSubmit = ::submit,
                    )
                    Button(l10n("share.import.link.paste"), { context.clipboardText()?.let { text = it } }, icon = "doc.on.clipboard", style = ButtonStyle.BorderedProminent)
                    ButtonRow(l10n("import.calendar.link.open"), ::submit, enabled = text.isNotEmpty() && LocalEnabled.current)
                }
                Section { NavigationLink({ CalendarLinkGuideView() }) { Label(l10n("calendarLink.guide.title"), "building.columns") } }
            }
        }
        if (isLoading) Box(Modifier.fillMaxSize(), Alignment.Center) { ProgressView(size = ControlSize.Large) }
    }
}
