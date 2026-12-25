"""Writes android/docs/LOGIC_TESTS.md: every Swift TimetableUITests case and the Kotlin test that covers it.
Run: py -3 android/tools/logic_tests.py      Same name = same test; the rest is MERGED / NOT_APPLICABLE below. Fails on a wrong target."""
import collections, glob, os, re, sys
ROOT = os.path.join(os.path.dirname(os.path.abspath(__file__)), "../..")
SWIFT = os.path.join(ROOT, "Packages/TimetableUI/Tests/TimetableUITests/")
KOTLIN = os.path.join(ROOT, "android/logic/src/test/kotlin/sk/simondev/tabula/logic/")

# "Swift suite.": { Kotlin "Class.test": "swift tests merged into it" }
MERGED = {
 "AttachmentFileNameTests": {"AttachmentFileNameTests.namesAreReducedToOneSafeComponent": "traversalIsReducedToTheLastComponent emptyAndWhitespaceUseTheFallback hiddenAndReservedCharactersAreNeutralised", "AttachmentFileNameTests.lengthIsCappedOnCharacterBoundariesKeepingTheExtension": "lengthIsCappedKeepingTheExtension"},
 "AttachmentLinkTests": {"AttachmentLinkTests.acceptsWebLinksLikeSwift": "acceptsWebLinks"},
 "AttachmentPolicyTests": {"AttachmentPolicyTests.liveIDsSkipTombstonedRefsAndTasksButKeepUnknownKinds": "liveIDsSkipTombstonedRefsAndTasks unknownKindRefsAreLive"},
 "FileAttachmentStoreTests": {"FileAttachmentStoreTests.importIsStoredUnderTheIDWithSanitisedName": "importDataIsStoredUnderTheIDWithSanitisedName", "FileAttachmentStoreTests.unreadableSourcesStoreNothing": "unreadableSourceStoresNothing", "FileAttachmentStoreTests.openEditorProtectionPreventsDeletionUntilClearedOrReplaced": "openEditorProtectionPreventsDeletionUntilCleared replacingAnEditorsProtectionUnprotectsStaleIDs", "FileAttachmentStoreTests.foldersAreNotImported": "foldersPackagesAndLinksAreNotImported", "FileAttachmentStoreTests.linksAreIgnoredAndTheirTargetSurvives": "symlinkedUUIDFolderIsIgnoredAndItsTargetSurvives"},
 "BugfixPass202611Tests": {"DayChangeDraftTests.startsWithTheRightKindAndLesson": "cancelledTappedLessonIsNotPreselected shortDayOnlyForBellScheduleTimetables", "LessonDraftTests.cycleWeeks": "editingWithoutWeekCycleKeepsCycleWeeks"},
 "LessonWorkIndexTests": {"LessonWorkIndexTests.aLinkedTaskBelongsToItsOccurrenceOnly": "aDanglingLinkFallsBackToTheSubjectRule", "LessonWorkIndexTests.oneOffLessonsMatchBySubjectAndAbsencesByOccurrence": "oneOffLessonsMatchBySubjectButNotByLink", "LessonWorkIndexTests.badgeTextsAndSpokenPhrases": "badgeTextsAndVoiceOverPhrases"},
 "CrossFeatureSeedTests": {"CrossFeatureSeedTests.sampleWeekBadges": "referenceWeekBadges nextWeekHasTheLinkedAssignmentAndTheChemistryExam"},
 "TodayWorkTests": {"CrossFeatureSeedTests.todayWork": "referenceMorning examHorizonAndEmptyState", "EditorLaunchTargetTests.contextsMapToEditors": "taskEditorContextIsNotATimetableEditorTarget"},
 "DesignTokenContrastTests": {"DesignTokenContrastTests.textColoursAreReadableOnEveryCard": "inkIsReadableTextOnEveryCard correctionIsReadableOnEveryCard pencilReachesBodyTextContrastOnCards checkedCheckboxUsesInkWithOnInkTick", "DesignTokenContrastTests.labelsOnFills": "labelsOnInkFill blackOnHighlighter proBadgeTextOnItsTintedCapsule"},
 "AppSymbolTests": {"AppSymbolTests.oneWellFormedSymbolPerConcept": "oneSymbolPerConcept namesAreWellFormed", "AppSymbolTests.changeAndStatusSymbols": "changeSymbolPerReason statusSymbols", "AppSymbolTests.reviewMappings": "sharedModelsUseTheTable"},
 "TimeFormatLocaleTests": {"TimeFormatLocaleTests.systemIsTheDefaultAndKeepsTheDeviceClock": "systemIsTheDefault systemKeepsTheDeviceClock", "TimeFormatLocaleTests.overrideChangesOnlyTheHourCycle": "settingOverridesTheHourCycleOnly overrideKeepsScriptRegionAndWeekStart formatterAndInjectedLocaleAgree"},
 "ValidationVisibilityTests": {"EditorBasicsTests.hintsShowFromTheStartErrorsAfterTheFirstEdit": "dayChangeMissingChoicesAreHints"},
 "ContextualDateTests": {"TimeFormatLocaleTests.contextualDatesOmitTheCurrentYearOnly": "currentYearIsOmitted otherYearIsShown yearBoundaryBothWays stylesAndLocales"},
 "LessonDraftTests": {"LessonDraftTests.blankFieldIsStoredAsAbsent": "emptyEnabledFieldIsStoredAsAbsent", "LessonDraftTests.cycleWeeks": "cycleWeeksOnlyForWeekRotation", "LessonDraftTests.newLessonUsesContextAndSubjectDefaults": "savedNewLessonValidates"},
 "SubjectDraftTests": {"SubjectDraftTests.newSubjectPicksAFreePaletteColour": "paletteColourStoresItsNameKey", "SubjectDraftTests.customColourDropsThePaletteNameAndPaletteColoursAreRecognised": "customColourDropsThePaletteName existingPaletteColourIsRecognised", "SubjectDraftTests.contrastWarningThresholdAndTileColours": "paletteColoursOfAllPacksMeetTheContrastBar"},
 "BellSetDraftTests": {"BellSetDraftTests.loadsDefaultAndOccasionalSchedules": "loadsDefaultAndVariants", "BellSetDraftTests.overlapIsAWarningAndInvertedTimesOrABlankNameBlock": "overlapIsAWarningAndInvertedTimesBlock"},
 "TimetableDraftTests": {"TimetableDraftTests.staleDraftDoesNotOverwriteABellScheduleEditedFromInsideTheEditor": "freeFormMinutesNotEditedHereKeepTheStoredValue", "TimetableDraftTests.rotationFamilyAndMinimumLengthGuards": "countsLessonsThatNeedBellPeriods", "TimetableDraftTests.switchingToBellScheduleCreatesADefaultOneOrReusesOne": "switchingToBellScheduleCreatesADefaultOne"},
 "DayChangeDraftTests": {"DayChangeDraftTests.startsWithTheRightKindAndLesson": "startsWithTheRightKind"},
 "TimetableManagementTests": {"TimetableManagementTests.lastRemainingTimetableCannotBeDeleted": "deletionGuardCountsOnlyLiveTimetables", "TimetableManagementTests.deleteRemovesEverythingOfOneTimetableAndKeepsTheOther": "deleteKeepsLinkedTasksAndExamsButDropsTheLink", "TimetableManagementTests.addCreatesAValidTimetable": "limitControlsAdding"},
 "EditorLaunchTargetTests": {"EditorLaunchTargetTests.contextsMapToEditors": "nilContextIsNil lessonAndSubjectAndDayChange newLessonCarriesDaySlotAndCycleWeek"},
 "CycleWeekSelectionTests": {"CycleWeekSelectionTests.styleAndSegments": "styleDependsOnTheCycleLength storedWeeksMapToTheSegment"},
 "EditorFieldRuleD10Tests": {"EditorBasicsTests.everyFieldIsOfferedInEditors": "editorsOfferEveryFieldWhateverTheDisplaySetting", "LessonDraftTests.fieldsHiddenInSummariesAreStillEdited": "hiddenFieldIsStillEditedAndKept changingVisibilityNeverChangesStoredValues", "LessonDraftTests.subjectCreatedFromTheLessonEditorKeepsTheDraft": "subjectCreatedWhileEditingAnExistingLessonOnlySelectsIt"},
 "BellScheduleU5bTests": {"BellSetDraftTests.loadsDefaultAndOccasionalSchedules": "occasionalSchedulesAreLoadedAndKept", "BellSetDraftTests.variantCopiesKeepPeriodIDsAndStoreValidly": "newScheduleWithoutWeekdaysIsStoredAndCanBeAssigned", "BellSetDraftTests.overlapIsAWarningAndInvertedTimesOrABlankNameBlock": "blankScheduleNameBlocksSaving", "BellSetDraftTests.periodsUsedByLessonsCannotBeRemoved": "usageCountsLessonsAndDayChanges", "BellSetDraftTests.regenerationReadsTheScheduleAndKeepsPeriodIDs": "regenerationNeverDropsAPeriodInUse"},
 "DayChangeU5bTests": {"DayChangeDraftTests.eachKindBuildsItsOverrideAndValidates": "extraLessonKeepsEveryOfferedField"},
 "EditorSaveMergeTests": {"EditorSaveMergeTests.newItemsSaveAsEdited": "newItemsAndUntouchedCompletionSaveAsEdited"},
 "LaunchArgumentsTests": {"LaunchArgumentsTests.values": "valueAfterFlag missingFlagIsNil flagWithoutValueIsNil lastOccurrenceWins otherFlagsAreIgnored flagNameMustMatchExactly"},
 "LayoutWidthTests": {"LayoutWidthTests.breakpoints": "phonesStayCompact compactSizeClassWinsOverWidth regularWindowsByWidth accessibilityTextNeverSplits", "LayoutWidthTests.columnsAndInsets": "splitColumnsFitTheExpandedMinimum sidePanelNeedsRoomForTheContent readableInsetCentresOneColumn"},
 "MergeRemoteMutationTests": {"DatabaseMutationTests.mergingIntoAnEmptyStoreAndReapplyingChangesNothing": "mergesIntoAnEmptyStoreAndReapplyingChangesNothing"},
 "OnboardingStepTests": {"OnboardingDraftTests.fourStepsInOrder": "navigationPathsPushEveryStepAfterTheRoot onlyRealStartChoicesExist"},
 "OnboardingDraftPresetTests": {"OnboardingDraftTests.profileDefaults": "secondaryDefaults elementaryHasTheShortRotationList universityIsIndividualTimesWithTermOn otherStartsWithTheSecondaryBellFallback", "OnboardingDraftTests.visibleFieldsAndReminderRulesAreDerivedFromTheProfile": "visibleFieldsAreDerivedFromTheProfile reminderRulesKeepThePresetDefaults"},
 "OnboardingDraftWeekTests": {"OnboardingDraftTests.schoolDays": "weekdayChipsFollowTheWeekStart schoolDaysReachTheTimetableAndAtLeastOneIsRequired", "OnboardingDraftTests.alternatingWeeksAnchorOnThisWeek": "sameEveryWeekHasNoRotation calendarParityGetsTheOffsetThatMakesThisWeekTheChosenOne", "OnboardingDraftTests.termDates": "termDatesCombineWithAnyPattern termValidation invalidTermIsDroppedFromAnswers"},
 "OnboardingDraftTimeTests": {"OnboardingDraftTests.lessonTimes": "bellPreviewMatchesTemplate editingChangesThePreview lateStartTruncatesButStaysValid individualTimes suggestedTimesRestoreThePreset"},
 "OnboardingDraftOutputTests": {"OnboardingDraftTests.lessonTimes": "timeAnswersReachTheTimetable", "OnboardingDraftTests.alternatingWeeksAnchorOnThisWeek": "rotationWeekStartIsTheLocaleWeekStart", "OnboardingDraftTests.everyProfileAndPatternBuildsAValidDatabase": "blankStartHasNoContentAndSampleStartDoes buildingIsDeterministic"},
 "PersistenceLaunchTests": {"PersistenceControllerTests.inMemoryLoadCountsAsNotWritten": "inMemoryLoadKeepsTheOldBehaviour"},
 "DerivedStateRebuildTests": {"DerivedStateTests.rebuildsOnlyWhatChanged": "firstBuildRebuildsEverything sameInputsRebuildNothing taskAndExamChangesKeepContextFormatterAndResolvers lessonChangeRebuildsOnlyResolvers hourCycleSettingRebuildsOnlyTheFormatter zoneChangeRebuildsEverything localeChangeRebuildsTheFormatter databaseAppearingOrVanishingRebuildsResolvers"},
 "ForegroundRefreshPolicyTests": {"ForegroundRefreshPolicyTests.refreshesWhenSomethingCouldHaveChanged": "returningFromTheBackgroundAlwaysRefreshes aShortBlipWithNothingChangedDoesNotRefresh aBlipAfterFiveMinutesRefreshes zoneLocaleOrDayChangesRefreshAtOnce nothingRefreshedYetOrClockWentBackRefreshes"},
 "ResolvedWeekEquivalenceTests": {"TimetableNavigationTests.resolvedWeekEqualsThePerCallFactories": "everyOutputMatches"},
 "LessonPresentationTests": {"LessonPresentationTests.spokenSentence": "voiceOverSentence voiceOverSentenceHonoursTheFieldRule", "DynamicL10nKeyTests.everyKeyLiteralInTheSourcesExists": "everyKeyTheUILayerUsesIsInTheCatalog"},
 "SampleContentTests": {"SampleContentTests.editsToSampleItemsAreCountedAndTheRecordRoundTrips": "editsToSampleItemsAreCountedSoTheDialogNeverPromisesTheyStay localStoresRoundTrip", "SampleContentTests.removalOnAFreshInstallKeepsSettingsAndRules": "removalOnAFreshInstallDeletesEverythingSampleAndKeepsSettingsAndRules"},
 "SettingsChoicesTests": {"SettingsChoicesTests.timeZones": "timeZoneSwitchKeepsOrSeeds timeZoneSearch"},
 "TimeSensitiveAvailabilityTests": {"TimeSensitiveAvailabilityTests.tierIsOfferedOnlyWhenSupported": "onlySupportedStatesOfferTheTier pickerOffersStandardAndAlarmWithoutTheEntitlement savedTimeSensitiveIsShownAsStandardWithAFootnote"},
 "ReminderHealthTriageTests": {"ReminderHealthTriageTests.permissionsAndDeviceSettingsRaiseTheSummary": "timeSensitiveTurnedOffInSettingsIsUserFixable", "ReminderHealthTriageTests.appSideLimitsAreTechnicalAndFocusOpensSettings": "appSideLimitsAreTechnicalDetailsOnly focusGetsAnOpenSettingsButton", "DynamicL10nKeyTests.everyDynamicKeyIsInTheCatalog": "keysAreInTheCatalog"},
 "PaletteRemapTests": {"PaletteRemapTests.subjectsTakeTheColourAtTheSameIndexAndUndoRestoresOnlyTheColour": "subjectsTakeTheColourAtTheSameIndexAndUndoRestoresThem undoRestoresOnlyTheColourOntoLiveSubjectsAndSkipsDeletedOnes", "PaletteRemapTests.ownPalettesCustomColoursAndNoOps": "timetablesWithTheirOwnPaletteAreLeftAlone applyingTheCurrentPaletteChangesNothing customColoursUseTheirPositionAndKeepUserNames"},
 "SettingsSummariesTests": {"SettingsChoicesTests.hourCycleMapsAndDegrades": "timeFormatDefaultsToSystemAndUnknownStoredValuesBehaveAsSystem", "SettingsChoicesTests.summariesCountTheActiveTimetable": "countsComeFromTheActiveTimetable enabledKindsAreCounted"},
 "SubjectOrderMutationTests": {"TimetableManagementTests.reorderAndSetActive": "timetableReorderNoOpIsDetected", "SubjectOrderMutationTests.appendingAfterTheMaximumIndexRenumbers": "appendingAfterIntMaxNeverTraps", "SubjectOrderMutationTests.moveUpAndDownForTalkBack": "moveUpAndDownForVoiceOver", "SubjectOrderMutationTests.newSubjectsGoToTheEndAndEditingKeepsTheStoredOrder": "newSubjectsGoToTheEnd editingKeepsTheStoredOrder", "SubjectOrderMutationTests.reorderWritesDenseIndicesThroughTheStamper": "quickAddAndTaskFilterFollowTheManualOrder"},
 "CellBadgeTests": {"CellBadgeTests.priorityIsCancelledThenAbsentThenExamThenTasksThenChange": "priorityIsCancelledThenExamThenTasksThenChange absentRanksBelowCancelledAboveExam", "LessonPresentationTests.statusBadges": "changeSymbolsComeFromAppSymbol", "LessonPresentationTests.fieldLinesFollowTheFieldRule": "roomUsesTheMapPin"},
 "NowLineTests": {"GridPresentationTests.nowLine": "currentLessonIsStartInclusiveEndExclusiveAndNeverCancelled gutterHourLabelsNearTheNowLabelAreHidden markerOnlyOnTodaysColumnInsideTheRange"},
 "QuickAddScopeTests": {"QuickAddTests.headerNamesTheWeeklyScope": "subtitleJoinsRangeAndRotation addLessonPrefersAFreePeriodOfTheShownDay"},
 "MarkerColourContrastTests": {"DesignTokenContrastTests.labelsOnFills": "nowLabelAndChangedTextMeetTheTextMinimum"},
 "TimetableNavigationTests": {"TimetableNavigationTests.viewChoice": "viewChoiceAndLabels"},
 "WeekStripTests": {"TimetableNavigationTests.weekStrip": "secondaryWeekHasChangeDotsAndCycleLabel holidayWeek"},
 "TodayStateTests": {"TodayStateTests.weekendHolidayAndCancelledDay": "freeFormUniversityDay"},
 "GridPresentationTests": {"GridPresentationTests.cellTextsAndSpokenLabels": "cellTextsAndVoiceOver", "GridPresentationTests.nowLine": "nowMarkerOnlyInTodaysColumnInsideTheRange"},
 "LessonDetailTests": {"EditorLaunchTargetTests.contextsMapToEditors": "editorContextIsAValue"},
 "TodayHeroTests": {"TodayHeroTests.momentsAndHoliday": "stateRoutesShowTheirMoment", "TodayHeroTests.restOfTodayNeverRepeatsTheHeroLessons": "restOfTodayExcludesTheCurrentAndPastLessons restOfTodayNeverRepeatsTheHeroLesson", "TodayHeroTests.inLessonTexts": "subtitleHasNoYearAndAFullRotationPhrase", "CrossFeatureSeedTests.todayWork": "nextExamIsTheEarliestOpenOneWithinTheHorizon"},
}
NOT_APPLICABLE = {
 "StrandedStoreMigrationTests": "moves an old store into the iOS App Group; Android has one store",
 "ScreenRouteTests": "tests dead iOS code (`ScreenRoute`)",
 "EditorBasicsTests.dateBridgeRoundTrips": "`LocalDateBridge` feeds iOS date pickers; ours take `LocalDate`",
 "LessonTileStyleTests.appearanceMapping": "maps to SwiftUI's `ColorScheme`; Android follows the system theme only",
}
# Files whose open cases belong to the reminders / widgets / intents port.
CORE_B = ("ReminderAdapter", "ReminderQAFix", "Widget", "Watch", "LiveActivity", "IntentB3", "ShareFlow", "ImportReview", "ExportPlan")

