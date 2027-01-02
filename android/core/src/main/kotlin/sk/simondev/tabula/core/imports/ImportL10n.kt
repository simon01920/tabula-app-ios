package sk.simondev.tabula.core.imports

object ImportL10n {
    const val questionOCRReading = "import.question.ocrReading"
    const val questionAbbreviation = "import.question.abbreviation"
    const val questionSplit = "import.question.split"
    const val questionSuggestion = "import.question.suggestion"

    val questionKeys: List<String> = listOf(questionOCRReading, questionAbbreviation, questionSplit, questionSuggestion)
    val allKeys: List<String>
        get() = questionKeys + ImportField.entries.map { it.l10nKey } + ImportConfidenceReason.entries.map { it.l10nKey } +
            ImportNotice.entries.map { it.l10nKey } + ICSImportError.allCases.map { it.l10nKey } + ICSLinkProblem.allCases.map { it.l10nKey } +
            ICSImportNotice.keys + ICSSingleChoice.entries.map { it.l10nKey }
}
