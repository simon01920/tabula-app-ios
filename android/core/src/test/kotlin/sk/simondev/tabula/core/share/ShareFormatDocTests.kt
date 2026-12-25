package sk.simondev.tabula.core.share

import org.junit.jupiter.api.Test
import sk.simondev.tabula.core.RepositoryFile
import sk.simondev.tabula.core.expect
import sk.simondev.tabula.core.shouldBe

/** Keeps docs/specs/SHARE_FORMAT.md in sync with the code. */
class ShareFormatDocTests {
    private val doc = RepositoryFile.text("docs/specs/SHARE_FORMAT.md")

    @Test fun everyL10nKeyIsDocumented() {
        val keys = ShareError.allL10nKeys + ShareWarning.allL10nKeys
        keys.toSet().size shouldBe keys.size
        keys.filter { "`$it`" !in doc } shouldBe emptyList()
        expect("Total: ${keys.size} keys" in doc, "§9 total must be ${keys.size}")
    }

    @Test fun limitsAreDocumented() {
        val limits = mapOf(
            "inlineCompressedBytes" to ShareLimits.inlineCompressedBytes, "maxEnvelopeBytes" to ShareLimits.maxEnvelopeBytes,
            "maxJSONBytes" to ShareLimits.maxJSONBytes, "maxJSONDepth" to ShareLimits.maxJSONDepth, "maxSubjects" to ShareLimits.maxSubjects,
            "maxLessons" to ShareLimits.maxLessons, "maxBellSchedules" to ShareLimits.maxBellSchedules,
            "maxPeriodsPerSchedule" to ShareLimits.maxPeriodsPerSchedule, "maxTerms" to ShareLimits.maxTerms, "maxBreaks" to ShareLimits.maxBreaks,
            "maxTasks" to ShareLimits.maxTasks, "maxExams" to ShareLimits.maxExams, "maxBringListItems" to ShareLimits.maxBringListItems,
            "maxSubtasks" to ShareLimits.maxSubtasks, "maxTopics" to ShareLimits.maxTopics, "maxNameLength" to ShareLimits.maxNameLength,
            "maxNotesLength" to ShareLimits.maxNotesLength, "maxListItemLength" to ShareLimits.maxListItemLength,
            "maxEmojiLength" to ShareLimits.maxEmojiLength, "maxSystemImageLength" to ShareLimits.maxSystemImageLength,
            "maxVocabularyLength" to ShareLimits.maxVocabularyLength, "maxSpan" to ShareLimits.maxSpan,
            "maxRepeatInterval" to ShareLimits.maxRepeatInterval,
        )
        for ((name, value) in limits) expect("| `$name` | $value |" in doc, "$name = $value not documented")
    }
}
