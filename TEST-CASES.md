# Steward V0.3.0 自动化测试明细

本表由 Gradle 和 pytest 生成的 JUnit XML 汇总，保留原始用例名及报告中的秒数。单个用例显示为 0.000 秒表示耗时低于报告精度。环境、警告和待真机核验项见 [验收报告](VERIFICATION.md)。

## Android · 171 项

### AgentRuntimeTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 1 | `finishWritesSummaryToTheTaskLogWithoutCreatingATicket` | 4.741 | 通过 |
| 2 | `unmatchedFileSuppliesOnlyMetadataAndExplicitHandoffStagesOriginalOffline` | 0.355 | 通过 |
| 3 | `automatedRepliesAloneDoNotOptFilesIntoAgentProcessing` | 0.153 | 通过 |
| 4 | `observationModeNeverInvokesTheModelForUnmatchedFiles` | 0.155 | 通过 |
| 5 | `matchingLocalIgnoreSkillRetainsPriorityOverTheAgent` | 0.155 | 通过 |
| 6 | `unmatchedAuthorizedExternalWindowRunsOnceWithoutOwnUiFeedback` | 0.144 | 通过 |


### ConsoleTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 7 | `previousSettingsGainMaxAndOnlySupportedEffortsCanBeSaved` | 0.114 | 通过 |
| 8 | `consoleOpensWithObservationDefaultsAndExplicitControls` | 3.098 | 通过 |
| 9 | `foregroundSessionSurvivesActivityUntilTheServiceIsDestroyed` | 0.599 | 通过 |
| 10 | `reasoningPickerDefaultsToMaxSavesSelectionAndRestoresItOnReopen` | 0.626 | 通过 |
| 11 | `flashIsTheDefaultAndSettingsKeepCustomModelAndFolder` | 0.03 | 通过 |
| 12 | `productionRuntimeRecoversInterruptedActionsAndMergesTheOfflineDemo` | 2.206 | 通过 |


### core.InterruptCoalescerTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 13 | `earlyFlushUsesLastMessageAndUnicodeLength` | 0.016 | 通过 |
| 14 | `busyChatHitsTenSecondHardLimitThenStartsANewWindow` | 0.011 | 通过 |
| 15 | `identicalTitlesFromTwoNotificationKeysNeverShareContent` | 0.005 | 通过 |
| 16 | `fourFragmentsBecomeOneBatchAfterSlidingQuietWindow` | 0.007 | 通过 |
| 17 | `bucketsSeparatePackagesAndChatsAndIgnoreReofferedRow` | 0.004 | 通过 |
| 18 | `manualDrainCancelsTimersWithoutDuplicateEmission` | 0.006 | 通过 |


### core.NonBlockingLaneSchedulerTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 19 | `sameDisplayIsExclusiveAndAnotherDisplayIsIndependent` | 0.015 | 通过 |
| 20 | `threeConsecutiveUnchangedResultsParkAndProgressResetsCount` | 0.0 | 通过 |
| 21 | `failedJobReleasesDisplayAndLaneWhilePreservingCause` | 0.008 | 通过 |
| 22 | `FIFOWithinAConversationAndOtherChatsKeepRunning` | 0.01 | 通过 |
| 23 | `cancellingQueuedJobDoesNotAllowOvertakingItsPredecessor` | 0.009 | 通过 |
| 24 | `cancellingActiveJobAdvancesTheSameLane` | 0.006 | 通过 |


### core.ProtocolTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 25 | `navigationAcceptsAuthorizedBusinessButtonWordsButStillNeedsAGoalAndLabels` | 0.002 | 通过 |
| 26 | `commandDefaultsToNonExecutingAndAcceptsChineseAttachment` | 0.0 | 通过 |
| 27 | `triggerFiltersPackageAndMatchesCaseInsensitively` | 0.001 | 通过 |
| 28 | `blueprintInvoiceSkillDecodesAndMatchesOnlySpecifiedKinds` | 0.001 | 通过 |
| 29 | `rejectPathTraversalAndWindowsReservedNames` | 0.002 | 通过 |
| 30 | `rejectInvalidIdentifiersStrategiesAndEmptyCommands` | 0.001 | 通过 |
| 31 | `actionsRequireAnchorsAndRestrictRpcPathsAndUriSchemes` | 0.002 | 通过 |
| 32 | `ticketWireKeysAndEpochSecondsArePreserved` | 0.005 | 通过 |
| 33 | `rpcAllowsSingleToolNamesAndRejectsRedirectsTraversalAndNonInboxAttachments` | 0.003 | 通过 |


