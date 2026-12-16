# Steward V0.4.0 自动化测试明细

本表由 Gradle 和 pytest 生成的 JUnit XML 汇总，保留原始用例名及报告中的秒数。单个用例显示为 0.000 秒表示耗时低于报告精度。环境、警告和待真机核验项见 [验收报告](VERIFICATION.md)。

## Android · 244 项

### ActionLedgerTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 1 | `aUniqueArticleTitleInAListOutranksTheSharedApplicationHeader` | 2.471 | 通过 |
| 2 | `unlabelledGestureNeedsARealReceiptMatchingDraftAndSingleRegistration` | 0.075 | 通过 |
| 3 | `recordsPublishAndSendUsingLivePackageAndExistingEditorValue` | 0.068 | 通过 |
| 4 | `replySummariesAreFilteredOnWriteAndAgainOnReadWithPackageDateAndCountLimits` | 0.081 | 通过 |
| 5 | `resolvedIdAndComposerEvidenceDistinguishCommentTabFromSubmission` | 0.036 | 通过 |
| 6 | `twoNotesHaveDistinctTargetsAndReopeningTheFirstAfterCompactionDoesNotResend` | 0.042 | 通过 |


### AgentRuntimeTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 7 | `finishWritesSummaryToTheTaskLogWithoutCreatingATicket` | 0.401 | 通过 |
| 8 | `unmatchedFileSuppliesOnlyMetadataAndExplicitHandoffStagesOriginalOffline` | 0.182 | 通过 |
| 9 | `automatedRepliesAloneDoNotOptFilesIntoAgentProcessing` | 0.095 | 通过 |
| 10 | `observationModeNeverInvokesTheModelForUnmatchedFiles` | 0.104 | 通过 |
| 11 | `matchingLocalIgnoreSkillRetainsPriorityOverTheAgent` | 0.103 | 通过 |
| 12 | `unmatchedAuthorizedExternalWindowRunsOnceWithoutOwnUiFeedback` | 0.104 | 通过 |


### AndroidWakeTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 13 | `earlyCallbackAfterClockRollbackQueuesOneReplacementForTheSameDeadline` | 0.055 | 通过 |
| 14 | `dismissDuringWorkerExecutionCannotCancelTheWorkerOrAnyOtherWait` | 0.073 | 通过 |
| 15 | `humanActionsArePrivateImmutableOneShotAndBoundToTheExactDeadline` | 0.021 | 通过 |
| 16 | `oneShotUsesOnlyTaskAndDeadlineWithStableRecoveryKeyAndNoPeriodicWork` | 0.025 | 通过 |
| 17 | `disabledOrExpiredNotificationsNeverSuppressTheOneShotTimeout` | 0.017 | 通过 |


### ConsoleTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 18 | `previousSettingsGainMaxAndOnlySupportedEffortsCanBeSaved` | 0.044 | 通过 |
| 19 | `consoleOpensWithObservationDefaultsAndExplicitControls` | 1.712 | 通过 |
| 20 | `serviceAutostartWithoutShizukuIsSilentAndDoesNotReplaceALiveDisplay` | 0.107 | 通过 |
| 21 | `foregroundSessionSurvivesActivityUntilTheServiceIsDestroyed` | 0.189 | 通过 |
| 22 | `reasoningPickerDefaultsToMaxSavesSelectionAndRestoresItOnReopen` | 0.32 | 通过 |
| 23 | `flashIsTheDefaultAndSettingsKeepCustomModelAndFolder` | 0.02 | 通过 |
| 24 | `dailyLimitsAndDisplayAutostartAreExplicitAndPersistAcrossReopen` | 0.293 | 通过 |
| 25 | `productionRuntimeRecoversInterruptedActionsAndMergesTheOfflineDemo` | 2.082 | 通过 |


### ContextMemoryTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 26 | `rememberedFactReachesNextRequestAndFutureTaskWithNoAdditionalModelCall` | 0.06 | 通过 |
| 27 | `historyBoundsEscapedTextAndStripsCredentials` | 0.05 | 通过 |
| 28 | `historyFiltersAllThreeIdentityFieldsAndExcludesTheCurrentBatch` | 0.05 | 通过 |


### core.InterruptCoalescerTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 29 | `earlyFlushUsesLastMessageAndUnicodeLength` | 0.005 | 通过 |
| 30 | `busyChatHitsTenSecondHardLimitThenStartsANewWindow` | 0.003 | 通过 |
| 31 | `identicalTitlesFromTwoNotificationKeysNeverShareContent` | 0.002 | 通过 |
| 32 | `fourFragmentsBecomeOneBatchAfterSlidingQuietWindow` | 0.003 | 通过 |
| 33 | `bucketsSeparatePackagesAndChatsAndIgnoreReofferedRow` | 0.001 | 通过 |
| 34 | `manualDrainCancelsTimersWithoutDuplicateEmission` | 0.002 | 通过 |


### core.NonBlockingLaneSchedulerTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 35 | `sameDisplayIsExclusiveAndAnotherDisplayIsIndependent` | 0.004 | 通过 |
| 36 | `threeConsecutiveUnchangedResultsParkAndProgressResetsCount` | 0.0 | 通过 |
| 37 | `failedJobReleasesDisplayAndLaneWhilePreservingCause` | 0.003 | 通过 |
| 38 | `FIFOWithinAConversationAndOtherChatsKeepRunning` | 0.001 | 通过 |
| 39 | `cancellingQueuedJobDoesNotAllowOvertakingItsPredecessor` | 0.002 | 通过 |
| 40 | `cancellingActiveJobAdvancesTheSameLane` | 0.002 | 通过 |


### core.ProtocolTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 41 | `navigationAcceptsAuthorizedBusinessButtonWordsButStillNeedsAGoalAndLabels` | 0.001 | 通过 |
| 42 | `commandDefaultsToNonExecutingAndAcceptsChineseAttachment` | 0.0 | 通过 |
| 43 | `triggerFiltersPackageAndMatchesCaseInsensitively` | 0.0 | 通过 |
| 44 | `blueprintInvoiceSkillDecodesAndMatchesOnlySpecifiedKinds` | 0.0 | 通过 |
| 45 | `rejectPathTraversalAndWindowsReservedNames` | 0.001 | 通过 |
| 46 | `rejectInvalidIdentifiersStrategiesAndEmptyCommands` | 0.0 | 通过 |
| 47 | `actionsRequireAnchorsAndRestrictRpcPathsAndUriSchemes` | 0.0 | 通过 |
| 48 | `ticketWireKeysAndEpochSecondsArePreserved` | 0.001 | 通过 |
| 49 | `rpcAllowsSingleToolNamesAndRejectsRedirectsTraversalAndNonInboxAttachments` | 0.001 | 通过 |


### core.TopologyTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 50 | `ignoresUnsuccessfulAndInvalidTransitions` | 0.001 | 通过 |
| 51 | `fasterMultiStepRouteWinsOverDirectTransitionAndCycles` | 0.0 | 通过 |
| 52 | `fingerprintUsesUtf8Sha256AndOrderedAnchors` | 0.0 | 通过 |


### DailyBudgetTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 53 | `concurrentRuntimeInstancesReserveOnlyTheAllowedCallsAndKeepEveryUsage` | 0.043 | 通过 |
| 54 | `aFailedHttpRequestStillUsesTheLastCall` | 0.022 | 通过 |
| 55 | `navigationAndNotificationShareActualReportedUsageAndStopBeforeAnotherPost` | 0.028 | 通过 |
| 56 | `negativeUsageAndLongOverflowCannotRefundTokens` | 0.019 | 通过 |
| 57 | `lateUsageIsChargedToTheRequestDateAndCannotResetTheNewDay` | 0.027 | 通过 |


### DisplayFlagsTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 58 | `shellRequestsDecorationsAndTrustedTouchWithoutDroppingTheBaseFlags` | 0.001 | 通过 |
| 59 | `localDisplayRequestsOnlyTheOriginalFlags` | 0.0 | 通过 |
| 60 | `unrelatedFailureIsNotRetried` | 0.001 | 通过 |
| 61 | `localFailureNeverRetries` | 0.0 | 通过 |
| 62 | `rejectedDecorationsStillSucceedsWithCoreEnhancedFlags` | 0.0 | 通过 |
| 63 | `android14RequestsLocalImeDecorationsAndOwnFocusWithoutBlockingTopFocus` | 0.0 | 通过 |
| 64 | `fallbackNullOrExceptionEndsCreation` | 0.001 | 通过 |
| 65 | `rejectedOrNullEnhancedRequestFallsBackThroughCoreEnhancedToBase` | 0.0 | 通过 |


### DisplayIdentityTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 66 | `wrongShellPackageUidIsRejected` | 0.014 | 通过 |
| 67 | `shellWorkerUsesItsOwnPackageContextInsteadOfSteward` | 0.022 | 通过 |
| 68 | `localOrRootProcessCannotSelectShellContext` | 0.014 | 通过 |


### EpisodeLoopTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 69 | `closingStepPersistsTerminalResultAndNeverReplaysAClosedTask` | 0.051 | 通过 |
| 70 | `undeliveredImageAtBoundaryGetsANoteAndCallIdsCanRestartInANewEpisode` | 0.008 | 通过 |
| 71 | `cancellationLeavesDurableFenceAndRestartDoesNotReplay` | 0.002 | 通过 |
| 72 | `twoScratchpadLimitSurvivesEpisodeBoundary` | 0.002 | 通过 |
| 73 | `scratchpadChecksBothLengthsAndDoesNotResetOrAdvanceThePageStallGuard` | 0.003 | 通过 |
| 74 | `serializedTextBoundaryIsStrictAndImageHistoryRetainsTheNewestTwoAcrossGroupedTurns` | 0.0 | 通过 |
| 75 | `uncertainSubmissionBlocksFurtherWritesUntilReadAndReplyCannotReplayAcrossEpisodes` | 0.002 | 通过 |
| 76 | `finishOrIgnoreCannotReportSuccessUntilAnUnconfirmedActionIsChecked` | 0.002 | 通过 |


### FactMemoryTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 77 | `invalidArgumentsCannotOverwriteAValidFact` | 0.027 | 通过 |
| 78 | `writesAndSearchAreRestrictedToCurrentAuthorizedScopes` | 0.036 | 通过 |
| 79 | `serializedBudgetCountsEscapingAndNeverSplitsEmoji` | 0.039 | 通过 |
| 80 | `noCredentialsInAnyFieldOrReceiptAndRecheckAfterSecretRotation` | 0.029 | 通过 |
| 81 | `matchRanksDistinctKeywordCoverageAboveRecencyAndConversationHints` | 0.039 | 通过 |
| 82 | `overwriteKeepsOneIdRefreshesIndexAndExpiresBeforePruning` | 0.035 | 通过 |


### FileContextTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 83 | `onlyStatMetadataReachesTheModelForAnUnmatchedFile` | 0.003 | 通过 |
| 84 | `traversalAbsoluteReferencesAndNonFileEventsReturnOnlyAStatus` | 0.001 | 通过 |
| 85 | `missingFilesAndDirectoriesNeverGetInventedSizes` | 0.002 | 通过 |


### FlashTransportTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 86 | `longAssistantMessageAndMultipleToolResultsSurviveRealHttpRoundTrip` | 0.12 | 通过 |
| 87 | `oversizeOrTruncatedTurnIsNeverDispatched` | 0.099 | 通过 |
| 88 | `taskDeadlineAcceptsSlowWorkAndCancelsAtFiveMinutes` | 0.031 | 通过 |
| 89 | `modelAndPcDeadlinesAreIndependent` | 0.004 | 通过 |
| 90 | `allThreeEffortsReachNotificationAndNavigationCalls` | 0.017 | 通过 |
| 91 | `plainTextTurnIsRetainedWhenRequestingAnExplicitFinish` | 0.005 | 通过 |


### HandoffTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 92 | `packedContextSpillsOnlyAbove512KiBAndReconstructsOriginalUtf8WithoutTruncation` | 1.292 | 通过 |
| 93 | `ownerInstructionsAndReportKeepTopicWordsInFullAndCompactHandoffs` | 0.033 | 通过 |
| 94 | `sensitiveTextAndKeysAreRedactedAcrossHistoryBatchUiTraceAndDiagnostic` | 0.025 | 通过 |
| 95 | `ambiguousCommandPreservesAttachmentReferencesWithoutMixingNamesakes` | 0.025 | 通过 |
| 96 | `displaySelectionUsesTheActiveScreenAndRejectsStaleExplicitIds` | 0.019 | 通过 |
| 97 | `handoffUsesUntruncatedConversationHistoryAndOnlyTheRightNotificationKey` | 0.065 | 通过 |
| 98 | `revokedOrUnreadableCommandNeverFallsBackToRawEnvelope` | 0.024 | 通过 |
| 99 | `commandAndSummaryRedactActualSecretsAndImagesWithoutDroppingUsefulText` | 0.031 | 通过 |
| 100 | `privateRpcReferenceIsNeitherEmittedNorRewrittenToAnotherTarget` | 0.024 | 通过 |


### IntegrationTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 101 | `modelReceivesOneMergedRequestAndAuthorizedTools` | 0.009 | 通过 |
| 102 | `notificationReceivesChronologicalHistoryAndLocalFactToolDoesNotReachTheScreen` | 0.007 | 通过 |
| 103 | `navigationCannotInventButtonsOrSwitchToAnotherTool` | 0.014 | 通过 |
| 104 | `modelMayIgnoreOrParkButCannotSendAmbiguousOrSensitiveReplies` | 0.017 | 通过 |
| 105 | `phoneAuthenticatesAndRejectsBlockedOrUnlistedTargetsBeforeDelivery` | 0.583 | 通过 |
| 106 | `guardDetectsSecretsAndHonorsOptionalSinglePaymentThreshold` | 0.002 | 通过 |
| 107 | `missingKeyDoesNotCallModelAndHttpFailuresAreNotRetried` | 0.004 | 通过 |
| 108 | `bridgeOnlyAcceptsConsistentPairsOfPrivateAddressesAndStrongTokens` | 0.002 | 通过 |
| 109 | `phoneInstallsOnlyValidSkillJsonAndEnforcesByteLimit` | 0.244 | 通过 |
| 110 | `submissionToolIsCommandOnlyAndLedgerContextFollowsTheLatestCheckpoint` | 0.011 | 通过 |


### LedgerTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 111 | `failedTransferInsertRollsBackTheEntireFinishTransaction` | 0.022 | 通过 |
| 112 | `memoryIsPerConversationAndSkillRefreshReplacesExistingVersion` | 0.021 | 通过 |
| 113 | `transferRetriesAndAckAreIndependentOfFinishedEventState` | 0.024 | 通过 |
| 114 | `topologyStoresSampleWeightedMeanAndFiltersByPackage` | 0.029 | 通过 |
| 115 | `partialClaimFailureLeavesEveryUnclaimedRowQueued` | 0.02 | 通过 |
| 116 | `concurrentClaimantsCannotSplitOrDoubleRunABatch` | 0.023 | 通过 |
| 117 | `recoverySeparatesQueuedAndInterruptedTasksAndSkipsFinalStates` | 0.024 | 通过 |
| 118 | `duplicateNotificationDoesNotOverwriteTheOriginalOrDropLaterFragments` | 0.019 | 通过 |


### NotificationFallbackTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 119 | `noHandleFeedsBackIntoLaunchReadAndFinishWithoutInventingASentReply` | 2.139 | 通过 |


### NotificationFilesTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 120 | `streamingLimitClosesOversizedInputAndRemovesPartialCopy` | 0.041 | 通过 |
| 121 | `rejectsLocalAndNetworkUrisOrProvidersNotOwnedByTheSender` | 0.023 | 通过 |
| 122 | `remembersOnlyAReferenceAndStagesOriginalBytesOnceWithAGeneratedName` | 0.017 | 通过 |
| 123 | `requiresLiveReadGrantAndRefusesTaskPathTraversal` | 0.018 | 通过 |


### PairedBridgeTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 124 | `pushSkillsAndDraftThenVerifyInboxPairsInvoiceAndExcelRpc` | 2.541 | 通过 |


### ParallelTurnTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 125 | `temporarilyMissingNodeAllowsFreshObservationAndRecovery` | 0.003 | 通过 |
| 126 | `duplicateIdsWithinOneTurnAreRejectedBeforeAnySideEffects` | 0.001 | 通过 |
| 127 | `handoffRetainsEarlierObservationsAndDoesNotRunLaterActions` | 0.001 | 通过 |
| 128 | `uncertainEffectSkipsSiblingsAndReturnsToModelForVerification` | 0.002 | 通过 |
| 129 | `repliesAndScreenOperationsRunInOrderWithOneVerbatimAssistantTurn` | 0.002 | 通过 |
| 130 | `ignoreRunsEarlierActionAndAcknowledgesTheSkippedTail` | 0.001 | 通过 |
| 131 | `changedPageSkipsStaleActionsAndPrematureFinishThenUsesTheNewPage` | 0.001 | 通过 |
| 132 | `oversizedBatchCannotExecuteMoreThanSixteenToolsButEveryIdGetsAResult` | 0.002 | 通过 |
| 133 | `separateToolIdsCannotSubmitTheSameNotificationTwice` | 0.001 | 通过 |
| 134 | `verificationCannotBeReclassifiedAsARetryOrSuccessfulFinish` | 0.001 | 通过 |


### PrivateNetworkTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 135 | `baselineTracksNewUpdatedDeletedAndRecreatedFilesWithoutDuplicatingEntries` | 0.003 | 通过 |
| 136 | `knownInteractiveAgentsAreExcludedEvenWhenAddedToTheList` | 0.0 | 通过 |
| 137 | `acceptOnlyCanonicalLoopbackTailscaleAndPrivateIPv4` | 0.0 | 通过 |


### ReliabilityV032Test

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 138 | `visionAndBudgetReminderMergeIntoOneUserMessageWithoutConsecutiveUsers` | 0.032 | 通过 |
| 139 | `sweepOutgoingDeletesExpiredAttachmentsAndPruneCapsHistory` | 0.126 | 通过 |
| 140 | `reportStaysPendingSyncUntilPcConfirmsReceiptAndTransitionsToDoneAfterAck` | 0.07 | 通过 |
| 141 | `browsePageWithPricesDoesNotTriggerPaymentContextWhileCheckoutDoes` | 0.015 | 通过 |
| 142 | `workscreenOnlyRejectsPrimaryDisplayFallback` | 0.016 | 通过 |
| 143 | `skillFileUploadRejectsStaleQueuedEventWhenFileIsReplacedBeforeExecution` | 0.059 | 通过 |
| 144 | `mergedBatchRetainsRealMessageEvenWhenTrailingMessageMatchesLastReply` | 2.069 | 通过 |


### RemoteInputTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 145 | `onlyOneMatchingReplyActionWithoutAuthenticationIsAccepted` | 0.016 | 通过 |
| 146 | `identicalTitlesWithDistinctNotificationKeysParkBeforeAnyDispatch` | 0.014 | 通过 |
| 147 | `textAndSupportedAttachmentSurviveAndroidIntentRoundTrip` | 0.016 | 通过 |


### StorageMigrationTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 148 | `newDatabaseUsesBestAvailableFtsAndPersistsCheckpoints` | 0.078 | 通过 |
| 149 | `upgradePreservesAllFiveTablesAndInstallsSearch` | 0.055 | 通过 |
| 150 | `missingFts5UsesFts4WithTheSameTriggers` | 0.032 | 通过 |


### TaskEventsTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 151 | `localScheduleKeepsItsMinimumIntervalWhenDaylightSavingStartsOrEnds` | 0.023 | 通过 |
| 152 | `cancellationIsScopedIdempotentAndWinsEvenIfItArrivesBeforeRegistration` | 0.084 | 通过 |
| 153 | `lateDailyDeliverySkipsMissedDaysAndArmsOneNewOccurrenceAtLeast24HoursLater` | 0.037 | 通过 |
| 154 | `staleButtonsDoNothingAndOnlyOneConcurrentResumeCanClaimTheCheckpoint` | 0.06 | 通过 |
| 155 | `recoveryRearmsFutureWaitAndConvertsEachOverdueWaitOnlyOnce` | 0.043 | 通过 |
| 156 | `lateMorningStartDoesNotPermanentlyMoveTheScheduledMinute` | 0.018 | 通过 |
| 157 | `onceIsIdempotentAndConcurrentWorkersCreateOnlyOneDurableOccurrence` | 0.042 | 通过 |
| 158 | `mixedNotificationBatchConsumesOnlyTheMatchingPostCheckpointReply` | 0.04 | 通过 |
| 159 | `cancellationAndWorkerClickRaceAtExpiryHaveDistinctDurableReasons` | 0.033 | 通过 |


### TaskRecoveryTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 160 | `onlySafeCheckpointsResumeAndTheOriginalBudgetIsNotRenewed` | 0.079 | 通过 |
| 161 | `spentDailyBudgetParksAndQueuesATicketWithoutMakingARequest` | 0.066 | 通过 |


### ToolLoopTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 162 | `hardLimitStopsAtSixteenWhenPagesKeepChanging` | 0.018 | 通过 |
| 163 | `nonUiModeDoesNotOfferUiTools` | 0.007 | 通过 |
| 164 | `explicitHandoffKeepsTheReasonAndSummary` | 0.004 | 通过 |
| 165 | `duplicateCallIdInvalidToolAndBadArgumentsDoNotDispatchAgain` | 0.009 | 通过 |
| 166 | `releasingScreenMidDecisionCannotMoveTheActionToThePrimaryDisplay` | 0.002 | 通过 |
| 167 | `threeUnchangedStatesAfterTheInitialReadParkWithoutAReply` | 0.007 | 通过 |
| 168 | `deniedAppScreenAndUnsafeLinkStopBeforeReachingAccessibility` | 0.003 | 通过 |
| 169 | `slowModelIsCancelledAndNeverHoldsTheDisplayOrOtherLanes` | 0.914 | 通过 |
| 170 | `flashCarriesEveryToolCallIdAndLatestTreeUntilReply` | 0.016 | 通过 |


### TreeWatchTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 171 | `pickerFolderSkipsInitialFilesAndPersistsTheLatestVersionAcrossRestarts` | 1.268 | 通过 |


### ui.BackgroundWindowTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 172 | `changedWindowDuringCaptureDiscardsAndRecyclesTheImage` | 0.036 | 通过 |
| 173 | `focusThenActiveStillWinAndNoFallbackBehindSystemDialog` | 0.015 | 通过 |
| 174 | `unfocusedWindowOnSevenIsSelectedWhileZeroOwnsTheFocus` | 0.015 | 通过 |
| 175 | `marksUseTheUnfocusedWindowsRealIdsAndReturnBoundedJpeg` | 0.208 | 通过 |
| 176 | `unfocusedFallbackNeverRunsOnPrimaryOrForForeignPackages` | 0.019 | 通过 |
| 177 | `marksUseLogicalCoordinatesAndMasksExcludeTheKeyboard` | 0.018 | 通过 |
| 178 | `launchReusesVisibleWorkspaceWithoutAnotherSystemStart` | 0.034 | 通过 |
| 179 | `stateClickAndTextEventsBelongOnlyToTheSelectedBackgroundDisplay` | 0.028 | 通过 |
| 180 | `snapshotAndNodeClickUseTheUnfocusedWorkspaceAndStopOnWindowChanges` | 0.026 | 通过 |
| 181 | `protectedOrMainScreensNeverReadPixelsAndNoFrameIsRecoverable` | 0.024 | 通过 |
| 182 | `layerOrderIsIndependentOfCollectionOrderAndCoveredRegionsAreExcluded` | 0.016 | 通过 |
| 183 | `aSameWindowRefreshRechecksSensitiveInputsWithoutRejectingNormalChanges` | 0.03 | 通过 |
| 184 | `editableUsesVerifiedSetTextWithoutMovingWindowFocusOrUsingMainIme` | 0.031 | 通过 |


### ui.BackTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 185 | `noLocalFallbackAndNoRetryAfterRemoteFailure` | 2.302 | 通过 |
| 186 | `verifiedButtonHasPriorityEvenIfClickIsRejected` | 0.031 | 通过 |
| 187 | `ordinaryContentChangeDoesNotInvalidateBackButAWindowChangeDoes` | 0.026 | 通过 |
| 188 | `rejectedInputCanOnlyBeReplannedWhenTheDraftIsUnchanged` | 0.032 | 通过 |
| 189 | `aMissingButtonPermitsOneScopedKeyAndConsumesItsSnapshot` | 0.02 | 通过 |
| 190 | `visionNeverReadsPrimaryForeignOrReleasedDisplays` | 0.022 | 通过 |
| 191 | `windowSwitchOcclusionAndRevocationAllPreventSendingAKey` | 0.03 | 通过 |
| 192 | `readErrorsAreRecoverableButPermissionDenialsAreNot` | 0.028 | 通过 |


