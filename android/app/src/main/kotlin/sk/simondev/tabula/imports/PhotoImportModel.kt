package sk.simondev.tabula.imports

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import sk.simondev.tabula.core.imports.ImportParserOptions
import sk.simondev.tabula.core.imports.RecognizedTable
import sk.simondev.tabula.core.imports.TimetableImportParser
import sk.simondev.tabula.logic.imports.CalendarSingleChoices
import sk.simondev.tabula.logic.imports.ImportReview
import sk.simondev.tabula.logic.imports.hasLessonsWithoutDay
import java.io.File
import java.util.concurrent.ExecutionException
import kotlin.coroutines.coroutineContext

/**
 * The photo import pipeline: picture → text and cells ([TableReader]) → deterministic parser → [ImportReview]. One task at a time; Cancel cancels
 * it and returns to the capture choices. Nothing is written here: the review's Approve hands a payload to the share import path. Main thread
 * only; decoding, reading and parsing run elsewhere.
 */
class PhotoImportModel(stage: Stage = Stage.Capture, step: ImportStep = ImportStep.reading, image: Bitmap? = null, table: RecognizedTable? = null, review: ImportReview? = null) {
    sealed interface Stage {
        data object Capture : Stage
        /** A multi-page PDF: which page? */
        data class ChoosingPage(val pdf: File, val pageCount: Int) : Stage
        data object Processing : Stage
        data object Review : Stage
        /** A calendar file or link was read: the import preview. */
        data class Calendar(val calendar: CalendarImport) : Stage
    }

    /** Where the picture comes from. */
    sealed interface Source {
        data class Image(val bitmap: Bitmap) : Source
        data class Picked(val uri: Uri) : Source
        /** Our own copy from the camera app: deleted once read. */
        data class Camera(val file: File) : Source
        data class Pdf(val file: File, val page: Int) : Source
    }

    var stage by mutableStateOf(stage)
        private set
    var step by mutableStateOf(step)
        private set
    /** The picture being read (upright, downscaled): shown while processing and beside the review grid. */
    var image by mutableStateOf(image)
        private set
    /** What was read (cell boxes for the highlights on the image). */
    var table by mutableStateOf(table)
        private set
    var review by mutableStateOf(review)
    /**
     * The student's choice per one-time event of a calendar and the preview made from it; here, not in the preview, so they survive switching
     * Keep Up to Date on and off (STUDENT_TOOLS.md §4.1).
     */
    var calendarChoices by mutableStateOf(CalendarSingleChoices((stage as? Stage.Calendar)?.calendar?.result?.singles.orEmpty()))
    var calendarPreview by mutableStateOf((stage as? Stage.Calendar)?.calendar?.suggested)
    /** Catalog key of a problem to show (the capture screen stays). */
    var problemKey by mutableStateOf<String?>(null)
    /** A picked file or a calendar is being read or inspected (spinner over the capture choices or the link page). */
    var isOpeningFile by mutableStateOf(false)
        private set
    /** A/B weeks: the user's answer to "Which week is A?" (true = this week); null until answered. Approve needs it. */
    var weekAIsThisWeek by mutableStateOf<Boolean?>(null)
    /** The review first appears scrolled to the grid (screenshot routes). */
    var startsAtGrid = false

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var task: Job? = null
    /** The copy of the picked PDF. */
    private var pdf: File? = null

    /** What the parser is told: the user's subject names (abbreviation questions) and the app's language, most likely the timetable's too. */
    class Options(val knownSubjects: List<String>, val language: String, val defaultName: String)

    fun start(context: Context, source: Source, options: Options) {
        task?.cancel()
        isOpeningFile = false
        problemKey = null
        step = ImportStep.reading
        image = null
        stage = Stage.Processing
        task = scope.launch { run(context.applicationContext, source, options) }
    }

    /** A picked file: an image or a one-page PDF goes straight on, several pages ask first. */
    fun open(context: Context, uri: Uri, options: Options) {
        if (context.contentResolver.getType(uri) != "application/pdf") return start(context, Source.Picked(uri), options)
        task?.cancel()
        problemKey = null
        isOpeningFile = true
        task = scope.launch {
            val file = ImportImageLoader.copyPicked(context.applicationContext, uri)
            if (file == null) {
                coroutineContext.ensureActive()
                return@launch failOpening("import.error.unreadable")
            }
            deletePDF()
            pdf = file
            when (val inspection = ImportImageLoader.inspect(file)) {
                PDFInspection.Unreadable -> failOpening("import.error.unreadable")
                PDFInspection.Locked -> failOpening("import.error.pdfLocked")
                is PDFInspection.Pages -> if (inspection.count == 1) start(context, Source.Pdf(file, 0), options) else {
                    isOpeningFile = false
                    stage = Stage.ChoosingPage(file, inspection.count)
                }
            }
        }
    }

    /** A calendar file or link, straight to the import preview. */
    fun open(context: Context, source: CalendarImport.Source, options: CalendarImport.Options) {
        task?.cancel()
        problemKey = null
        isOpeningFile = true
        task = scope.launch {
            try {
                val calendar = CalendarImport.read(context.contentResolver, source, options)
                isOpeningFile = false
                calendarChoices = CalendarSingleChoices(calendar.result.singles)
                calendarPreview = calendar.suggested
                stage = Stage.Calendar(calendar)
            } catch (problem: CalendarImport.Problem) {
                failOpening(problem.key)
            }
        }
    }

    private fun failOpening(key: String) {
        isOpeningFile = false
        problemKey = key
    }

    fun cancel() {
        task?.cancel()
        task = null
        isOpeningFile = false
        stage = Stage.Capture
    }

    /** The sheet is gone: stop reading and remove the copied file. */
    fun close() {
        scope.cancel()
        deletePDF()
    }

    private fun deletePDF() {
        pdf?.delete()
        pdf = null
    }

    private suspend fun run(context: Context, source: Source, options: Options) {
        val picture = when (source) {
            is Source.Image -> source.bitmap
            is Source.Picked -> ImportImageLoader.image(context.contentResolver, source.uri)
            is Source.Pdf -> ImportImageLoader.render(source.file, source.page)
            is Source.Camera -> try {
                ImportImageLoader.decode { ImageDecoder.createSource(source.file) }
            } finally {
                source.file.delete()
            }
        } ?: return fail("import.error.unreadable")
        coroutineContext.ensureActive()
        image = picture
        step = ImportStep.finding
        val read = try {
            TableReader.read(picture, options.language)
        } catch (_: TableReader.NothingFound) {
            return fail("import.error.noText")
        } catch (_: ExecutionException) { // the recogniser failed
            coroutineContext.ensureActive()
            return fail("import.error.noText")
        }
        table = read
        step = ImportStep.understanding
        val candidate = withContext(Dispatchers.Default) {
            TimetableImportParser.parse(read, ImportParserOptions(knownSubjects = options.knownSubjects, language = options.language))
        }
        if (candidate.lessons.isEmpty()) return fail(candidate.notices.firstOrNull()?.l10nKey ?: "import.error.noLessons")
        review = ImportReview(candidate, options.defaultName, hasLessonsWithoutDay = read.hasLessonsWithoutDay(candidate))
        stage = Stage.Review
    }

    private fun fail(key: String) {
        problemKey = key
        stage = Stage.Capture
    }
}
