package sk.simondev.tabula.environment

import android.content.Context
import sk.simondev.tabula.imports.cameraPhoto
import sk.simondev.tabula.timetable.export.ExportFiles
import kotlin.concurrent.thread

/**
 * At the start of a process: deletes what a killed one left in the cache (a PDF or photo being imported, a recording) and
 * shared exports over an hour old. When Android ends us while the camera app is open, the import page is gone too, so its photo is not needed.
 */
fun clearTemporaryFiles(context: Context) {
    val start = System.currentTimeMillis()
    thread {
        val left = context.cacheDir.listFiles().orEmpty().filter { it.name.startsWith("import-") || it.name.startsWith("tabula-voice-") } + cameraPhoto(context)
        for (file in left) if (file.lastModified() < start) file.delete()
        ExportFiles.clearOld(context)
    }
}