### ui.ClipboardTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 193 | `nonemptyClipboardAllowsChinesePasteAndRestoresPreviousContents` | 0.017 | 通过 |
| 194 | `realPasswordAndSensitiveFieldsBlockButChatTextCanMentionPayment` | 0.014 | 通过 |
| 195 | `cleanupOnFailureOrExceptionPreservesPriorClipboardState` | 0.013 | 通过 |
| 196 | `concurrentCopyIsNeverReplacedAndFileClipsRemainUntouched` | 0.011 | 通过 |


### ui.UiCardTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 197 | `interleavedCardsUseReadingOrderAndKeepOriginalTargets` | 0.003 | 通过 |
| 198 | `controlsListBoundariesAndOrphansNeverDonateTheirChildren` | 0.0 | 通过 |
| 199 | `matchingNeverIgnoresAnOmittedDuplicateCardOrIncludesAnUnrelatedLabel` | 0.0 | 通过 |
| 200 | `originalChallengePaymentAndConversationFieldsStillGovernActions` | 0.0 | 通过 |
| 201 | `onlyFullyCoveredTextDisappearsAndRenderingUsesTheWholeCardBudget` | 0.001 | 通过 |
| 202 | `readingOrderUsesTextPositionsAndAFullWrapperCannotOverrunTheLimit` | 0.0 | 通过 |


### ui.UiSemanticsTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 203 | `plainContainersAreRemovedAndButtonInheritsItsOnlyLabel` | 0.0 | 通过 |
| 204 | `repeatedSiblingNamesDoNotCollapse` | 0.0 | 通过 |
| 205 | `obfuscatedTopBarCanIdentifyTheConversationButNotAListItemOrDuplicatedName` | 0.001 | 通过 |
| 206 | `deepHistoryCannotStarveControlsOnASiblingBranch` | 0.0 | 通过 |
| 207 | `resolveUsesFullTextAndChecksEvenOmittedDuplicateRows` | 0.0 | 通过 |
| 208 | `overwritingIsOptInAndNeverSkipsPostWriteVerification` | 0.0 | 通过 |
| 209 | `challengesAndSensitiveInputTypesAreRecognized` | 0.001 | 通过 |
| 210 | `listCheckoutIsProtectedButClickableChatBubblesDoNotBlockTheWindow` | 0.001 | 通过 |
| 211 | `longHistoryStaysWithinBudgetAndRetainsActionsAndHeader` | 0.008 | 通过 |
| 212 | `uncompressedAmountLimitIncludesOmittedRowsLongTextDescriptionsAndSplitValues` | 0.001 | 通过 |
| 213 | `actualPaymentAndVerificationPagesRemainBlocked` | 0.001 | 通过 |
| 214 | `oversizedTreeIsTruncatedWithoutLosingTheComposerAtTheEndOfHistory` | 0.002 | 通过 |
| 215 | `contentCannotAddFakeLinesToCompressedPage` | 0.0 | 通过 |
| 216 | `chatWordsAreNotAChallengeAndVerificationCodesStayOutOfTheModelTree` | 0.0 | 通过 |
| 217 | `replyRequiresHeaderEmptyDraftAndUniqueNearbySend` | 0.001 | 通过 |


### UiLeasesTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 218 | `scratchpadHasBoundedFieldsAndMayClearEitherValue` | 0.001 | 通过 |
| 219 | `cancellationAndDisplayReplacementReleaseTheRightLease` | 0.006 | 通过 |
| 220 | `longTaskBlocksOtherUIsButNotPureNotificationReplyOrModelOnlyTask` | 0.006 | 通过 |


### VisionProtocolTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 221 | `fourthPageFoldsOnlyTheOldestToolReceiptAndPreservesEveryAssistantAndId` | 0.013 | 通过 |
| 222 | `imageOnlyFollowsClosedToolIdsWithUnmodifiedAssistantAndNeverEntersTrace` | 0.009 | 通过 |
| 223 | `largeTextCompactsEarlyButImageBytesDoNotAndOnlyCleanWorkingMemorySurvives` | 0.012 | 通过 |
| 224 | `multiplePicturesShareOneUserTurnAndNeverExceedTheHistoryLimit` | 0.006 | 通过 |
| 225 | `commandGetsThreeEpisodesAndOnlyFourFinalRemindersWhileNotificationsStayAt16` | 0.038 | 通过 |
| 226 | `primaryScreenDoesNotRequireAnAccessibilityOrMediaProjectionSession` | 0.001 | 通过 |
| 227 | `concreteCredentialsAndInlineImagesAreRemovedWithoutSilencingOrdinaryResearch` | 0.0 | 通过 |
| 228 | `unavailableOrProtectedVisionNeverSendsImagesAndModelCanFinish` | 0.007 | 通过 |
| 229 | `interruptedCompactionUsesDurableStepsAndRunningResumeOnlyAddsRecentHints` | 0.006 | 通过 |


### WaitLoopTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 230 | `invalidOrAmbiguousFiltersNeverEnterWaitAndNoWaitCanConsumeTheLastTaskStep` | 0.006 | 通过 |
| 231 | `verifiedPageIsSentOnlyOnFirstDecisionAndNeverInCompactionOrDurableState` | 0.006 | 通过 |
| 232 | `waitClosesEveryCallWithoutUiAndDefersCompactionUntilWakeup` | 0.001 | 通过 |
| 233 | `trueVerificationCanPauseReadsImagesAndWritesButGenericBlocksNeverDo` | 0.004 | 通过 |


### WaitRuntimeTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 234 | `replyResumesOnlyOriginalCommandWithNotesAndReceipt` | 2.089 | 通过 |
| 235 | `cancelButtonCreatesAnOfflineTicketAndNeverAsksModelToBypassVerification` | 0.075 | 通过 |
| 236 | `timeoutRestartsWithExplicitEventOnlyOnce` | 0.077 | 通过 |
| 237 | `resumeButtonRequiresFreshObservationBeforeCallingModelExactlyOnce` | 0.071 | 通过 |


### WorkScreenTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 238 | `backIsOneFixedKeyOnTheOwnedDisplay` | 0.013 | 通过 |
| 239 | `fixedSystemRoutesAreBoundToTheWorkersOwnDisplay` | 0.012 | 通过 |
| 240 | `noSystemSettingsAgentOrArbitraryIntentTargets` | 0.014 | 通过 |
| 241 | `visionSamplingAccountsForRowAndPixelPaddingWithoutWritingIntoTheSharedBuffer` | 0.016 | 通过 |
| 242 | `magicOsTapAndSwipeUseOneDisplayScopedInputOperation` | 0.012 | 通过 |
| 243 | `malformedPlanesAndInvalidCropsAreRejectedBeforeAllocatingTheBitmap` | 0.014 | 通过 |
| 244 | `cannotTargetPrimaryStaleForeignOrOutOfBoundsDisplays` | 0.013 | 通过 |

