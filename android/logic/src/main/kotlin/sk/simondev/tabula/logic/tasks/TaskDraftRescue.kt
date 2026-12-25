package sk.simondev.tabula.logic.tasks

import sk.simondev.tabula.core.calendar.LocalDate
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.core.support.*
import sk.simondev.tabula.core.sync.DiskFileSystem
import java.io.File
import java.time.Instant

/**
 * Android only: photo and file pickers and viewers are other apps, and Android may end ours while one is in front (on iOS they run inside
 * the app). The open task editor's draft is written before, and offered again at the next start if the process died.
 */
class TaskDraftRescue(private val file: File) {
    /** Keeps [draft]. A due date or repetition that is not complete yet is left out rather than losing everything. */
    fun keep(draft: TaskDraft, now: Instant) {
        val named = draft.copy(title = "-")
        val task = named.makeTask(now) ?: named.withRepeatMode(TaskDraft.RepeatMode.none).withDueMode(TaskDraft.DueMode.none).makeTask(now) ?: return
        val json = jsonObject("isNew" to draft.isNew, "title" to draft.title, "task" to task)
        runCatching {
            file.parentFile?.mkdirs()
            DiskFileSystem().write(TabulaJSON.encode(json), file)
        }
    }

    /** The process is alive again: nothing to rescue. */
    fun forget() { file.delete() }

    /** The draft kept by a process that died, once. */
    fun take(today: LocalDate): TaskDraft? {
        if (!file.exists()) return null
        val draft = runCatching {
            val json = TabulaJSON.parse(file.readBytes())
            TaskDraft.of(json.need("task", TaskItem), today).copy(isNew = json.need("isNew", Decode.bool), title = json.need("title", Decode.string))
        }.getOrNull()
        forget()
        return draft
    }
}