def parse(path, suite, marker, name):
    current, waiting, found = None, False, []
    for line in open(path, encoding="utf-8"):
        m = re.match(suite, line)
        if m: current = m.group(1)
        waiting = waiting or marker in line
        m = re.search(name, line) if waiting else None
        if m: found.append((current, m.group(1))); waiting = False
    return found

def main():
    kotlin = {f"{c}.{n}" for f in glob.glob(KOTLIN + "**/*.kt", recursive=True) for c, n in parse(f, r"(?:internal |private )*class (\w+)", "@Test", r"fun (\w+)")}
    names = collections.defaultdict(list)
    for test in sorted(kotlin): names[test.split(".")[1]].append(test)
    merged = {f"{suite}.{case}": target for suite, targets in MERGED.items() for target, cases in targets.items() for case in cases.split()}
    wrong = sorted({t for t in merged.values() if t not in kotlin})
    rows, count, used = [], collections.Counter(), set()
    for path in sorted(glob.glob(SWIFT + "*.swift")):
        file = os.path.basename(path)[:-6]
        rows += [f"\n## {file}\n", "| Swift | Kotlin |", "|---|---|"]
        for suite, case in parse(path, r"(?:@\w+(?:\([^)]*\))? )*(?:final |private )*(?:struct|class) (\w+)", "@Test", r"func (\w+)"):
            test = f"{suite}.{case}"
            reason = NOT_APPLICABLE.get(test) or NOT_APPLICABLE.get(suite)
            if reason: kind, text = "not applicable", f"not applicable: {reason}"
            elif test in merged: kind, text = "merged or renamed", f"in `{merged[test]}`"; used.add(test)
            elif case in names:
                target = test if test in names[case] else names[case][0]
                kind, text = "same name", f"`{target}`"
            else: kind, text = ("open (CORE-B)" if file.startswith(CORE_B) or suite.startswith(("Reminder", "MarkDone")) else "MISSING"), "**open**"
            count[kind] += 1
            if kind.startswith("open") or kind == "MISSING": print(f"{kind}: {file} {test}")
            rows.append(f"| {test} | {text} |")
    head = ["# Swift TimetableUITests and their Kotlin tests", "", "Generated by `android/tools/logic_tests.py`; do not edit.", "",
            f"{sum(count.values())} Swift tests: " + ", ".join(f"{n} {k}" for k, n in count.most_common()) + f". Kotlin `:logic` has {len(kotlin)} tests",
            "(several Swift cases are often one Kotlin test; format goldens, cloud sync and the draft rescue are Android's own)."]
    open(os.path.join(ROOT, "android/docs/LOGIC_TESTS.md"), "w", encoding="utf-8", newline="\n").write("\n".join(head + rows) + "\n")
    print(dict(count), "wrong targets:", wrong, "unused:", sorted(set(merged) - used))
    return 1 if wrong or count["MISSING"] else 0

if __name__ == "__main__": sys.exit(main())
