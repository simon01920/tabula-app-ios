package sk.simondev.tabula.logic.tasks

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe
import sk.simondev.tabula.logic.newID
import sk.simondev.tabula.logic.reminders.ReminderFixture
import sk.simondev.tabula.logic.withTempDirectory
import java.io.File

class TaskDraftRescueTests {
    private val today = ReminderFixture.today

    @Test fun aKeptDraftComesBackOnceWithEverythingTyped(): Unit = withTempDirectory { folder ->
        val rescue = TaskDraftRescue(File(folder, "Tabula/draft.json"))
        rescue.take(today) shouldBe null
        val draft = TaskDraft.of(ReminderFixture.weekly, today).copy(title = " Vocab", notes = "p. 4").addingSubtask("a", newID())
        rescue.keep(draft, ReminderFixture.now)
        val back = rescue.take(today)!!
        listOf(back.taskID, back.isNew, back.title, back.notes, back.dueDate, back.repeatMode, back.subtasks.map { it.title }) shouldBe
            listOf(draft.taskID, false, " Vocab", "p. 4", draft.dueDate, draft.repeatMode, listOf("a"))
        rescue.take(today) shouldBe null
    }

    @Test fun unfinishedAndDamagedDrafts(): Unit = withTempDirectory { folder ->
        val file = File(folder, "draft.json")
        val rescue = TaskDraftRescue(file)
        // No title yet, and "next lesson" without a subject: the rest is kept.
        val draft = TaskDraft.new(newID(), today, null).withDueMode(TaskDraft.DueMode.nextLesson).copy(notes = "typed")
        rescue.keep(draft, ReminderFixture.now)
        rescue.take(today)!!.let { expect(it.isNew && it.title.isEmpty() && it.notes == "typed" && it.dueMode == TaskDraft.DueMode.none) }
        file.writeText("{")
        rescue.take(today) shouldBe null
        expect(!file.exists())
        rescue.keep(draft, ReminderFixture.now)
        rescue.forget()
        rescue.take(today) shouldBe null
    }
}
