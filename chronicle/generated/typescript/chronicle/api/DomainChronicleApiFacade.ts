

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { ActivityClaimOrder, ActivityClaimOrder_JsonCodec, ActivityClaimOrder_UEBACodec } from './ActivityClaimOrder.js';
import { ActivityClaimOrderJobsQuery, ActivityClaimOrderJobsQuery_JsonCodec, ActivityClaimOrderJobsQuery_UEBACodec } from './ActivityClaimOrderJobsQuery.js';
import { ActivityClaimOrderJobsResult, ActivityClaimOrderJobsResult_JsonCodec, ActivityClaimOrderJobsResult_UEBACodec } from './ActivityClaimOrderJobsResult.js';
import { ActivityClaimOrderSort, ActivityClaimOrderSort_JsonCodec, ActivityClaimOrderSort_UEBACodec } from './ActivityClaimOrderSort.js';
import { ActivityClaimOrderSummaryResult, ActivityClaimOrderSummaryResult_JsonCodec, ActivityClaimOrderSummaryResult_UEBACodec } from './ActivityClaimOrderSummaryResult.js';
import { ActivityClassQueue, ActivityClassQueue_JsonCodec, ActivityClassQueue_UEBACodec } from './ActivityClassQueue.js';
import { ActivityCollector, ActivityCollector_JsonCodec, ActivityCollector_UEBACodec } from './ActivityCollector.js';
import { ActivityCollectorSort, ActivityCollectorSort_JsonCodec, ActivityCollectorSort_UEBACodec } from './ActivityCollectorSort.js';
import { ActivityJob, ActivityJob_JsonCodec, ActivityJob_UEBACodec } from './ActivityJob.js';
import { ActivityJobClaimOrder, ActivityJobClaimOrder_JsonCodec, ActivityJobClaimOrder_UEBACodec } from './ActivityJobClaimOrder.js';
import { ActivityJobClass, ActivityJobClass_JsonCodec, ActivityJobClass_UEBACodec } from './ActivityJobClass.js';
import { ActivityJobScope, ActivityJobScope_JsonCodec, ActivityJobScope_UEBACodec } from './ActivityJobScope.js';
import { ActivityJobSort, ActivityJobSort_JsonCodec, ActivityJobSort_UEBACodec } from './ActivityJobSort.js';
import { ActivityJobWaiting, ActivityJobWaiting_JsonCodec, ActivityJobWaiting_UEBACodec } from './ActivityJobWaiting.js';
import { ActivityJobsQuery, ActivityJobsQuery_JsonCodec, ActivityJobsQuery_UEBACodec } from './ActivityJobsQuery.js';
import { ActivityJobsResult, ActivityJobsResult_JsonCodec, ActivityJobsResult_UEBACodec } from './ActivityJobsResult.js';
import { ActivityQuery, ActivityQuery_JsonCodec, ActivityQuery_UEBACodec } from './ActivityQuery.js';
import { ActivityQueue, ActivityQueue_JsonCodec, ActivityQueue_UEBACodec } from './ActivityQueue.js';
import { ActivityResult, ActivityResult_JsonCodec, ActivityResult_UEBACodec } from './ActivityResult.js';
import { ArchiveHelpOffer, ArchiveHelpOffer_JsonCodec, ArchiveHelpOffer_UEBACodec } from './ArchiveHelpOffer.js';
import { ArchiveMatchKind, ArchiveMatchKind_JsonCodec, ArchiveMatchKind_UEBACodec } from './ArchiveMatchKind.js';
import { ArchiveQuery, ArchiveQuery_JsonCodec, ArchiveQuery_UEBACodec } from './ArchiveQuery.js';
import { ArchiveResult, ArchiveResult_JsonCodec, ArchiveResult_UEBACodec } from './ArchiveResult.js';
import { ArchiveRow, ArchiveRow_JsonCodec, ArchiveRow_UEBACodec } from './ArchiveRow.js';
import { ArchiveSearchEvidence, ArchiveSearchEvidence_JsonCodec, ArchiveSearchEvidence_UEBACodec } from './ArchiveSearchEvidence.js';
import { ArchiveSearchResult, ArchiveSearchResult_JsonCodec, ArchiveSearchResult_UEBACodec } from './ArchiveSearchResult.js';
import { ArchiveSort, ArchiveSort_JsonCodec, ArchiveSort_UEBACodec } from './ArchiveSort.js';
import { ArchiveSourceMatch, ArchiveSourceMatch_JsonCodec, ArchiveSourceMatch_UEBACodec } from './ArchiveSourceMatch.js';
import { ArchiveTextScope, ArchiveTextScope_JsonCodec, ArchiveTextScope_UEBACodec } from './ArchiveTextScope.js';
import { Chunk, Chunk_JsonCodec, Chunk_UEBACodec } from './Chunk.js';
import { ChunksResult, ChunksResult_JsonCodec, ChunksResult_UEBACodec } from './ChunksResult.js';
import { ClientEnvelope, ClientEnvelope_JsonCodec, ClientEnvelope_UEBACodec } from './ClientEnvelope.js';
import { CollectorCounters, CollectorCounters_JsonCodec, CollectorCounters_UEBACodec } from './CollectorCounters.js';
import { CollectorPhase, CollectorPhase_JsonCodec, CollectorPhase_UEBACodec } from './CollectorPhase.js';
import { CollectorProgressAck, CollectorProgressAck_JsonCodec, CollectorProgressAck_UEBACodec } from './CollectorProgressAck.js';
import { CollectorProgressUpdate, CollectorProgressUpdate_JsonCodec, CollectorProgressUpdate_UEBACodec } from './CollectorProgressUpdate.js';
import { CollectorStatus, CollectorStatus_JsonCodec, CollectorStatus_UEBACodec } from './CollectorStatus.js';
import { CollectorStatusResult, CollectorStatusResult_JsonCodec, CollectorStatusResult_UEBACodec } from './CollectorStatusResult.js';
import { Completion, Completion_JsonCodec, Completion_UEBACodec } from './Completion.js';
import { ContentView, ContentView_JsonCodec, ContentView_UEBACodec } from './ContentView.js';
import { ContextExcerpt, ContextExcerpt_JsonCodec, ContextExcerpt_UEBACodec } from './ContextExcerpt.js';
import { ExpressionHint, ExpressionHint_JsonCodec, ExpressionHint_UEBACodec } from './ExpressionHint.js';
import { ExpressionHintKind, ExpressionHintKind_JsonCodec, ExpressionHintKind_UEBACodec } from './ExpressionHintKind.js';
import { ExpressionHintQuery, ExpressionHintQuery_JsonCodec, ExpressionHintQuery_UEBACodec } from './ExpressionHintQuery.js';
import { ExpressionHintTarget, ExpressionHintTarget_JsonCodec, ExpressionHintTarget_UEBACodec } from './ExpressionHintTarget.js';
import { ExpressionHintsResult, ExpressionHintsResult_JsonCodec, ExpressionHintsResult_UEBACodec } from './ExpressionHintsResult.js';
import { Facet, Facet_JsonCodec, Facet_UEBACodec } from './Facet.js';
import { FacetsResult, FacetsResult_JsonCodec, FacetsResult_UEBACodec } from './FacetsResult.js';
import { Failure, Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { GroupInfo, GroupInfo_JsonCodec, GroupInfo_UEBACodec } from './GroupInfo.js';
import { GroupsResult, GroupsResult_JsonCodec, GroupsResult_UEBACodec } from './GroupsResult.js';
import { IndexingActiveJob, IndexingActiveJob_JsonCodec, IndexingActiveJob_UEBACodec } from './IndexingActiveJob.js';
import { IndexingAnnotation, IndexingAnnotation_JsonCodec, IndexingAnnotation_UEBACodec } from './IndexingAnnotation.js';
import { IndexingEmbedding, IndexingEmbedding_JsonCodec, IndexingEmbedding_UEBACodec } from './IndexingEmbedding.js';
import { IndexingFailureGroup, IndexingFailureGroup_JsonCodec, IndexingFailureGroup_UEBACodec } from './IndexingFailureGroup.js';
import { IndexingFailureStage, IndexingFailureStage_JsonCodec, IndexingFailureStage_UEBACodec } from './IndexingFailureStage.js';
import { IndexingProgress, IndexingProgress_JsonCodec, IndexingProgress_UEBACodec } from './IndexingProgress.js';
import { IndexingProvenance, IndexingProvenance_JsonCodec, IndexingProvenance_UEBACodec } from './IndexingProvenance.js';
import { IndexingSessions, IndexingSessions_JsonCodec, IndexingSessions_UEBACodec } from './IndexingSessions.js';
import { IndexingSettings, IndexingSettings_JsonCodec, IndexingSettings_UEBACodec } from './IndexingSettings.js';
import { IndexingTagging, IndexingTagging_JsonCodec, IndexingTagging_UEBACodec } from './IndexingTagging.js';
import { IndexingWindowBucket, IndexingWindowBucket_JsonCodec, IndexingWindowBucket_UEBACodec } from './IndexingWindowBucket.js';
import { IngestReceipt, IngestReceipt_JsonCodec, IngestReceipt_UEBACodec } from './IngestReceipt.js';
import { IngestRequest, IngestRequest_JsonCodec, IngestRequest_UEBACodec } from './IngestRequest.js';
import { InviteInfo, InviteInfo_JsonCodec, InviteInfo_UEBACodec } from './InviteInfo.js';
import { JobCounts, JobCounts_JsonCodec, JobCounts_UEBACodec } from './JobCounts.js';
import { JobInfo, JobInfo_JsonCodec, JobInfo_UEBACodec } from './JobInfo.js';
import { JobState, JobState_JsonCodec, JobState_UEBACodec } from './JobState.js';
import { ListedToken, ListedToken_JsonCodec, ListedToken_UEBACodec } from './ListedToken.js';
import { LoginRequest, LoginRequest_JsonCodec, LoginRequest_UEBACodec } from './LoginRequest.js';
import { LoginResponse, LoginResponse_JsonCodec, LoginResponse_UEBACodec } from './LoginResponse.js';
import { LogoutAck, LogoutAck_JsonCodec, LogoutAck_UEBACodec } from './LogoutAck.js';
import { MassRetryCounts, MassRetryCounts_JsonCodec, MassRetryCounts_UEBACodec } from './MassRetryCounts.js';
import { MassRetryPlan, MassRetryPlan_JsonCodec, MassRetryPlan_UEBACodec } from './MassRetryPlan.js';
import { MassRetryResult, MassRetryResult_JsonCodec, MassRetryResult_UEBACodec } from './MassRetryResult.js';
import { McpTestCatalog, McpTestCatalog_JsonCodec, McpTestCatalog_UEBACodec } from './McpTestCatalog.js';
import { McpTestEvent, McpTestEvent_JsonCodec, McpTestEvent_UEBACodec } from './McpTestEvent.js';
import { McpTestItem, McpTestItem_JsonCodec, McpTestItem_UEBACodec } from './McpTestItem.js';
import { McpTestLimits, McpTestLimits_JsonCodec, McpTestLimits_UEBACodec } from './McpTestLimits.js';
import { McpTestSnapshot, McpTestSnapshot_JsonCodec, McpTestSnapshot_UEBACodec } from './McpTestSnapshot.js';
import { McpTestState, McpTestState_JsonCodec, McpTestState_UEBACodec } from './McpTestState.js';
import { McpToolDefinition, McpToolDefinition_JsonCodec, McpToolDefinition_UEBACodec } from './McpToolDefinition.js';
import { Message, Message_JsonCodec, Message_UEBACodec } from './Message.js';
import { MessageContextResult, MessageContextResult_JsonCodec, MessageContextResult_UEBACodec } from './MessageContextResult.js';
import { MessageLocation, MessageLocation_JsonCodec, MessageLocation_UEBACodec } from './MessageLocation.js';
import { MessageSearchHit, MessageSearchHit_JsonCodec, MessageSearchHit_UEBACodec } from './MessageSearchHit.js';
import { MessagesResult, MessagesResult_JsonCodec, MessagesResult_UEBACodec } from './MessagesResult.js';
import { Metadata, Metadata_JsonCodec, Metadata_UEBACodec } from './Metadata.js';
import { ModelPurpose, ModelPurpose_JsonCodec, ModelPurpose_UEBACodec } from './ModelPurpose.js';
import { ModelRateBasis, ModelRateBasis_JsonCodec, ModelRateBasis_UEBACodec } from './ModelRateBasis.js';
import { ModelUsageResult, ModelUsageResult_JsonCodec, ModelUsageResult_UEBACodec } from './ModelUsageResult.js';
import { ModelUsageSlice, ModelUsageSlice_JsonCodec, ModelUsageSlice_UEBACodec } from './ModelUsageSlice.js';
import { MutationReceipt, MutationReceipt_JsonCodec, MutationReceipt_UEBACodec } from './MutationReceipt.js';
import { Operation, Operation_JsonCodec, Operation_UEBACodec } from './Operation.js';
import { OwnerReindexPlan, OwnerReindexPlan_JsonCodec, OwnerReindexPlan_UEBACodec } from './OwnerReindexPlan.js';
import { OwnerReindexResult, OwnerReindexResult_JsonCodec, OwnerReindexResult_UEBACodec } from './OwnerReindexResult.js';
import { PassageFormat, PassageFormat_JsonCodec, PassageFormat_UEBACodec } from './PassageFormat.js';
import { PassageInfo, PassageInfo_JsonCodec, PassageInfo_UEBACodec } from './PassageInfo.js';
import { PassagePoint, PassagePoint_JsonCodec, PassagePoint_UEBACodec } from './PassagePoint.js';
import { PassageSourceSpan, PassageSourceSpan_JsonCodec, PassageSourceSpan_UEBACodec } from './PassageSourceSpan.js';
import { PassageSpansResult, PassageSpansResult_JsonCodec, PassageSpansResult_UEBACodec } from './PassageSpansResult.js';
import { PassagesResult, PassagesResult_JsonCodec, PassagesResult_UEBACodec } from './PassagesResult.js';
import { ProfileSwitchPreview, ProfileSwitchPreview_JsonCodec, ProfileSwitchPreview_UEBACodec } from './ProfileSwitchPreview.js';
import { ProfileSwitchReceipt, ProfileSwitchReceipt_JsonCodec, ProfileSwitchReceipt_UEBACodec } from './ProfileSwitchReceipt.js';
import { ProfileSwitchRequest, ProfileSwitchRequest_JsonCodec, ProfileSwitchRequest_UEBACodec } from './ProfileSwitchRequest.js';
import { RawFile, RawFile_JsonCodec, RawFile_UEBACodec } from './RawFile.js';
import { RawFileInfo, RawFileInfo_JsonCodec, RawFileInfo_UEBACodec } from './RawFileInfo.js';
import { RawManifest, RawManifest_JsonCodec, RawManifest_UEBACodec } from './RawManifest.js';
import { RawResult, RawResult_JsonCodec, RawResult_UEBACodec } from './RawResult.js';
import { ReindexStatusResult, ReindexStatusResult_JsonCodec, ReindexStatusResult_UEBACodec } from './ReindexStatusResult.js';
import { RelatedResult, RelatedResult_JsonCodec, RelatedResult_UEBACodec } from './RelatedResult.js';
import { Result, Result_JsonCodec, Result_UEBACodec } from './Result.js';
import { RetryFailedCounts, RetryFailedCounts_JsonCodec, RetryFailedCounts_UEBACodec } from './RetryFailedCounts.js';
import { RetryFailedPlan, RetryFailedPlan_JsonCodec, RetryFailedPlan_UEBACodec } from './RetryFailedPlan.js';
import { RetryFailedResult, RetryFailedResult_JsonCodec, RetryFailedResult_UEBACodec } from './RetryFailedResult.js';
import { Scope, Scope_JsonCodec, Scope_UEBACodec } from './Scope.js';
import { SearchCountScope, SearchCountScope_JsonCodec, SearchCountScope_UEBACodec } from './SearchCountScope.js';
import { SearchFilter, SearchFilter_JsonCodec, SearchFilter_UEBACodec } from './SearchFilter.js';
import { SearchHit, SearchHit_JsonCodec, SearchHit_UEBACodec } from './SearchHit.js';
import { SearchMode, SearchMode_JsonCodec, SearchMode_UEBACodec } from './SearchMode.js';
import { SearchQuery, SearchQuery_JsonCodec, SearchQuery_UEBACodec } from './SearchQuery.js';
import { SearchResult, SearchResult_JsonCodec, SearchResult_UEBACodec } from './SearchResult.js';
import { SearchScope, SearchScope_JsonCodec, SearchScope_UEBACodec } from './SearchScope.js';
import { ServerEnvelope, ServerEnvelope_JsonCodec, ServerEnvelope_UEBACodec } from './ServerEnvelope.js';
import { SessionInfo, SessionInfo_JsonCodec, SessionInfo_UEBACodec } from './SessionInfo.js';
import { SessionMessageSearchResult, SessionMessageSearchResult_JsonCodec, SessionMessageSearchResult_UEBACodec } from './SessionMessageSearchResult.js';
import { SessionResult, SessionResult_JsonCodec, SessionResult_UEBACodec } from './SessionResult.js';
import { SortDirection, SortDirection_JsonCodec, SortDirection_UEBACodec } from './SortDirection.js';
import { SourceFormat, SourceFormat_JsonCodec, SourceFormat_UEBACodec } from './SourceFormat.js';
import { SourceIdentity, SourceIdentity_JsonCodec, SourceIdentity_UEBACodec } from './SourceIdentity.js';
import { Span, Span_JsonCodec, Span_UEBACodec } from './Span.js';
import { StatusResult, StatusResult_JsonCodec, StatusResult_UEBACodec } from './StatusResult.js';
import { TokenInfo, TokenInfo_JsonCodec, TokenInfo_UEBACodec } from './TokenInfo.js';
import { TokenRateWindow, TokenRateWindow_JsonCodec, TokenRateWindow_UEBACodec } from './TokenRateWindow.js';
import { TokenResult, TokenResult_JsonCodec, TokenResult_UEBACodec } from './TokenResult.js';
import { TokenSource, TokenSource_JsonCodec, TokenSource_UEBACodec } from './TokenSource.js';
import { TokensResult, TokensResult_JsonCodec, TokensResult_UEBACodec } from './TokensResult.js';
import { UploadBase, UploadBase_JsonCodec, UploadBase_UEBACodec } from './UploadBase.js';
import { UploadLimits, UploadLimits_JsonCodec, UploadLimits_UEBACodec } from './UploadLimits.js';
import { UploadOpen, UploadOpen_JsonCodec, UploadOpen_UEBACodec } from './UploadOpen.js';
import { UploadPart, UploadPart_JsonCodec, UploadPart_UEBACodec } from './UploadPart.js';
import { UploadPhase, UploadPhase_JsonCodec, UploadPhase_UEBACodec } from './UploadPhase.js';
import { UploadState, UploadState_JsonCodec, UploadState_UEBACodec } from './UploadState.js';
import { UserInfo, UserInfo_JsonCodec, UserInfo_UEBACodec } from './UserInfo.js';
import { VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec } from './VersionInfo.js';

class DomainChronicleApiV1_9_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(ActivityClaimOrder_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityClaimOrder_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityClaimOrderJobsQuery_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityClaimOrderJobsQuery_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityClaimOrderJobsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityClaimOrderJobsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityClaimOrderSort_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityClaimOrderSort_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityClaimOrderSummaryResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityClaimOrderSummaryResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityClassQueue_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityClassQueue_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityCollector_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityCollector_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityCollectorSort_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityCollectorSort_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJob_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJob_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJobClaimOrder_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJobClaimOrder_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJobClass_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJobClass_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJobScope_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJobScope_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJobSort_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJobSort_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJobWaiting_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJobWaiting_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJobsQuery_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJobsQuery_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityJobsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityJobsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityQuery_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityQuery_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityQueue_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityQueue_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActivityResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActivityResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveHelpOffer_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveHelpOffer_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveMatchKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveMatchKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveQuery_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveQuery_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveRow_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveRow_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveSearchEvidence_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveSearchEvidence_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveSearchResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveSearchResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveSort_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveSort_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveSourceMatch_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveSourceMatch_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ArchiveTextScope_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ArchiveTextScope_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Chunk_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Chunk_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ChunksResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ChunksResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ClientEnvelope_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ClientEnvelope_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CollectorCounters_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CollectorCounters_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CollectorPhase_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CollectorPhase_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CollectorProgressAck_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CollectorProgressAck_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CollectorProgressUpdate_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CollectorProgressUpdate_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CollectorStatus_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CollectorStatus_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CollectorStatusResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CollectorStatusResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Completion_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Completion_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ContentView_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ContentView_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ContextExcerpt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ContextExcerpt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ExpressionHint_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ExpressionHint_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ExpressionHintKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ExpressionHintKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ExpressionHintQuery_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ExpressionHintQuery_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ExpressionHintTarget_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ExpressionHintTarget_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ExpressionHintsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ExpressionHintsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Facet_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Facet_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FacetsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FacetsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Failure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(GroupInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => GroupInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(GroupsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => GroupsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingActiveJob_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingActiveJob_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingAnnotation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingAnnotation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingEmbedding_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingEmbedding_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingFailureGroup_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingFailureGroup_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingFailureStage_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingFailureStage_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingProgress_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingProgress_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingProvenance_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingProvenance_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingSessions_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingSessions_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingSettings_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingSettings_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingTagging_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingTagging_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IndexingWindowBucket_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IndexingWindowBucket_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IngestReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IngestReceipt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IngestRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IngestRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InviteInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InviteInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JobCounts_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JobCounts_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JobInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JobInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JobState_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JobState_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ListedToken_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ListedToken_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LoginRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LoginRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LoginResponse_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LoginResponse_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LogoutAck_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LogoutAck_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MassRetryCounts_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MassRetryCounts_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MassRetryPlan_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MassRetryPlan_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MassRetryResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MassRetryResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(McpTestCatalog_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => McpTestCatalog_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(McpTestEvent_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => McpTestEvent_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(McpTestItem_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => McpTestItem_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(McpTestLimits_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => McpTestLimits_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(McpTestSnapshot_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => McpTestSnapshot_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(McpTestState_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => McpTestState_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(McpToolDefinition_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => McpToolDefinition_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Message_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Message_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MessageContextResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MessageContextResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MessageLocation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MessageLocation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MessageSearchHit_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MessageSearchHit_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MessagesResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MessagesResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Metadata_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Metadata_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ModelPurpose_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ModelPurpose_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ModelRateBasis_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ModelRateBasis_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ModelUsageResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ModelUsageResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ModelUsageSlice_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ModelUsageSlice_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(MutationReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => MutationReceipt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Operation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Operation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(OwnerReindexPlan_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => OwnerReindexPlan_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(OwnerReindexResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => OwnerReindexResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PassageFormat_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PassageFormat_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PassageInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PassageInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PassagePoint_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PassagePoint_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PassageSourceSpan_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PassageSourceSpan_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PassageSpansResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PassageSpansResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PassagesResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PassagesResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProfileSwitchPreview_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProfileSwitchPreview_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProfileSwitchReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProfileSwitchReceipt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProfileSwitchRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProfileSwitchRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RawFile_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RawFile_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RawFileInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RawFileInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RawManifest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RawManifest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RawResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RawResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReindexStatusResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReindexStatusResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RelatedResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RelatedResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Result_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Result_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetryFailedCounts_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetryFailedCounts_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetryFailedPlan_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetryFailedPlan_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetryFailedResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetryFailedResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Scope_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Scope_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchCountScope_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchCountScope_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchFilter_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchFilter_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchHit_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchHit_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchMode_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchMode_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchQuery_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchQuery_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchScope_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchScope_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ServerEnvelope_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ServerEnvelope_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SessionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SessionInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SessionMessageSearchResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SessionMessageSearchResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SessionResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SessionResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SortDirection_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SortDirection_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SourceFormat_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SourceFormat_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SourceIdentity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SourceIdentity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Span_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Span_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(StatusResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => StatusResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TokenInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TokenInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TokenRateWindow_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TokenRateWindow_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TokenResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TokenResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TokenSource_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TokenSource_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(TokensResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => TokensResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UploadBase_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UploadBase_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UploadLimits_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UploadLimits_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UploadOpen_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UploadOpen_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UploadPart_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UploadPart_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UploadPhase_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UploadPhase_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UploadState_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UploadState_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(UserInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => UserInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(VersionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => VersionInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainChronicleApiV1_9_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(ActivityClaimOrder_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityClaimOrder_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityClaimOrderJobsQuery_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityClaimOrderJobsQuery_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityClaimOrderJobsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityClaimOrderJobsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityClaimOrderSort_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityClaimOrderSort_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityClaimOrderSummaryResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityClaimOrderSummaryResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityClassQueue_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityClassQueue_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityCollector_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityCollector_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityCollectorSort_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityCollectorSort_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJob_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJob_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJobClaimOrder_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJobClaimOrder_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJobClass_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJobClass_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJobScope_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJobScope_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJobSort_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJobSort_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJobWaiting_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJobWaiting_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJobsQuery_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJobsQuery_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityJobsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityJobsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityQuery_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityQuery_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityQueue_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityQueue_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActivityResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActivityResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveHelpOffer_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveHelpOffer_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveMatchKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveMatchKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveQuery_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveQuery_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveRow_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveRow_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveSearchEvidence_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveSearchEvidence_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveSearchResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveSearchResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveSort_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveSort_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveSourceMatch_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveSourceMatch_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ArchiveTextScope_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ArchiveTextScope_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Chunk_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Chunk_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ChunksResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ChunksResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ClientEnvelope_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ClientEnvelope_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CollectorCounters_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CollectorCounters_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CollectorPhase_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CollectorPhase_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CollectorProgressAck_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CollectorProgressAck_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CollectorProgressUpdate_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CollectorProgressUpdate_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CollectorStatus_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CollectorStatus_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CollectorStatusResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CollectorStatusResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Completion_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Completion_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ContentView_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ContentView_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ContextExcerpt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ContextExcerpt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ExpressionHint_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ExpressionHint_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ExpressionHintKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ExpressionHintKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ExpressionHintQuery_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ExpressionHintQuery_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ExpressionHintTarget_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ExpressionHintTarget_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ExpressionHintsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ExpressionHintsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Facet_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Facet_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FacetsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FacetsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Failure_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Failure_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(GroupInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => GroupInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(GroupsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => GroupsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingActiveJob_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingActiveJob_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingAnnotation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingAnnotation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingEmbedding_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingEmbedding_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingFailureGroup_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingFailureGroup_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingFailureStage_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingFailureStage_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingProgress_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingProgress_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingProvenance_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingProvenance_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingSessions_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingSessions_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingSettings_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingSettings_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingTagging_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingTagging_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IndexingWindowBucket_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IndexingWindowBucket_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IngestReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IngestReceipt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IngestRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IngestRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InviteInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InviteInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JobCounts_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JobCounts_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JobInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JobInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JobState_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JobState_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ListedToken_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ListedToken_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LoginRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LoginRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LoginResponse_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LoginResponse_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LogoutAck_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LogoutAck_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MassRetryCounts_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MassRetryCounts_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MassRetryPlan_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MassRetryPlan_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MassRetryResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MassRetryResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(McpTestCatalog_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => McpTestCatalog_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(McpTestEvent_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => McpTestEvent_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(McpTestItem_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => McpTestItem_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(McpTestLimits_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => McpTestLimits_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(McpTestSnapshot_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => McpTestSnapshot_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(McpTestState_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => McpTestState_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(McpToolDefinition_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => McpToolDefinition_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Message_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Message_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MessageContextResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MessageContextResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MessageLocation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MessageLocation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MessageSearchHit_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MessageSearchHit_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MessagesResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MessagesResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Metadata_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Metadata_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ModelPurpose_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ModelPurpose_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ModelRateBasis_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ModelRateBasis_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ModelUsageResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ModelUsageResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ModelUsageSlice_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ModelUsageSlice_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(MutationReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => MutationReceipt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Operation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Operation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(OwnerReindexPlan_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => OwnerReindexPlan_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(OwnerReindexResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => OwnerReindexResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PassageFormat_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PassageFormat_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PassageInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PassageInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PassagePoint_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PassagePoint_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PassageSourceSpan_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PassageSourceSpan_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PassageSpansResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PassageSpansResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PassagesResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PassagesResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProfileSwitchPreview_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProfileSwitchPreview_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProfileSwitchReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProfileSwitchReceipt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProfileSwitchRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProfileSwitchRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RawFile_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RawFile_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RawFileInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RawFileInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RawManifest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RawManifest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RawResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RawResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReindexStatusResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReindexStatusResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RelatedResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RelatedResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Result_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Result_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetryFailedCounts_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetryFailedCounts_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetryFailedPlan_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetryFailedPlan_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetryFailedResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetryFailedResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Scope_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Scope_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchCountScope_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchCountScope_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchFilter_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchFilter_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchHit_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchHit_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchMode_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchMode_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchQuery_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchQuery_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchScope_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchScope_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ServerEnvelope_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ServerEnvelope_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SessionInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SessionInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SessionMessageSearchResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SessionMessageSearchResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SessionResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SessionResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SortDirection_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SortDirection_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SourceFormat_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SourceFormat_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SourceIdentity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SourceIdentity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Span_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Span_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(StatusResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => StatusResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TokenInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TokenInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TokenRateWindow_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TokenRateWindow_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TokenResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TokenResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TokenSource_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TokenSource_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(TokensResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => TokensResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UploadBase_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UploadBase_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UploadLimits_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UploadLimits_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UploadOpen_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UploadOpen_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UploadPart_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UploadPart_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UploadPhase_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UploadPhase_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UploadState_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UploadState_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(UserInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => UserInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(VersionInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => VersionInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
    }
}

class DomainChronicleApiV1_9_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '1.9.0'; }
}

class DomainChronicleApiV1_9_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "chronicle.api/:#ActivityClaimOrder": ['1.9.0'],
        "chronicle.api/:#ActivityClaimOrderJobsQuery": ['1.9.0'],
        "chronicle.api/:#ActivityClaimOrderJobsResult": ['1.9.0'],
        "chronicle.api/:#ActivityClaimOrderSort": ['1.9.0'],
        "chronicle.api/:#ActivityClaimOrderSummaryResult": ['1.9.0'],
        "chronicle.api/:#ActivityClassQueue": ['1.9.0'],
        "chronicle.api/:#ActivityCollector": ['1.9.0'],
        "chronicle.api/:#ActivityCollectorSort": ['1.9.0'],
        "chronicle.api/:#ActivityJob": ['1.9.0'],
        "chronicle.api/:#ActivityJobClaimOrder": ['1.9.0'],
        "chronicle.api/:#ActivityJobClass": ['1.9.0'],
        "chronicle.api/:#ActivityJobScope": ['1.9.0'],
        "chronicle.api/:#ActivityJobSort": ['1.9.0'],
        "chronicle.api/:#ActivityJobWaiting": ['1.9.0'],
        "chronicle.api/:#ActivityJobsQuery": ['1.9.0'],
        "chronicle.api/:#ActivityJobsResult": ['1.9.0'],
        "chronicle.api/:#ActivityQuery": ['1.9.0'],
        "chronicle.api/:#ActivityQueue": ['1.9.0'],
        "chronicle.api/:#ActivityResult": ['1.9.0'],
        "chronicle.api/:#ArchiveHelpOffer": ['1.9.0'],
        "chronicle.api/:#ArchiveMatchKind": ['1.9.0'],
        "chronicle.api/:#ArchiveQuery": ['1.9.0'],
        "chronicle.api/:#ArchiveResult": ['1.9.0'],
        "chronicle.api/:#ArchiveRow": ['1.9.0'],
        "chronicle.api/:#ArchiveSearchEvidence": ['1.9.0'],
        "chronicle.api/:#ArchiveSearchResult": ['1.9.0'],
        "chronicle.api/:#ArchiveSort": ['1.9.0'],
        "chronicle.api/:#ArchiveSourceMatch": ['1.9.0'],
        "chronicle.api/:#ArchiveTextScope": ['1.9.0'],
        "chronicle.api/:#Chunk": ['1.9.0'],
        "chronicle.api/:#ChunksResult": ['1.9.0'],
        "chronicle.api/:#ClientEnvelope": ['1.9.0'],
        "chronicle.api/:#CollectorCounters": ['1.9.0'],
        "chronicle.api/:#CollectorPhase": ['1.9.0'],
        "chronicle.api/:#CollectorProgressAck": ['1.9.0'],
        "chronicle.api/:#CollectorProgressUpdate": ['1.9.0'],
        "chronicle.api/:#CollectorStatus": ['1.9.0'],
        "chronicle.api/:#CollectorStatusResult": ['1.9.0'],
        "chronicle.api/:#Completion": ['1.9.0'],
        "chronicle.api/:#ContentView": ['1.9.0'],
        "chronicle.api/:#ContextExcerpt": ['1.9.0'],
        "chronicle.api/:#ExpressionHint": ['1.9.0'],
        "chronicle.api/:#ExpressionHintKind": ['1.9.0'],
        "chronicle.api/:#ExpressionHintQuery": ['1.9.0'],
        "chronicle.api/:#ExpressionHintTarget": ['1.9.0'],
        "chronicle.api/:#ExpressionHintsResult": ['1.9.0'],
        "chronicle.api/:#Facet": ['1.9.0'],
        "chronicle.api/:#FacetsResult": ['1.9.0'],
        "chronicle.api/:#Failure": ['1.9.0'],
        "chronicle.api/:#GroupInfo": ['1.9.0'],
        "chronicle.api/:#GroupsResult": ['1.9.0'],
        "chronicle.api/:#IndexingActiveJob": ['1.9.0'],
        "chronicle.api/:#IndexingAnnotation": ['1.9.0'],
        "chronicle.api/:#IndexingEmbedding": ['1.9.0'],
        "chronicle.api/:#IndexingFailureGroup": ['1.9.0'],
        "chronicle.api/:#IndexingFailureStage": ['1.9.0'],
        "chronicle.api/:#IndexingProgress": ['1.9.0'],
        "chronicle.api/:#IndexingProvenance": ['1.9.0'],
        "chronicle.api/:#IndexingSessions": ['1.9.0'],
        "chronicle.api/:#IndexingSettings": ['1.9.0'],
        "chronicle.api/:#IndexingTagging": ['1.9.0'],
        "chronicle.api/:#IndexingWindowBucket": ['1.9.0'],
        "chronicle.api/:#IngestReceipt": ['1.9.0'],
        "chronicle.api/:#IngestRequest": ['1.9.0'],
        "chronicle.api/:#InviteInfo": ['1.9.0'],
        "chronicle.api/:#JobCounts": ['1.9.0'],
        "chronicle.api/:#JobInfo": ['1.9.0'],
        "chronicle.api/:#JobState": ['1.9.0'],
        "chronicle.api/:#ListedToken": ['1.9.0'],
        "chronicle.api/:#LoginRequest": ['1.9.0'],
        "chronicle.api/:#LoginResponse": ['1.9.0'],
        "chronicle.api/:#LogoutAck": ['1.9.0'],
        "chronicle.api/:#MassRetryCounts": ['1.9.0'],
        "chronicle.api/:#MassRetryPlan": ['1.9.0'],
        "chronicle.api/:#MassRetryResult": ['1.9.0'],
        "chronicle.api/:#McpTestCatalog": ['1.9.0'],
        "chronicle.api/:#McpTestEvent": ['1.9.0'],
        "chronicle.api/:#McpTestItem": ['1.9.0'],
        "chronicle.api/:#McpTestLimits": ['1.9.0'],
        "chronicle.api/:#McpTestSnapshot": ['1.9.0'],
        "chronicle.api/:#McpTestState": ['1.9.0'],
        "chronicle.api/:#McpToolDefinition": ['1.9.0'],
        "chronicle.api/:#Message": ['1.9.0'],
        "chronicle.api/:#MessageContextResult": ['1.9.0'],
        "chronicle.api/:#MessageLocation": ['1.9.0'],
        "chronicle.api/:#MessageSearchHit": ['1.9.0'],
        "chronicle.api/:#MessagesResult": ['1.9.0'],
        "chronicle.api/:#Metadata": ['1.9.0'],
        "chronicle.api/:#ModelPurpose": ['1.9.0'],
        "chronicle.api/:#ModelRateBasis": ['1.9.0'],
        "chronicle.api/:#ModelUsageResult": ['1.9.0'],
        "chronicle.api/:#ModelUsageSlice": ['1.9.0'],
        "chronicle.api/:#MutationReceipt": ['1.9.0'],
        "chronicle.api/:#Operation": ['1.9.0'],
        "chronicle.api/:#OwnerReindexPlan": ['1.9.0'],
        "chronicle.api/:#OwnerReindexResult": ['1.9.0'],
        "chronicle.api/:#PassageFormat": ['1.9.0'],
        "chronicle.api/:#PassageInfo": ['1.9.0'],
        "chronicle.api/:#PassagePoint": ['1.9.0'],
        "chronicle.api/:#PassageSourceSpan": ['1.9.0'],
        "chronicle.api/:#PassageSpansResult": ['1.9.0'],
        "chronicle.api/:#PassagesResult": ['1.9.0'],
        "chronicle.api/:#ProfileSwitchPreview": ['1.9.0'],
        "chronicle.api/:#ProfileSwitchReceipt": ['1.9.0'],
        "chronicle.api/:#ProfileSwitchRequest": ['1.9.0'],
        "chronicle.api/:#RawFile": ['1.9.0'],
        "chronicle.api/:#RawFileInfo": ['1.9.0'],
        "chronicle.api/:#RawManifest": ['1.9.0'],
        "chronicle.api/:#RawResult": ['1.9.0'],
        "chronicle.api/:#ReindexStatusResult": ['1.9.0'],
        "chronicle.api/:#RelatedResult": ['1.9.0'],
        "chronicle.api/:#Result": ['1.9.0'],
        "chronicle.api/:#RetryFailedCounts": ['1.9.0'],
        "chronicle.api/:#RetryFailedPlan": ['1.9.0'],
        "chronicle.api/:#RetryFailedResult": ['1.9.0'],
        "chronicle.api/:#Scope": ['1.9.0'],
        "chronicle.api/:#SearchCountScope": ['1.9.0'],
        "chronicle.api/:#SearchFilter": ['1.9.0'],
        "chronicle.api/:#SearchHit": ['1.9.0'],
        "chronicle.api/:#SearchMode": ['1.9.0'],
        "chronicle.api/:#SearchQuery": ['1.9.0'],
        "chronicle.api/:#SearchResult": ['1.9.0'],
        "chronicle.api/:#SearchScope": ['1.9.0'],
        "chronicle.api/:#ServerEnvelope": ['1.9.0'],
        "chronicle.api/:#SessionInfo": ['1.9.0'],
        "chronicle.api/:#SessionMessageSearchResult": ['1.9.0'],
        "chronicle.api/:#SessionResult": ['1.9.0'],
        "chronicle.api/:#SortDirection": ['1.9.0'],
        "chronicle.api/:#SourceFormat": ['1.9.0'],
        "chronicle.api/:#SourceIdentity": ['1.9.0'],
        "chronicle.api/:#Span": ['1.9.0'],
        "chronicle.api/:#StatusResult": ['1.9.0'],
        "chronicle.api/:#TokenInfo": ['1.9.0'],
        "chronicle.api/:#TokenRateWindow": ['1.9.0'],
        "chronicle.api/:#TokenResult": ['1.9.0'],
        "chronicle.api/:#TokenSource": ['1.9.0'],
        "chronicle.api/:#TokensResult": ['1.9.0'],
        "chronicle.api/:#UploadBase": ['1.9.0'],
        "chronicle.api/:#UploadLimits": ['1.9.0'],
        "chronicle.api/:#UploadOpen": ['1.9.0'],
        "chronicle.api/:#UploadPart": ['1.9.0'],
        "chronicle.api/:#UploadPhase": ['1.9.0'],
        "chronicle.api/:#UploadState": ['1.9.0'],
        "chronicle.api/:#UserInfo": ['1.9.0'],
        "chronicle.api/:#VersionInfo": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#AwaitingLargeLane": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#AwaitingLargePermit": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#AwaitingReclaim": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#BlockedByOlderRevision": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#Held": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#IndexingOff": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#LeaseExhaustedPending": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#LeaseExpiredAwaitingReclaim": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#ProfileNotRun": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#Queued": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#RunningWithoutLease": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityCollectors": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityJobs": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#ExpressionHintTarget]#Archive": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#McpTestItem]#Response": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#McpTestItem]#ToolCall": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#McpTestItem]#ToolResult": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#AcceptInvite": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Activity": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderJobs": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderSummary": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ActivityJobs": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ApplyMassRetry": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ApplyOwnerReindex": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ApplyRetryFailed": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Archive": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ArchiveSearch": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#CancelMcpTest": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#CollectionStatus": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#CreateGroup": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#DeleteGroup": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ExpressionHints": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Facets": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#GetChunks": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#GetMessages": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#GetPassageSpans": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#GetPassages": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#GetRaw": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#GetReindexStatus": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#GetSession": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Hello": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#IngestStatus": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Invite": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#LeaveGroup": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ListGroups": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ListTokens": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#LocateMessage": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Logout": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#McpTestTools": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#MintToken": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ModelUsage": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Ping": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Pong": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#PreviewMassRetry": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#PreviewOwnerReindex": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#PreviewRetryFailed": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Purge": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ReadMcpTest": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ReadMessageContext": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Receipt": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Related": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#RemoveMember": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#RetryJob": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#RevokeToken": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ScopedFacets": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#ScopedSearch": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Search": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#SearchSessionMessages": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#StartMcpTest": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Operation]#Whoami": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Activity": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderJobs": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderSummary": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#ActivityJobs": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Archive": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#ArchiveSearch": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Chunks": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#CollectionStatus": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Error": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#ExpressionHints": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Facets": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Groups": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Hello": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#HelloWithArchiveReader": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#LocatedMessage": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#MassRetried": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#MassRetryPreview": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#McpTestRun": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#McpTestTools": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#MessageContext": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Messages": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#ModelUsage": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Mutation": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#OwnerReindexPreview": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#OwnerReindexed": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#PassageSpans": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Passages": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Ping": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Pong": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Raw": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#ReindexStatus": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Related": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#RetryFailed": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#RetryFailedPreview": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Search": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Session": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#SessionMessageSearch": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Status": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Token": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Tokens": ['1.9.0'],
        "chronicle.api/[chronicle.api/:#Result]#Whoami": ['1.9.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "chronicle.api/:#ActivityClaimOrder": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityClaimOrderJobsQuery": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityClaimOrderJobsResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityClaimOrderSort": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityClaimOrderSummaryResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityClassQueue": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityCollector": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityCollectorSort": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJob": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJobClaimOrder": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJobClass": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJobScope": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJobSort": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJobWaiting": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJobsQuery": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityJobsResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityQuery": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityQueue": { '1.9.0': 'identical' },
        "chronicle.api/:#ActivityResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveHelpOffer": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveMatchKind": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveQuery": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveRow": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveSearchEvidence": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveSearchResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveSort": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveSourceMatch": { '1.9.0': 'identical' },
        "chronicle.api/:#ArchiveTextScope": { '1.9.0': 'identical' },
        "chronicle.api/:#Chunk": { '1.9.0': 'identical' },
        "chronicle.api/:#ChunksResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ClientEnvelope": { '1.9.0': 'identical' },
        "chronicle.api/:#CollectorCounters": { '1.9.0': 'identical' },
        "chronicle.api/:#CollectorPhase": { '1.9.0': 'identical' },
        "chronicle.api/:#CollectorProgressAck": { '1.9.0': 'identical' },
        "chronicle.api/:#CollectorProgressUpdate": { '1.9.0': 'identical' },
        "chronicle.api/:#CollectorStatus": { '1.9.0': 'identical' },
        "chronicle.api/:#CollectorStatusResult": { '1.9.0': 'identical' },
        "chronicle.api/:#Completion": { '1.9.0': 'identical' },
        "chronicle.api/:#ContentView": { '1.9.0': 'identical' },
        "chronicle.api/:#ContextExcerpt": { '1.9.0': 'identical' },
        "chronicle.api/:#ExpressionHint": { '1.9.0': 'identical' },
        "chronicle.api/:#ExpressionHintKind": { '1.9.0': 'identical' },
        "chronicle.api/:#ExpressionHintQuery": { '1.9.0': 'identical' },
        "chronicle.api/:#ExpressionHintTarget": { '1.9.0': 'identical' },
        "chronicle.api/:#ExpressionHintsResult": { '1.9.0': 'identical' },
        "chronicle.api/:#Facet": { '1.9.0': 'identical' },
        "chronicle.api/:#FacetsResult": { '1.9.0': 'identical' },
        "chronicle.api/:#Failure": { '1.9.0': 'identical' },
        "chronicle.api/:#GroupInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#GroupsResult": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingActiveJob": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingAnnotation": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingEmbedding": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingFailureGroup": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingFailureStage": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingProgress": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingProvenance": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingSessions": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingSettings": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingTagging": { '1.9.0': 'identical' },
        "chronicle.api/:#IndexingWindowBucket": { '1.9.0': 'identical' },
        "chronicle.api/:#IngestReceipt": { '1.9.0': 'identical' },
        "chronicle.api/:#IngestRequest": { '1.9.0': 'identical' },
        "chronicle.api/:#InviteInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#JobCounts": { '1.9.0': 'identical' },
        "chronicle.api/:#JobInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#JobState": { '1.9.0': 'identical' },
        "chronicle.api/:#ListedToken": { '1.9.0': 'identical' },
        "chronicle.api/:#LoginRequest": { '1.9.0': 'identical' },
        "chronicle.api/:#LoginResponse": { '1.9.0': 'identical' },
        "chronicle.api/:#LogoutAck": { '1.9.0': 'identical' },
        "chronicle.api/:#MassRetryCounts": { '1.9.0': 'identical' },
        "chronicle.api/:#MassRetryPlan": { '1.9.0': 'identical' },
        "chronicle.api/:#MassRetryResult": { '1.9.0': 'identical' },
        "chronicle.api/:#McpTestCatalog": { '1.9.0': 'identical' },
        "chronicle.api/:#McpTestEvent": { '1.9.0': 'identical' },
        "chronicle.api/:#McpTestItem": { '1.9.0': 'identical' },
        "chronicle.api/:#McpTestLimits": { '1.9.0': 'identical' },
        "chronicle.api/:#McpTestSnapshot": { '1.9.0': 'identical' },
        "chronicle.api/:#McpTestState": { '1.9.0': 'identical' },
        "chronicle.api/:#McpToolDefinition": { '1.9.0': 'identical' },
        "chronicle.api/:#Message": { '1.9.0': 'identical' },
        "chronicle.api/:#MessageContextResult": { '1.9.0': 'identical' },
        "chronicle.api/:#MessageLocation": { '1.9.0': 'identical' },
        "chronicle.api/:#MessageSearchHit": { '1.9.0': 'identical' },
        "chronicle.api/:#MessagesResult": { '1.9.0': 'identical' },
        "chronicle.api/:#Metadata": { '1.9.0': 'identical' },
        "chronicle.api/:#ModelPurpose": { '1.9.0': 'identical' },
        "chronicle.api/:#ModelRateBasis": { '1.9.0': 'identical' },
        "chronicle.api/:#ModelUsageResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ModelUsageSlice": { '1.9.0': 'identical' },
        "chronicle.api/:#MutationReceipt": { '1.9.0': 'identical' },
        "chronicle.api/:#Operation": { '1.9.0': 'identical' },
        "chronicle.api/:#OwnerReindexPlan": { '1.9.0': 'identical' },
        "chronicle.api/:#OwnerReindexResult": { '1.9.0': 'identical' },
        "chronicle.api/:#PassageFormat": { '1.9.0': 'identical' },
        "chronicle.api/:#PassageInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#PassagePoint": { '1.9.0': 'identical' },
        "chronicle.api/:#PassageSourceSpan": { '1.9.0': 'identical' },
        "chronicle.api/:#PassageSpansResult": { '1.9.0': 'identical' },
        "chronicle.api/:#PassagesResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ProfileSwitchPreview": { '1.9.0': 'identical' },
        "chronicle.api/:#ProfileSwitchReceipt": { '1.9.0': 'identical' },
        "chronicle.api/:#ProfileSwitchRequest": { '1.9.0': 'identical' },
        "chronicle.api/:#RawFile": { '1.9.0': 'identical' },
        "chronicle.api/:#RawFileInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#RawManifest": { '1.9.0': 'identical' },
        "chronicle.api/:#RawResult": { '1.9.0': 'identical' },
        "chronicle.api/:#ReindexStatusResult": { '1.9.0': 'identical' },
        "chronicle.api/:#RelatedResult": { '1.9.0': 'identical' },
        "chronicle.api/:#Result": { '1.9.0': 'identical' },
        "chronicle.api/:#RetryFailedCounts": { '1.9.0': 'identical' },
        "chronicle.api/:#RetryFailedPlan": { '1.9.0': 'identical' },
        "chronicle.api/:#RetryFailedResult": { '1.9.0': 'identical' },
        "chronicle.api/:#Scope": { '1.9.0': 'identical' },
        "chronicle.api/:#SearchCountScope": { '1.9.0': 'identical' },
        "chronicle.api/:#SearchFilter": { '1.9.0': 'identical' },
        "chronicle.api/:#SearchHit": { '1.9.0': 'identical' },
        "chronicle.api/:#SearchMode": { '1.9.0': 'identical' },
        "chronicle.api/:#SearchQuery": { '1.9.0': 'identical' },
        "chronicle.api/:#SearchResult": { '1.9.0': 'identical' },
        "chronicle.api/:#SearchScope": { '1.9.0': 'identical' },
        "chronicle.api/:#ServerEnvelope": { '1.9.0': 'identical' },
        "chronicle.api/:#SessionInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#SessionMessageSearchResult": { '1.9.0': 'identical' },
        "chronicle.api/:#SessionResult": { '1.9.0': 'identical' },
        "chronicle.api/:#SortDirection": { '1.9.0': 'identical' },
        "chronicle.api/:#SourceFormat": { '1.9.0': 'identical' },
        "chronicle.api/:#SourceIdentity": { '1.9.0': 'identical' },
        "chronicle.api/:#Span": { '1.9.0': 'identical' },
        "chronicle.api/:#StatusResult": { '1.9.0': 'identical' },
        "chronicle.api/:#TokenInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#TokenRateWindow": { '1.9.0': 'identical' },
        "chronicle.api/:#TokenResult": { '1.9.0': 'identical' },
        "chronicle.api/:#TokenSource": { '1.9.0': 'identical' },
        "chronicle.api/:#TokensResult": { '1.9.0': 'identical' },
        "chronicle.api/:#UploadBase": { '1.9.0': 'identical' },
        "chronicle.api/:#UploadLimits": { '1.9.0': 'identical' },
        "chronicle.api/:#UploadOpen": { '1.9.0': 'identical' },
        "chronicle.api/:#UploadPart": { '1.9.0': 'identical' },
        "chronicle.api/:#UploadPhase": { '1.9.0': 'identical' },
        "chronicle.api/:#UploadState": { '1.9.0': 'identical' },
        "chronicle.api/:#UserInfo": { '1.9.0': 'identical' },
        "chronicle.api/:#VersionInfo": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#AwaitingLargeLane": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#AwaitingLargePermit": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#AwaitingReclaim": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#BlockedByOlderRevision": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#Held": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#IndexingOff": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#LeaseExhaustedPending": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#LeaseExpiredAwaitingReclaim": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#ProfileNotRun": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#Queued": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ActivityJobWaiting]#RunningWithoutLease": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityCollectors": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ExpressionHintTarget]#ActivityJobs": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#ExpressionHintTarget]#Archive": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#McpTestItem]#Response": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#McpTestItem]#ToolCall": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#McpTestItem]#ToolResult": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#AcceptInvite": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Activity": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderJobs": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderSummary": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ActivityJobs": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ApplyMassRetry": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ApplyOwnerReindex": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ApplyRetryFailed": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Archive": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ArchiveSearch": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#CancelMcpTest": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#CollectionStatus": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#CreateGroup": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#DeleteGroup": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ExpressionHints": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Facets": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#GetChunks": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#GetMessages": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#GetPassageSpans": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#GetPassages": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#GetRaw": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#GetReindexStatus": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#GetSession": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Hello": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#IngestStatus": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Invite": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#LeaveGroup": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ListGroups": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ListTokens": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#LocateMessage": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Logout": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#McpTestTools": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#MintToken": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ModelUsage": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Ping": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Pong": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#PreviewMassRetry": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#PreviewOwnerReindex": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#PreviewRetryFailed": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Purge": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ReadMcpTest": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ReadMessageContext": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Receipt": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Related": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#RemoveMember": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#RetryJob": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#RevokeToken": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ScopedFacets": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#ScopedSearch": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Search": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#SearchSessionMessages": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#StartMcpTest": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Operation]#Whoami": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Activity": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderJobs": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderSummary": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#ActivityJobs": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Archive": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#ArchiveSearch": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Chunks": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#CollectionStatus": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Error": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#ExpressionHints": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Facets": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Groups": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Hello": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#HelloWithArchiveReader": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#LocatedMessage": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#MassRetried": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#MassRetryPreview": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#McpTestRun": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#McpTestTools": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#MessageContext": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Messages": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#ModelUsage": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Mutation": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#OwnerReindexPreview": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#OwnerReindexed": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#PassageSpans": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Passages": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Ping": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Pong": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Raw": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#ReindexStatus": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Related": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#RetryFailed": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#RetryFailedPreview": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Search": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Session": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#SessionMessageSearch": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Status": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Token": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Tokens": { '1.9.0': 'identical' },
        "chronicle.api/[chronicle.api/:#Result]#Whoami": { '1.9.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainChronicleApiV1_9_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainChronicleApiV1_9_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainChronicleApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('chronicle.api', '1.9.0'),
            () => new DomainChronicleApiV1_9_0JsonCodecs(),
            () => new DomainChronicleApiV1_9_0UebaCodecs(),
            () => new DomainChronicleApiV1_9_0Conversions(),
            () => new DomainChronicleApiV1_9_0Meta(),
        );
    }
}