### core.TopologyTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 34 | `ignoresUnsuccessfulAndInvalidTransitions` | 0.008 | 通过 |
| 35 | `fasterMultiStepRouteWinsOverDirectTransitionAndCycles` | 0.0 | 通过 |
| 36 | `fingerprintUsesUtf8Sha256AndOrderedAnchors` | 0.001 | 通过 |


### DisplayFlagsTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 37 | `rejectedOrNullEnhancedRequestFallsBackOnce` | 0.004 | 通过 |
| 38 | `localDisplayRequestsOnlyTheOriginalFlags` | 0.001 | 通过 |
| 39 | `unrelatedFailureIsNotRetried` | 0.0 | 通过 |
| 40 | `localFailureNeverRetries` | 0.001 | 通过 |
| 41 | `android14RequestsIndependentFocusOnlyOnTrustedShellDisplays` | 0.001 | 通过 |
| 42 | `fallbackNullOrExceptionEndsCreation` | 0.001 | 通过 |
| 43 | `shellRequestsBothExtraFlagsWithoutDroppingTheBaseFlags` | 0.001 | 通过 |


### DisplayIdentityTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 44 | `wrongShellPackageUidIsRejected` | 0.049 | 通过 |
| 45 | `shellWorkerUsesItsOwnPackageContextInsteadOfSteward` | 0.068 | 通过 |
| 46 | `localOrRootProcessCannotSelectShellContext` | 0.049 | 通过 |


### FileContextTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 47 | `onlyStatMetadataReachesTheModelForAnUnmatchedFile` | 0.049 | 通过 |
| 48 | `traversalAbsoluteReferencesAndNonFileEventsReturnOnlyAStatus` | 0.005 | 通过 |
| 49 | `missingFilesAndDirectoriesNeverGetInventedSizes` | 0.011 | 通过 |


### FlashTransportTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 50 | `longAssistantMessageAndMultipleToolResultsSurviveRealHttpRoundTrip` | 0.578 | 通过 |
| 51 | `oversizeOrTruncatedTurnIsNeverDispatched` | 0.249 | 通过 |
| 52 | `taskDeadlineAcceptsSlowWorkAndCancelsAtFiveMinutes` | 0.138 | 通过 |
| 53 | `modelAndPcDeadlinesAreIndependent` | 0.017 | 通过 |
| 54 | `allThreeEffortsReachNotificationAndNavigationCalls` | 0.055 | 通过 |
| 55 | `plainTextTurnIsRetainedWhenRequestingAnExplicitFinish` | 0.016 | 通过 |


### HandoffTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 56 | `packedContextSpillsOnlyAbove512KiBAndReconstructsOriginalUtf8WithoutTruncation` | 3.98 | 通过 |
| 57 | `ownerInstructionsAndReportKeepTopicWordsInFullAndCompactHandoffs` | 0.104 | 通过 |
| 58 | `sensitiveTextAndKeysAreRedactedAcrossHistoryBatchUiTraceAndDiagnostic` | 0.099 | 通过 |
| 59 | `ambiguousCommandPreservesAttachmentReferencesWithoutMixingNamesakes` | 0.087 | 通过 |
| 60 | `displaySelectionUsesTheActiveScreenAndRejectsStaleExplicitIds` | 0.06 | 通过 |
| 61 | `handoffUsesUntruncatedConversationHistoryAndOnlyTheRightNotificationKey` | 0.225 | 通过 |
| 62 | `revokedOrUnreadableCommandNeverFallsBackToRawEnvelope` | 0.075 | 通过 |
| 63 | `commandAndSummaryRedactActualSecretsAndImagesWithoutDroppingUsefulText` | 0.088 | 通过 |
| 64 | `privateRpcReferenceIsNeitherEmittedNorRewrittenToAnotherTarget` | 0.072 | 通过 |


### IntegrationTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 65 | `modelReceivesOneMergedRequestAndAuthorizedTools` | 0.028 | 通过 |
| 66 | `navigationCannotInventButtonsOrSwitchToAnotherTool` | 0.026 | 通过 |
| 67 | `modelMayIgnoreOrParkButCannotSendAmbiguousOrSensitiveReplies` | 0.046 | 通过 |
| 68 | `phoneAuthenticatesAndRejectsBlockedOrUnlistedTargetsBeforeDelivery` | 1.563 | 通过 |
| 69 | `guardDetectsSecretsAndHonorsOptionalSinglePaymentThreshold` | 0.028 | 通过 |
| 70 | `missingKeyDoesNotCallModelAndHttpFailuresAreNotRetried` | 0.016 | 通过 |
| 71 | `bridgeOnlyAcceptsConsistentPairsOfPrivateAddressesAndStrongTokens` | 0.008 | 通过 |
| 72 | `phoneInstallsOnlyValidSkillJsonAndEnforcesByteLimit` | 0.343 | 通过 |


### LedgerTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 73 | `failedTransferInsertRollsBackTheEntireFinishTransaction` | 0.08 | 通过 |
| 74 | `memoryIsPerConversationAndSkillRefreshReplacesExistingVersion` | 0.071 | 通过 |
| 75 | `transferRetriesAndAckAreIndependentOfFinishedEventState` | 0.076 | 通过 |
| 76 | `topologyStoresSampleWeightedMeanAndFiltersByPackage` | 0.095 | 通过 |
| 77 | `partialClaimFailureLeavesEveryUnclaimedRowQueued` | 0.074 | 通过 |
| 78 | `concurrentClaimantsCannotSplitOrDoubleRunABatch` | 0.084 | 通过 |
| 79 | `recoverySeparatesQueuedAndInterruptedTasksAndSkipsFinalStates` | 0.085 | 通过 |
| 80 | `duplicateNotificationDoesNotOverwriteTheOriginalOrDropLaterFragments` | 0.068 | 通过 |


### NotificationFallbackTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 81 | `noHandleFeedsBackIntoLaunchReadAndFinishWithoutInventingASentReply` | 2.329 | 通过 |


### NotificationFilesTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 82 | `streamingLimitClosesOversizedInputAndRemovesPartialCopy` | 0.139 | 通过 |
| 83 | `rejectsLocalAndNetworkUrisOrProvidersNotOwnedByTheSender` | 0.073 | 通过 |
| 84 | `remembersOnlyAReferenceAndStagesOriginalBytesOnceWithAGeneratedName` | 0.059 | 通过 |
| 85 | `requiresLiveReadGrantAndRefusesTaskPathTraversal` | 0.046 | 通过 |


### PairedBridgeTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 86 | `pushSkillsAndDraftThenVerifyInboxPairsInvoiceAndExcelRpc` | 4.258 | 通过 |


### ParallelTurnTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 87 | `temporarilyMissingNodeAllowsFreshObservationAndRecovery` | 0.008 | 通过 |
| 88 | `duplicateIdsWithinOneTurnAreRejectedBeforeAnySideEffects` | 0.004 | 通过 |
| 89 | `handoffRetainsEarlierObservationsAndDoesNotRunLaterActions` | 0.005 | 通过 |
| 90 | `uncertainEffectSkipsSiblingsAndReturnsToModelForVerification` | 0.004 | 通过 |
| 91 | `repliesAndScreenOperationsRunInOrderWithOneVerbatimAssistantTurn` | 0.007 | 通过 |
| 92 | `ignoreRunsEarlierActionAndAcknowledgesTheSkippedTail` | 0.003 | 通过 |
| 93 | `changedPageSkipsStaleActionsAndPrematureFinishThenUsesTheNewPage` | 0.004 | 通过 |
| 94 | `oversizedBatchCannotExecuteMoreThanSixteenToolsButEveryIdGetsAResult` | 0.007 | 通过 |
| 95 | `separateToolIdsCannotSubmitTheSameNotificationTwice` | 0.004 | 通过 |
| 96 | `verificationCannotBeReclassifiedAsARetryOrSuccessfulFinish` | 0.003 | 通过 |


### PrivateNetworkTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 97 | `baselineTracksNewUpdatedDeletedAndRecreatedFilesWithoutDuplicatingEntries` | 0.008 | 通过 |
| 98 | `knownInteractiveAgentsAreExcludedEvenWhenAddedToTheList` | 0.0 | 通过 |
| 99 | `acceptOnlyCanonicalLoopbackTailscaleAndPrivateIPv4` | 0.001 | 通过 |


### RemoteInputTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 100 | `onlyOneMatchingReplyActionWithoutAuthenticationIsAccepted` | 0.063 | 通过 |
| 101 | `identicalTitlesWithDistinctNotificationKeysParkBeforeAnyDispatch` | 0.055 | 通过 |
| 102 | `textAndSupportedAttachmentSurviveAndroidIntentRoundTrip` | 0.051 | 通过 |


### ToolLoopTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 103 | `hardLimitStopsAtSixteenWhenPagesKeepChanging` | 0.077 | 通过 |
| 104 | `nonUiModeDoesNotOfferUiTools` | 0.02 | 通过 |
| 105 | `explicitHandoffKeepsTheReasonAndSummary` | 0.013 | 通过 |
| 106 | `duplicateCallIdInvalidToolAndBadArgumentsDoNotDispatchAgain` | 0.027 | 通过 |
| 107 | `releasingScreenMidDecisionCannotMoveTheActionToThePrimaryDisplay` | 0.006 | 通过 |
| 108 | `threeUnchangedStatesAfterTheInitialReadParkWithoutAReply` | 0.024 | 通过 |
| 109 | `deniedAppScreenAndUnsafeLinkStopBeforeReachingAccessibility` | 0.007 | 通过 |
| 110 | `slowModelIsCancelledAndNeverHoldsTheDisplayOrOtherLanes` | 0.929 | 通过 |
| 111 | `flashCarriesEveryToolCallIdAndLatestTreeUntilReply` | 0.043 | 通过 |


### TreeWatchTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 112 | `pickerFolderSkipsInitialFilesAndPersistsTheLatestVersionAcrossRestarts` | 1.415 | 通过 |


### ui.BackgroundWindowTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 113 | `changedWindowDuringCaptureDiscardsAndRecyclesTheImage` | 0.081 | 通过 |
| 114 | `focusThenActiveStillWinAndNoFallbackBehindSystemDialog` | 0.036 | 通过 |
| 115 | `unfocusedWindowOnSevenIsSelectedWhileZeroOwnsTheFocus` | 0.038 | 通过 |
| 116 | `marksUseTheUnfocusedWindowsRealIdsAndReturnBoundedJpeg` | 0.535 | 通过 |
| 117 | `unfocusedFallbackNeverRunsOnPrimaryOrForForeignPackages` | 0.048 | 通过 |
| 118 | `marksUseLogicalCoordinatesAndMasksExcludeTheKeyboard` | 0.047 | 通过 |
| 119 | `launchReusesVisibleWorkspaceWithoutAnotherSystemStart` | 0.074 | 通过 |
| 120 | `stateClickAndTextEventsBelongOnlyToTheSelectedBackgroundDisplay` | 0.068 | 通过 |
| 121 | `snapshotAndNodeClickUseTheUnfocusedWorkspaceAndStopOnWindowChanges` | 0.055 | 通过 |
| 122 | `protectedOrMainScreensNeverReadPixelsAndNoFrameIsRecoverable` | 0.045 | 通过 |
| 123 | `layerOrderIsIndependentOfCollectionOrderAndCoveredRegionsAreExcluded` | 0.036 | 通过 |
| 124 | `aSameWindowRefreshRechecksSensitiveInputsWithoutRejectingNormalChanges` | 0.051 | 通过 |
| 125 | `editableUsesVerifiedSetTextWithoutMovingWindowFocusOrUsingMainIme` | 0.049 | 通过 |


### ui.BackTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 126 | `noLocalFallbackAndNoRetryAfterRemoteFailure` | 4.578 | 通过 |
| 127 | `verifiedButtonHasPriorityEvenIfClickIsRejected` | 0.068 | 通过 |
| 128 | `ordinaryContentChangeDoesNotInvalidateBackButAWindowChangeDoes` | 0.069 | 通过 |
| 129 | `rejectedInputCanOnlyBeReplannedWhenTheDraftIsUnchanged` | 0.068 | 通过 |
| 130 | `aMissingButtonPermitsOneScopedKeyAndConsumesItsSnapshot` | 0.052 | 通过 |
| 131 | `visionNeverReadsPrimaryForeignOrReleasedDisplays` | 0.041 | 通过 |
| 132 | `windowSwitchOcclusionAndRevocationAllPreventSendingAKey` | 0.052 | 通过 |
| 133 | `readErrorsAreRecoverableButPermissionDenialsAreNot` | 0.047 | 通过 |


