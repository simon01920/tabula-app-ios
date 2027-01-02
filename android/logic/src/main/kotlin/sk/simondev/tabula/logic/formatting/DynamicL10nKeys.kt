package sk.simondev.tabula.logic.formatting

import sk.simondev.tabula.core.bakalari.BakalariError
import sk.simondev.tabula.core.edupage.EduPageError
import sk.simondev.tabula.core.mais.MAISL10n
import sk.simondev.tabula.core.model.*
import sk.simondev.tabula.core.presets.ProfilePreset
import sk.simondev.tabula.core.schedule.ModificationReason
import sk.simondev.tabula.core.schoolsync.CalendarLinkProblem
import sk.simondev.tabula.core.schoolsync.ICSSchoolCalendar
import sk.simondev.tabula.core.schoolsync.SchoolSyncError
import sk.simondev.tabula.logic.components.*
import sk.simondev.tabula.logic.editors.*
import sk.simondev.tabula.logic.exams.ExamCompletionAction
import sk.simondev.tabula.logic.exams.ExamDraft
import sk.simondev.tabula.logic.exams.ExamTimeMode
import sk.simondev.tabula.logic.exams.ExamWhen
import sk.simondev.tabula.logic.exams.StudySessions
import sk.simondev.tabula.logic.grades.GradesModel
import sk.simondev.tabula.logic.reminders.ReminderKindList
import sk.simondev.tabula.logic.reminders.ReminderRuleDefaults
import sk.simondev.tabula.logic.reminders.ReminderUIKeys
import sk.simondev.tabula.logic.schoolsync.BakalariConnecting
import sk.simondev.tabula.logic.schoolsync.BakalariConnection
import sk.simondev.tabula.logic.schoolsync.CalendarLinkGuide
import sk.simondev.tabula.logic.schoolsync.EduPageConnection
import sk.simondev.tabula.logic.schoolsync.EduPageFlow
import sk.simondev.tabula.logic.schoolsync.AISPart
import sk.simondev.tabula.logic.schoolsync.AISProblem
import sk.simondev.tabula.logic.schoolsync.MAISConnection
import sk.simondev.tabula.logic.schoolsync.MAISProblem
import sk.simondev.tabula.logic.settings.ProfileChoices
import sk.simondev.tabula.logic.settings.ReminderHealthTriage
import sk.simondev.tabula.logic.settings.SettingsSummaries
import sk.simondev.tabula.logic.settings.TimeSensitiveAvailability
import sk.simondev.tabula.logic.state.BackupImportProblem
import sk.simondev.tabula.logic.state.StoreBanner
import sk.simondev.tabula.logic.state.StoreProblem
import sk.simondev.tabula.logic.tasks.TaskL10nKeys

/** Every catalog key the app builds at runtime from a value. A test asserts that each key of [allKeys] exists in the catalog. */
object DynamicL10nKeys {
    fun profile(value: UserProfile): String = "settings.profile.${value.rawValue}"
    fun periodKind(value: PeriodKind): String = "editor.bell.kind.${value.rawValue}"
    fun breakKind(value: BreakKind): String = "editor.breaks.kind.${value.rawValue}"
    fun rotationKind(value: TimetableDraft.RotationKind): String = "editor.rotation.kind.$value"
    fun lessonField(value: LessonField): String = "editor.field.${value.rawValue}"
    fun defaultView(value: TimetableViewKind): String = "editor.view.${value.rawValue}"
    fun reminderTarget(value: ReminderTarget): String = "onboarding.reminders.target.${value.rawValue}"
    fun examKind(value: ExamKind): String = "exams.kind.${value.rawValue}"

    /** Name of an attachment kind; unknown kinds (newer app versions) → "Attachment". */
    fun attachmentKind(value: AttachmentKind): String = "attachments.kind." + if (value.isKnown) value.rawValue else "unknown"