## PcBridge · 86 项

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 245 | `test_phone_destination_restrictions[http://192.169.1.2:8787]` | 0.004 | 通过 |
| 246 | `test_phone_destination_restrictions[http://172.15.255.255]` | 0.001 | 通过 |
| 247 | `test_phone_destination_restrictions[http://172.32.0.1]` | 0.001 | 通过 |
| 248 | `test_phone_destination_restrictions[http://192.0.2.1]` | 0.001 | 通过 |
| 249 | `test_phone_destination_restrictions[http://169.254.1.2]` | 0.001 | 通过 |
| 250 | `test_phone_destination_restrictions[http://100.128.0.1]` | 0.001 | 通过 |
| 251 | `test_phone_destination_restrictions[http://192.168.001.006]` | 0.001 | 通过 |
| 252 | `test_phone_destination_restrictions[http://8.8.8.8]` | 0.001 | 通过 |
| 253 | `test_phone_destination_restrictions[https://example.com]` | 0.001 | 通过 |
| 254 | `test_phone_destination_restrictions[http://100.63.0.1]` | 0.001 | 通过 |
| 255 | `test_phone_destination_restrictions[http://user@127.0.0.1]` | 0.001 | 通过 |
| 256 | `test_phone_destination_restrictions[http://127.0.0.1?foo]` | 0.001 | 通过 |
| 257 | `test_phone_destination_restrictions[http://127.0.0.1/file]` | 0.001 | 通过 |
| 258 | `test_phone_destination_restrictions[http://127.0.0.1:0]` | 0.001 | 通过 |
| 259 | `test_phone_destination_restrictions[ftp://127.0.0.1]` | 0.001 | 通过 |
| 260 | `test_private_bind_and_token` | 0.001 | 通过 |
| 261 | `test_lan_and_tailscale_hosts_are_valid_for_both_directions` | 0.002 | 通过 |
| 262 | `test_endpoints_require_authentication` | 0.228 | 通过 |
| 263 | `test_mailbox_idempotence_and_unicode` | 0.193 | 通过 |
| 264 | `test_malformed_input_and_traversal` | 0.180 | 通过 |
| 265 | `test_ticket_brief_contains_context_and_quotes_untrusted_markdown` | 0.175 | 通过 |
| 266 | `test_agent_task_keeps_original_chinese_and_distinguishes_completion[REPORT]` | 0.322 | 通过 |
| 267 | `test_agent_task_keeps_original_chinese_and_distinguishes_completion[NEEDS_PC]` | 0.284 | 通过 |
| 268 | `test_retried_legacy_report_is_accepted_only_if_unchanged` | 0.175 | 通过 |
| 269 | `test_task_progress_and_unmodified_v03_retries[REPORT-DONE-\u4efb\u52a1\u6c47\u62a5]` | 0.165 | 通过 |
| 270 | `test_task_progress_and_unmodified_v03_retries[WAITING_USER-WAITING_USER-\u7b49\u5f85\u673a\u4e3b\u9a8c\u8bc1]` | 0.184 | 通过 |
| 271 | `test_task_progress_and_unmodified_v03_retries[WAITING_REPLY-WAITING_REPLY-\u7b49\u5f85\u5bf9\u65b9\u56de\u590d]` | 0.166 | 通过 |
| 272 | `test_task_progress_and_unmodified_v03_retries[DAILY_BUDGET-PARKED-\u6bcf\u65e5 API \u9884\u7b97\u5df2\u7528\u5c3d]` | 0.170 | 通过 |
| 273 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes0]` | 0.000 | 通过 |
| 274 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes1]` | 0.000 | 通过 |
| 275 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes2]` | 0.000 | 通过 |
| 276 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes3]` | 0.000 | 通过 |
| 277 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes4]` | 0.000 | 通过 |
| 278 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes5]` | 0.000 | 通过 |
| 279 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes6]` | 0.000 | 通过 |
| 280 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes7]` | 0.000 | 通过 |
| 281 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes8]` | 0.000 | 通过 |
| 282 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes9]` | 0.000 | 通过 |
| 283 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes10]` | 0.000 | 通过 |
| 284 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes11]` | 0.000 | 通过 |
| 285 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes12]` | 0.000 | 通过 |
| 286 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes13]` | 0.000 | 通过 |
| 287 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes14]` | 0.000 | 通过 |
| 288 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes15]` | 0.000 | 通过 |
| 289 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes16]` | 0.000 | 通过 |
| 290 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes17]` | 0.000 | 通过 |
| 291 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes18]` | 0.000 | 通过 |
| 292 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes19]` | 0.000 | 通过 |
| 293 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes20]` | 0.000 | 通过 |
| 294 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes21]` | 0.000 | 通过 |
| 295 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes22]` | 0.000 | 通过 |
| 296 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes23]` | 0.000 | 通过 |
| 297 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes24]` | 0.000 | 通过 |
| 298 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes25]` | 0.000 | 通过 |
| 299 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes26]` | 0.000 | 通过 |
| 300 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes27]` | 0.000 | 通过 |
| 301 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes28]` | 0.000 | 通过 |
| 302 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes29]` | 0.000 | 通过 |
| 303 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes30]` | 0.000 | 通过 |
| 304 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes31]` | 0.000 | 通过 |
| 305 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes32]` | 0.000 | 通过 |
| 306 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes33]` | 0.000 | 通过 |
| 307 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes34]` | 0.000 | 通过 |
| 308 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes35]` | 0.000 | 通过 |
| 309 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes36]` | 0.000 | 通过 |
| 310 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes37]` | 0.000 | 通过 |
| 311 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes38]` | 0.000 | 通过 |
| 312 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes39]` | 0.000 | 通过 |
| 313 | `test_invalid_schedules_and_budgets_are_rejected_before_delivery[changes40]` | 0.000 | 通过 |
| 314 | `test_schedule_defaults_boundaries_and_nullable_android_fields` | 0.000 | 通过 |
| 315 | `test_transparent_schedule_delivery_and_idempotent_cancel` | 1.090 | 通过 |
| 316 | `test_large_ticket_does_not_truncate_raw_chat_or_trace` | 0.205 | 通过 |
| 317 | `test_context_attachment_is_listed_but_not_passed_to_document_tool` | 0.212 | 通过 |
| 318 | `test_registered_generic_tool_can_run_without_new_http_route` | 0.231 | 通过 |
| 319 | `test_missing_brief_recovered_without_clobbering_edited_files` | 0.235 | 通过 |
| 320 | `test_concurrent_submission_cannot_mix_two_ticket_versions` | 0.227 | 通过 |
| 321 | `test_inbox_is_passive_and_tool_failure_is_recorded_once` | 0.044 | 通过 |
| 322 | `test_startup_desktop_watch_and_restart` | 1.374 | 通过 |
| 323 | `test_retry_is_event_driven_and_no_redirects` | 1.455 | 通过 |
| 324 | `test_malformed_local_files_are_isolated` | 0.282 | 通过 |
| 325 | `test_invoice_pdf_and_text` | 0.205 | 通过 |
| 326 | `test_excel_diff_no_formula_execution` | 0.194 | 通过 |
| 327 | `test_real_loopback_http_in_both_directions` | 1.210 | 通过 |
| 328 | `test_html_to_pdf_disabled_without_opt_in` | 0.199 | 通过 |
| 329 | `test_optional_browser_disables_scripts` | 2.873 | 通过 |
| 330 | `test_compare_excel_is_idempotent_across_repeated_runs` | 0.203 | 通过 |

## SQLite 全文索引 · 4 项

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 331 | `test_chinese_upsert_scope_and_ttl[fts5]` | 0.003 | 通过 |
| 332 | `test_chinese_upsert_scope_and_ttl[fts4]` | 0.002 | 通过 |
| 333 | `test_relevance_and_latency[fts5]` | 0.067 | 通过 |
| 334 | `test_relevance_and_latency[fts4]` | 0.093 | 通过 |

