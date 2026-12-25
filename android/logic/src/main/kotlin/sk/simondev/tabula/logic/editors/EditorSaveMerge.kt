package sk.simondev.tabula.logic.editors

import sk.simondev.tabula.core.model.Exam
import sk.simondev.tabula.core.model.TaskItem
import sk.simondev.tabula.logic.exams.ExamDraft
import sk.simondev.tabula.logic.tasks.TaskDraft
import java.time.Instant

// Saving an editor's draft against what is stored NOW. The editors copy the entity once, when they open; meanwhile "Mark as Done" from a
// notification can set `completedAt`, or the item is deleted. Without a merge, Save would write the old `completedAt = null` back and
// resurrect a completed task next to its successor.
//   - completion: the STORED value wins unless the edited one differs from what the editor opened with;
//   - stored entity deleted or gone while editing an existing one → `DeletedMeanwhile`: nothing is written;
//   - a new entity (nothing stored yet) is saved as edited.

/** What to do with an editor's result. */
sealed interface EditorSaveMerge<out Entity> {
    /** Store this (the edit merged with the stored entity). */
    data class Save<Entity>(val entity: Entity) : EditorSaveMerge<Entity>
    /** The entity was deleted while the editor was open: write nothing. */
    data object DeletedMeanwhile : EditorSaveMerge<Nothing>
}

object EditorStoreMerge {
    /**
     * Merges an edited task with the [stored] one (live or tombstone, null if absent). [openedCompletedAt]: `completedAt` when the editor
     * opened.
     */
    fun task(edited: TaskItem, openedCompletedAt: Instant?, stored: TaskItem?, isNew: Boolean): EditorSaveMerge<TaskItem> = when {
        stored == null -> if (isNew) EditorSaveMerge.Save(edited) else EditorSaveMerge.DeletedMeanwhile
        stored.isDeleted -> EditorSaveMerge.DeletedMeanwhile
        else -> EditorSaveMerge.Save(edited.copy(completedAt = completion(edited.completedAt, openedCompletedAt, stored.completedAt)))
    }

    /** Merges an edited exam with the stored one (same rules as [task]). */
    fun exam(edited: Exam, openedCompletedAt: Instant?, stored: Exam?, isNew: Boolean): EditorSaveMerge<Exam> = when {
        stored == null -> if (isNew) EditorSaveMerge.Save(edited) else EditorSaveMerge.DeletedMeanwhile
        stored.isDeleted -> EditorSaveMerge.DeletedMeanwhile
        else -> EditorSaveMerge.Save(edited.copy(completedAt = completion(edited.completedAt, openedCompletedAt, stored.completedAt)))
    }

    /** The editor's value when the user changed completion in the editor, else the stored one. */
    internal fun completion(edited: Instant?, opened: Instant?, stored: Instant?): Instant? = if (edited == opened) stored else edited
}

/** The task to save, merged with [stored] (the task with this id in the database now); null while `issues` is not empty. */
fun TaskDraft.taskForSave(now: Instant, stored: TaskItem?): EditorSaveMerge<TaskItem>? =
    makeTask(now)?.let { EditorStoreMerge.task(it, openedCompletedAt, stored, isNew) }

/** The exam to save, merged with [stored] (the exam with this id in the database now); null while `issues` is not empty. */
fun ExamDraft.examForSave(stored: Exam?): EditorSaveMerge<Exam>? =
    makeExam()?.let { EditorStoreMerge.exam(it, openedCompletedAt, stored, isNew) }