    /**
     * Spoken name of a suggested subject symbol. A symbol outside the suggestions (stored by an older version) has no key: the caller shows the
     * raw name.
     */
    fun subjectSymbol(name: String): String? = if (name in SubjectDraft.symbolSuggestions) "editor.subject.symbol.name.$name" else null

    /** A lesson field's name in the lesson detail list. */
    fun lessonDetailField(field: LessonField): String =
        "timetable.detail.field." + if (field.isKnown) field.rawValue else LessonField.bringList.rawValue

    /** Titles of the timetable-level editors listed in the options menu. */
    val managementTitleKeys = listOf("editor.timetable.title", "editor.bell.title", "editor.subjects.title", "editor.terms.title")

    /** [base] + the profile's terminology suffix (selects between two complete catalog texts). */
    fun term(base: String, terminology: ProfilePreset.Terminology): String = "$base.$terminology"

    /** Bases passed to [term] by the onboarding screens. */
    val termBases = listOf(
        "onboarding.time.title", "onboarding.time.length", "onboarding.time.firstStart", "onboarding.time.count", "onboarding.time.longBreak",
        "onboarding.time.preview.row", "onboarding.reminders.target",
    )

    /** Keys built at runtime. Files that only use whole key literals are not listed: `everyKeyLiteralInTheSourcesExists` checks those. */
    val allKeys: List<String>
        get() = listOf(
            UserProfile.knownValues.map(::profile), PeriodKind.knownValues.map(::periodKind), BreakKind.knownValues.map(::breakKind),
            TimetableDraft.RotationKind.entries.map(::rotationKind), LessonField.knownValues.map(::lessonField),
            TimetableViewKind.knownValues.map(::defaultView), ReminderTarget.knownValues.map(::reminderTarget),
            ExamKind.knownValues.map(::examKind), ExamWhen.allKeys, ExamCompletionAction.allKeys, ExamTimeMode.entries.map { it.l10nKey },
            ExamDraft.Issue.entries.map { it.l10nKey }, termBases.flatMap { base -> ProfilePreset.Terminology.entries.map { term(base, it) } },
            TimetableViewKind.knownValues.map(TimetableViewChoice::nameKey), DayChangeDraft.Kind.entries.map { it.l10nKey },
            DayChangeDraft.Issue.entries.map { it.l10nKey }, SlotDraft.Issue.entries.map { it.l10nKey }, LessonDraft.Issue.entries.map { it.l10nKey },
            SubjectDraft.Issue.entries.map { it.l10nKey }, TimetableDraft.Issue.entries.map { it.l10nKey },
            HolidayLookupModel.Notice.entries.map { it.l10nKey },
            ProfilePreset.Terminology.entries.map { it.l10nKey }, ProfileChoices.offered.map(ProfileChoices::terminologyKey),
            LessonField.knownValues.map(::lessonDetailField), managementTitleKeys,
            // Known lesson types only: an unknown type has no key and shows its raw text.
            LessonType.knownValues.mapNotNull(VisibleLessonFields::nameKey), CycleLabel.allCatalogKeys, QuickAddScope.allCatalogKeys,
            TimetableSubtitle.catalogKeys, TodayHeroText.catalogKeys, AbsencePresentation.catalogKeys, ReminderUIKeys.allKeys,
            ReminderRuleDefaults.targets.map { ReminderKindList.titleKey(it, ProfilePreset.Terminology.classLecture) }, TaskL10nKeys.allKeys,
            GradesModel.catalogKeys, StudySessions.catalogKeys,
            SubjectDraft.symbolSuggestions.mapNotNull(::subjectSymbol), AttachmentKind.knownValues.map(::attachmentKind),
            listOf(attachmentKind(AttachmentKind("future"))), widgetKeys, liveActivityKeys, ModificationReason.entries.map { it.l10nKey },
            listOf(ApplyWarnings.periodInFreeFormKey), TimeSensitiveAvailability.keys, ReminderHealthTriage.keys, SettingsSummaries.keys,
            BackupImportProblem.entries.map { it.messageKey },
            listOf(
                StoreBanner.RestoredFromBackup, StoreBanner.DiscardedIncompleteWrite, StoreBanner.ReadOnly(0), StoreBanner.SaveFailed,
                StoreBanner.ChangeRejected,
            ).flatMap { listOf(it.titleKey, it.messageKey) },
            EduPageError.allCases.map { it.l10nKey }, SchoolSyncError.allCases.map { it.l10nKey }, // SCHOOL_SYNC errors
            EduPageConnection.Problem.entries.map { it.l10nKey }, EduPageFlow.Part.entries.map { it.l10nKey },
            CalendarLinkGuide.allL10nKeys, CalendarLinkProblem.entries.map { it.l10nKey }, ICSSchoolCalendar.allL10nKeys, // CALENDAR_LINKS
            MAISL10n.allKeys, MAISProblem.entries.map { it.l10nKey }, MAISConnection.Part.entries.map { it.l10nKey }, // SCHOOL_SYNC_MAIS
            AISProblem.entries.map { it.l10nKey }, AISPart.entries.map { it.l10nKey }, CalendarLinkGuide.offerKeys, // SCHOOL_SYNC_AIS
            BakalariError.allCases.map { it.l10nKey }, BakalariConnection.Problem.entries.map { it.l10nKey }, // SCHOOL_SYNC_BAKALARI
            BakalariConnecting.closing.map(BakalariConnecting::problemTitleKey),
            listOf(StoreProblem.Unrecoverable, StoreProblem.NewerVersion(0), StoreProblem.Other("")).flatMap { listOf(it.titleKey, it.messageKey) },
        ).flatten().distinct().sorted()

