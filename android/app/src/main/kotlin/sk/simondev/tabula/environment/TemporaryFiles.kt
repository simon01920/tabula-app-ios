package sk.simondev.tabula.environment

import android.content.Context
import sk.simondev.tabula.imports.cameraPhoto
import sk.simondev.tabula.timetable.export.ExportFiles
import kotlin.concurrent.thread

/**
 * At the start of a process: deletes what a killed one left in the cache (a PDF being imported, a recording), and shared exports
 * and camera photos over an hour old (Android may have ended us while the camera app was open: that photo is still to be read).
 */
fun clearTemporaryFiles(context: Context) {
    val start = System.currentTimeMillis()
    thread {
        for (file in context.cacheDir.listFiles().orEmpty())
            if ((file.name.startsWith("import-") || file.name.startsWith("tabula-voice-")) && file.lastModified() < start) file.delete()
        ExportFiles.clearOld(context)
        cameraPhoto(context).let { if (it.lastModified() < start - 60 * 60 * 1000L) it.delete() }
    }
}