### ui.ClipboardTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 134 | `nonemptyClipboardAllowsChinesePasteAndRestoresPreviousContents` | 0.036 | 通过 |
| 135 | `realPasswordAndSensitiveFieldsBlockButChatTextCanMentionPayment` | 0.049 | 通过 |
| 136 | `cleanupOnFailureOrExceptionPreservesPriorClipboardState` | 0.042 | 通过 |
| 137 | `concurrentCopyIsNeverReplacedAndFileClipsRemainUntouched` | 0.025 | 通过 |


### ui.UiCardTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 138 | `interleavedCardsUseReadingOrderAndKeepOriginalTargets` | 0.004 | 通过 |
| 139 | `controlsListBoundariesAndOrphansNeverDonateTheirChildren` | 0.001 | 通过 |
| 140 | `matchingNeverIgnoresAnOmittedDuplicateCardOrIncludesAnUnrelatedLabel` | 0.001 | 通过 |
| 141 | `originalChallengePaymentAndConversationFieldsStillGovernActions` | 0.006 | 通过 |
| 142 | `onlyFullyCoveredTextDisappearsAndRenderingUsesTheWholeCardBudget` | 0.001 | 通过 |
| 143 | `readingOrderUsesTextPositionsAndAFullWrapperCannotOverrunTheLimit` | 0.0 | 通过 |


### ui.UiSemanticsTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 144 | `plainContainersAreRemovedAndButtonInheritsItsOnlyLabel` | 0.001 | 通过 |
| 145 | `repeatedSiblingNamesDoNotCollapse` | 0.0 | 通过 |
| 146 | `obfuscatedTopBarCanIdentifyTheConversationButNotAListItemOrDuplicatedName` | 0.001 | 通过 |
| 147 | `deepHistoryCannotStarveControlsOnASiblingBranch` | 0.003 | 通过 |
| 148 | `resolveUsesFullTextAndChecksEvenOmittedDuplicateRows` | 0.001 | 通过 |
| 149 | `overwritingIsOptInAndNeverSkipsPostWriteVerification` | 0.001 | 通过 |
| 150 | `challengesAndSensitiveInputTypesAreRecognized` | 0.001 | 通过 |
| 151 | `listCheckoutIsProtectedButClickableChatBubblesDoNotBlockTheWindow` | 0.001 | 通过 |
| 152 | `longHistoryStaysWithinBudgetAndRetainsActionsAndHeader` | 0.049 | 通过 |
| 153 | `uncompressedAmountLimitIncludesOmittedRowsLongTextDescriptionsAndSplitValues` | 0.004 | 通过 |
| 154 | `actualPaymentAndVerificationPagesRemainBlocked` | 0.003 | 通过 |
| 155 | `oversizedTreeIsTruncatedWithoutLosingTheComposerAtTheEndOfHistory` | 0.009 | 通过 |
| 156 | `contentCannotAddFakeLinesToCompressedPage` | 0.0 | 通过 |
| 157 | `chatWordsAreNotAChallengeAndVerificationCodesStayOutOfTheModelTree` | 0.001 | 通过 |
| 158 | `replyRequiresHeaderEmptyDraftAndUniqueNearbySend` | 0.001 | 通过 |


### VisionProtocolTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 159 | `imageOnlyFollowsClosedToolIdsWithUnmodifiedAssistantAndNeverEntersTrace` | 0.041 | 通过 |
| 160 | `multiplePicturesShareOneUserTurnAndNeverExceedTheHistoryLimit` | 0.025 | 通过 |
| 161 | `primaryScreenDoesNotRequireAnAccessibilityOrMediaProjectionSession` | 0.004 | 通过 |
| 162 | `concreteCredentialsAndInlineImagesAreRemovedWithoutSilencingOrdinaryResearch` | 0.004 | 通过 |
| 163 | `unavailableOrProtectedVisionNeverSendsImagesAndModelCanFinish` | 0.027 | 通过 |
| 164 | `commandGets24StepsAndFourBudgetRemindersWhileNotificationsStayAt16` | 0.082 | 通过 |


### WorkScreenTest

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 165 | `backIsOneFixedKeyOnTheOwnedDisplay` | 0.042 | 通过 |
| 166 | `fixedSystemRoutesAreBoundToTheWorkersOwnDisplay` | 0.036 | 通过 |
| 167 | `noSystemSettingsAgentOrArbitraryIntentTargets` | 0.039 | 通过 |
| 168 | `visionSamplingAccountsForRowAndPixelPaddingWithoutWritingIntoTheSharedBuffer` | 0.046 | 通过 |
| 169 | `magicOsTapAndSwipeUseOneDisplayScopedInputOperation` | 0.037 | 通过 |
| 170 | `malformedPlanesAndInvalidCropsAreRejectedBeforeAllocatingTheBitmap` | 0.036 | 通过 |
| 171 | `cannotTargetPrimaryStaleForeignOrOutOfBoundsDisplays` | 0.034 | 通过 |