    /** Keys the Today screen and the widget presenters pick at runtime by state. */
    val widgetKeys = listOf(
        "today.header.now", "today.header.next", "today.header.first", "today.header.nextLesson", "today.header.timeLeft",
        "today.header.startsIn", "today.header.dayOver", "today.header.free", "today.header.holiday", "today.header.dayCancelled",
        "today.header.nothingAhead", "today.header.tomorrow", "today.header.dayAndTime", "a11y.separator", "a11y.lesson.time",
        "a11y.lesson.room", "a11y.lesson.cancelled", "a11y.lesson.added", "a11y.lesson.modified", "a11y.lesson.modifiedReasons",
        "lesson.status.cancelled", "lesson.status.added", "lesson.status.modified", "widget.nowNext.nextShort", "widget.nowNext.later",
        "widget.nowNext.a11y.endsAt", "widget.nowNext.a11y.startsAt", "widget.open.title", "widget.open.noTimetable", "widget.open.noSnapshot",
        "widget.open.outdated", "widget.pro.title", "widget.pro.short", "shell.tab.today", "today.section.tomorrow", "today.section.dueToday",
        "widget.today.dueTomorrow", "widget.homework.name", "widget.homework.count", "widget.homework.allDone.title",
        "widget.homework.allDone.detail", "widget.homework.overdue", "widget.more", "widget.exam.name", "widget.exam.inProgress",
        "widget.exam.finished", "widget.exam.empty.detail", "exams.empty.upcoming.title", "exams.a11y.room", "a11y.task.overdue",
        "a11y.task.due", "widget.separator", "widget.nowNext.inline.current %@ %@", "widget.dayOver", "widget.nowNext.inline.next",
        "widget.countdown.left", "widget.countdown.untilStart", "widget.countdown.leftPhrase", "widget.countdown.inPhrase",
        "widget.duration.min", "widget.duration.h", "widget.duration.hm",
    )

    /** Keys the live update presenter and planner pick at runtime. The header / widget keys they share are in [widgetKeys]. */
    val liveActivityKeys = listOf(
        "liveActivity.exam.today", "liveActivity.exam.inProgress", "liveActivity.exam.finished", "liveActivity.alert.at",
    )
}
