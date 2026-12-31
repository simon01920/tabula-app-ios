package sk.simondev.tabula.environment

import android.content.Context
import sk.simondev.tabula.timetable.export.ExportFiles
import kotlin.concurrent.thread

/** At the start of a process: deletes what a killed one left in the cache (a PDF being imported, a recording) and shared exports over an hour old. */
fun clearTemporaryFiles(context: Context) {
    val start = System.currentTimeMillis()
    thread {
        for (file in context.cacheDir.listFiles().orEmpty())
            if ((file.name.startsWith("import-") || file.name.startsWith("tabula-voice-")) && file.lastModified() < start) file.delete()
        ExportFiles.clearOld(context)
    }
}