## PcBridge · 38 项

| 序号 | 用例 | 秒 | 结果 |
| ---: | --- | ---: | --- |
| 172 | `test_phone_destination_restrictions[http://192.169.1.2:8787]` | 0.014 | 通过 |
| 173 | `test_phone_destination_restrictions[http://172.15.255.255]` | 0.004 | 通过 |
| 174 | `test_phone_destination_restrictions[http://172.32.0.1]` | 0.003 | 通过 |
| 175 | `test_phone_destination_restrictions[http://192.0.2.1]` | 0.003 | 通过 |
| 176 | `test_phone_destination_restrictions[http://169.254.1.2]` | 0.003 | 通过 |
| 177 | `test_phone_destination_restrictions[http://100.128.0.1]` | 0.003 | 通过 |
| 178 | `test_phone_destination_restrictions[http://192.168.001.006]` | 0.003 | 通过 |
| 179 | `test_phone_destination_restrictions[http://8.8.8.8]` | 0.003 | 通过 |
| 180 | `test_phone_destination_restrictions[https://example.com]` | 0.003 | 通过 |
| 181 | `test_phone_destination_restrictions[http://100.63.0.1]` | 0.004 | 通过 |
| 182 | `test_phone_destination_restrictions[http://user@127.0.0.1]` | 0.004 | 通过 |
| 183 | `test_phone_destination_restrictions[http://127.0.0.1?foo]` | 0.003 | 通过 |
| 184 | `test_phone_destination_restrictions[http://127.0.0.1/file]` | 0.004 | 通过 |
| 185 | `test_phone_destination_restrictions[http://127.0.0.1:0]` | 0.004 | 通过 |
| 186 | `test_phone_destination_restrictions[ftp://127.0.0.1]` | 0.005 | 通过 |
| 187 | `test_private_bind_and_token` | 0.003 | 通过 |
| 188 | `test_lan_and_tailscale_hosts_are_valid_for_both_directions` | 0.004 | 通过 |
| 189 | `test_endpoints_require_authentication` | 0.822 | 通过 |
| 190 | `test_mailbox_idempotence_and_unicode` | 0.772 | 通过 |
| 191 | `test_malformed_input_and_traversal` | 0.758 | 通过 |
| 192 | `test_ticket_brief_contains_context_and_quotes_untrusted_markdown` | 0.483 | 通过 |
| 193 | `test_agent_task_keeps_original_chinese_and_distinguishes_completion[REPORT]` | 0.327 | 通过 |
| 194 | `test_agent_task_keeps_original_chinese_and_distinguishes_completion[NEEDS_PC]` | 0.329 | 通过 |
| 195 | `test_retried_legacy_report_is_accepted_only_if_unchanged` | 0.323 | 通过 |
| 196 | `test_large_ticket_does_not_truncate_raw_chat_or_trace` | 0.349 | 通过 |
| 197 | `test_context_attachment_is_listed_but_not_passed_to_document_tool` | 0.332 | 通过 |
| 198 | `test_registered_generic_tool_can_run_without_new_http_route` | 0.335 | 通过 |
| 199 | `test_missing_brief_recovered_without_clobbering_edited_files` | 0.340 | 通过 |
| 200 | `test_concurrent_submission_cannot_mix_two_ticket_versions` | 0.368 | 通过 |
| 201 | `test_inbox_is_passive_and_tool_failure_is_recorded_once` | 0.062 | 通过 |
| 202 | `test_startup_desktop_watch_and_restart` | 1.478 | 通过 |
| 203 | `test_retry_is_event_driven_and_no_redirects` | 1.542 | 通过 |
| 204 | `test_malformed_local_files_are_isolated` | 0.289 | 通过 |
| 205 | `test_invoice_pdf_and_text` | 0.395 | 通过 |
| 206 | `test_excel_diff_no_formula_execution` | 0.497 | 通过 |
| 207 | `test_real_loopback_http_in_both_directions` | 1.648 | 通过 |
| 208 | `test_html_to_pdf_disabled_without_opt_in` | 0.692 | 通过 |
| 209 | `test_optional_browser_disables_scripts` | 4.773 | 通过 |

