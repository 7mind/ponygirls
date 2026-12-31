

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { Acceptance, Acceptance_JsonCodec, Acceptance_UEBACodec } from './Acceptance.js';
import { AcceptanceInput, AcceptanceInput_JsonCodec, AcceptanceInput_UEBACodec } from './AcceptanceInput.js';
import { Ack, Ack_JsonCodec, Ack_UEBACodec } from './Ack.js';
import { Actor, Actor_JsonCodec, Actor_UEBACodec } from './Actor.js';
import { ActorKind, ActorKind_JsonCodec, ActorKind_UEBACodec } from './ActorKind.js';
import { ActorRecord, ActorRecord_JsonCodec, ActorRecord_UEBACodec } from './ActorRecord.js';
import { AdoptionOrigin, AdoptionOrigin_JsonCodec, AdoptionOrigin_UEBACodec } from './AdoptionOrigin.js';
import { AliasRef, AliasRef_JsonCodec, AliasRef_UEBACodec } from './AliasRef.js';
import { Applicability, Applicability_JsonCodec, Applicability_UEBACodec } from './Applicability.js';
import { ApplicabilityContext, ApplicabilityContext_JsonCodec, ApplicabilityContext_UEBACodec } from './ApplicabilityContext.js';
import { ApplicabilityContextInput, ApplicabilityContextInput_JsonCodec, ApplicabilityContextInput_UEBACodec } from './ApplicabilityContextInput.js';
import { ApplicabilityInput, ApplicabilityInput_JsonCodec, ApplicabilityInput_UEBACodec } from './ApplicabilityInput.js';
import { ApplyRequest, ApplyRequest_JsonCodec, ApplyRequest_UEBACodec } from './ApplyRequest.js';
import { ApplyResult, ApplyResult_JsonCodec, ApplyResult_UEBACodec } from './ApplyResult.js';
import { Assessment, Assessment_JsonCodec, Assessment_UEBACodec } from './Assessment.js';
import { AssessmentUseDisposition, AssessmentUseDisposition_JsonCodec, AssessmentUseDisposition_UEBACodec } from './AssessmentUseDisposition.js';
import { Binding, Binding_JsonCodec, Binding_UEBACodec } from './Binding.js';
import { BindingSelection, BindingSelection_JsonCodec, BindingSelection_UEBACodec } from './BindingSelection.js';
import { Capability, Capability_JsonCodec, Capability_UEBACodec } from './Capability.js';
import { Capsule, Capsule_JsonCodec, Capsule_UEBACodec } from './Capsule.js';
import { CapsuleChange, CapsuleChange_JsonCodec, CapsuleChange_UEBACodec } from './CapsuleChange.js';
import { CapsuleCut, CapsuleCut_JsonCodec, CapsuleCut_UEBACodec } from './CapsuleCut.js';
import { CapsuleLimits, CapsuleLimits_JsonCodec, CapsuleLimits_UEBACodec } from './CapsuleLimits.js';
import { CapsuleManifest, CapsuleManifest_JsonCodec, CapsuleManifest_UEBACodec } from './CapsuleManifest.js';
import { CapsuleManifestEntry, CapsuleManifestEntry_JsonCodec, CapsuleManifestEntry_UEBACodec } from './CapsuleManifestEntry.js';
import { CapsulePartition, CapsulePartition_JsonCodec, CapsulePartition_UEBACodec } from './CapsulePartition.js';
import { CapsulePayload, CapsulePayload_JsonCodec, CapsulePayload_UEBACodec } from './CapsulePayload.js';
import { CapsulePolicyIdentity, CapsulePolicyIdentity_JsonCodec, CapsulePolicyIdentity_UEBACodec } from './CapsulePolicyIdentity.js';
import { CapsuleQualification, CapsuleQualification_JsonCodec, CapsuleQualification_UEBACodec } from './CapsuleQualification.js';
import { CapsuleQualificationCode, CapsuleQualificationCode_JsonCodec, CapsuleQualificationCode_UEBACodec } from './CapsuleQualificationCode.js';
import { CapsuleRequest, CapsuleRequest_JsonCodec, CapsuleRequest_UEBACodec } from './CapsuleRequest.js';
import { CapsuleRole, CapsuleRole_JsonCodec, CapsuleRole_UEBACodec } from './CapsuleRole.js';
import { CaptureContext, CaptureContext_JsonCodec, CaptureContext_UEBACodec } from './CaptureContext.js';
import { CaptureMetadata, CaptureMetadata_JsonCodec, CaptureMetadata_UEBACodec } from './CaptureMetadata.js';
import { CapturedEvent, CapturedEvent_JsonCodec, CapturedEvent_UEBACodec } from './CapturedEvent.js';
import { ConflictState, ConflictState_JsonCodec, ConflictState_UEBACodec } from './ConflictState.js';
import { Consumption, Consumption_JsonCodec, Consumption_UEBACodec } from './Consumption.js';
import { Content, Content_JsonCodec, Content_UEBACodec } from './Content.js';
import { ContentInput, ContentInput_JsonCodec, ContentInput_UEBACodec } from './ContentInput.js';
import { ContextRecord, ContextRecord_JsonCodec, ContextRecord_UEBACodec } from './ContextRecord.js';
import { ContextRecordInput, ContextRecordInput_JsonCodec, ContextRecordInput_UEBACodec } from './ContextRecordInput.js';
import { CoordinatorFence, CoordinatorFence_JsonCodec, CoordinatorFence_UEBACodec } from './CoordinatorFence.js';
import { CoordinatorLease, CoordinatorLease_JsonCodec, CoordinatorLease_UEBACodec } from './CoordinatorLease.js';
import { Correction, Correction_JsonCodec, Correction_UEBACodec } from './Correction.js';
import { CurationAdmissionLimits, CurationAdmissionLimits_JsonCodec, CurationAdmissionLimits_UEBACodec } from './CurationAdmissionLimits.js';
import { CurationAttempt, CurationAttempt_JsonCodec, CurationAttempt_UEBACodec } from './CurationAttempt.js';
import { CurationAttemptState, CurationAttemptState_JsonCodec, CurationAttemptState_UEBACodec } from './CurationAttemptState.js';
import { CurationAttemptSummary, CurationAttemptSummary_JsonCodec, CurationAttemptSummary_UEBACodec } from './CurationAttemptSummary.js';
import { CurationAuditPayload, CurationAuditPayload_JsonCodec, CurationAuditPayload_UEBACodec } from './CurationAuditPayload.js';
import { CurationAuditRecord, CurationAuditRecord_JsonCodec, CurationAuditRecord_UEBACodec } from './CurationAuditRecord.js';
import { CurationAuditStage, CurationAuditStage_JsonCodec, CurationAuditStage_UEBACodec } from './CurationAuditStage.js';
import { CurationCandidate, CurationCandidate_JsonCodec, CurationCandidate_UEBACodec } from './CurationCandidate.js';
import { CurationClaim, CurationClaim_JsonCodec, CurationClaim_UEBACodec } from './CurationClaim.js';
import { CurationInputManifest, CurationInputManifest_JsonCodec, CurationInputManifest_UEBACodec } from './CurationInputManifest.js';
import { CurationProposal, CurationProposal_JsonCodec, CurationProposal_UEBACodec } from './CurationProposal.js';
import { CurationPublicationInput, CurationPublicationInput_JsonCodec, CurationPublicationInput_UEBACodec } from './CurationPublicationInput.js';
import { CurationPublicationReceipt, CurationPublicationReceipt_JsonCodec, CurationPublicationReceipt_UEBACodec } from './CurationPublicationReceipt.js';
import { CurationRecordPin, CurationRecordPin_JsonCodec, CurationRecordPin_UEBACodec } from './CurationRecordPin.js';
import { CurationSourcePin, CurationSourcePin_JsonCodec, CurationSourcePin_UEBACodec } from './CurationSourcePin.js';
import { CurationState, CurationState_JsonCodec, CurationState_UEBACodec } from './CurationState.js';
import { CurationStatus, CurationStatus_JsonCodec, CurationStatus_UEBACodec } from './CurationStatus.js';
import { Definition, Definition_JsonCodec, Definition_UEBACodec } from './Definition.js';
import { DefinitionKind, DefinitionKind_JsonCodec, DefinitionKind_UEBACodec } from './DefinitionKind.js';
import { DeliveryBoundary, DeliveryBoundary_JsonCodec, DeliveryBoundary_UEBACodec } from './DeliveryBoundary.js';
import { DeliveryCutComparison, DeliveryCutComparison_JsonCodec, DeliveryCutComparison_UEBACodec } from './DeliveryCutComparison.js';
import { DeliveryReceipt, DeliveryReceipt_JsonCodec, DeliveryReceipt_UEBACodec } from './DeliveryReceipt.js';
import { DeliveryRequest, DeliveryRequest_JsonCodec, DeliveryRequest_UEBACodec } from './DeliveryRequest.js';
import { Escalation, Escalation_JsonCodec, Escalation_UEBACodec } from './Escalation.js';
import { EventOrigin, EventOrigin_JsonCodec, EventOrigin_UEBACodec } from './EventOrigin.js';
import { Execution, Execution_JsonCodec, Execution_UEBACodec } from './Execution.js';
import { Failure, Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { FindRequest, FindRequest_JsonCodec, FindRequest_UEBACodec } from './FindRequest.js';
import { FindResult, FindResult_JsonCodec, FindResult_UEBACodec } from './FindResult.js';
import { Force, Force_JsonCodec, Force_UEBACodec } from './Force.js';
import { Gate, Gate_JsonCodec, Gate_UEBACodec } from './Gate.js';
import { GateBasis, GateBasis_JsonCodec, GateBasis_UEBACodec } from './GateBasis.js';
import { GraphRecord, GraphRecord_JsonCodec, GraphRecord_UEBACodec } from './GraphRecord.js';
import { GraphSnapshot, GraphSnapshot_JsonCodec, GraphSnapshot_UEBACodec } from './GraphSnapshot.js';
import { Grouping, Grouping_JsonCodec, Grouping_UEBACodec } from './Grouping.js';
import { Identity, Identity_JsonCodec, Identity_UEBACodec } from './Identity.js';
import { IngestRequest, IngestRequest_JsonCodec, IngestRequest_UEBACodec } from './IngestRequest.js';
import { IngestResult, IngestResult_JsonCodec, IngestResult_UEBACodec } from './IngestResult.js';
import { InheritanceAnchor, InheritanceAnchor_JsonCodec, InheritanceAnchor_UEBACodec } from './InheritanceAnchor.js';
import { InheritanceKind, InheritanceKind_JsonCodec, InheritanceKind_UEBACodec } from './InheritanceKind.js';
import { InputKind, InputKind_JsonCodec, InputKind_UEBACodec } from './InputKind.js';
import { InputReceipt, InputReceipt_JsonCodec, InputReceipt_UEBACodec } from './InputReceipt.js';
import { Judgment, Judgment_JsonCodec, Judgment_UEBACodec } from './Judgment.js';
import { JudgmentKind, JudgmentKind_JsonCodec, JudgmentKind_UEBACodec } from './JudgmentKind.js';
import { JudgmentRequest, JudgmentRequest_JsonCodec, JudgmentRequest_UEBACodec } from './JudgmentRequest.js';
import { JudgmentsResult, JudgmentsResult_JsonCodec, JudgmentsResult_UEBACodec } from './JudgmentsResult.js';
import { LineageStatus, LineageStatus_JsonCodec, LineageStatus_UEBACodec } from './LineageStatus.js';
import { LoginRequest, LoginRequest_JsonCodec, LoginRequest_UEBACodec } from './LoginRequest.js';
import { LoginResult, LoginResult_JsonCodec, LoginResult_UEBACodec } from './LoginResult.js';
import { Modality, Modality_JsonCodec, Modality_UEBACodec } from './Modality.js';
import { Observation, Observation_JsonCodec, Observation_UEBACodec } from './Observation.js';
import { Operation, Operation_JsonCodec, Operation_UEBACodec } from './Operation.js';
import { OriginContext, OriginContext_JsonCodec, OriginContext_UEBACodec } from './OriginContext.js';
import { OriginContextInput, OriginContextInput_JsonCodec, OriginContextInput_UEBACodec } from './OriginContextInput.js';
import { Phase, Phase_JsonCodec, Phase_UEBACodec } from './Phase.js';
import { Polarity, Polarity_JsonCodec, Polarity_UEBACodec } from './Polarity.js';
import { PresentRequest, PresentRequest_JsonCodec, PresentRequest_UEBACodec } from './PresentRequest.js';
import { Presentation, Presentation_JsonCodec, Presentation_UEBACodec } from './Presentation.js';
import { PresentationManifest, PresentationManifest_JsonCodec, PresentationManifest_UEBACodec } from './PresentationManifest.js';
import { PresentationPayload, PresentationPayload_JsonCodec, PresentationPayload_UEBACodec } from './PresentationPayload.js';
import { PresentationPublication, PresentationPublication_JsonCodec, PresentationPublication_UEBACodec } from './PresentationPublication.js';
import { PresentedSelection, PresentedSelection_JsonCodec, PresentedSelection_UEBACodec } from './PresentedSelection.js';
import { PresentedSelectionInput, PresentedSelectionInput_JsonCodec, PresentedSelectionInput_UEBACodec } from './PresentedSelectionInput.js';
import { ProjectionAckInput, ProjectionAckInput_JsonCodec, ProjectionAckInput_UEBACodec } from './ProjectionAckInput.js';
import { ProjectionAckReceipt, ProjectionAckReceipt_JsonCodec, ProjectionAckReceipt_UEBACodec } from './ProjectionAckReceipt.js';
import { ProjectionCheckpoint, ProjectionCheckpoint_JsonCodec, ProjectionCheckpoint_UEBACodec } from './ProjectionCheckpoint.js';
import { ProjectionCheckpointWitness, ProjectionCheckpointWitness_JsonCodec, ProjectionCheckpointWitness_UEBACodec } from './ProjectionCheckpointWitness.js';
import { ProjectionDisposition, ProjectionDisposition_JsonCodec, ProjectionDisposition_UEBACodec } from './ProjectionDisposition.js';
import { ProjectionInstance, ProjectionInstance_JsonCodec, ProjectionInstance_UEBACodec } from './ProjectionInstance.js';
import { ProjectionIssuedBatch, ProjectionIssuedBatch_JsonCodec, ProjectionIssuedBatch_UEBACodec } from './ProjectionIssuedBatch.js';
import { ProjectionProgress, ProjectionProgress_JsonCodec, ProjectionProgress_UEBACodec } from './ProjectionProgress.js';
import { ProjectionSession, ProjectionSession_JsonCodec, ProjectionSession_UEBACodec } from './ProjectionSession.js';
import { ProjectionStoreIdentity, ProjectionStoreIdentity_JsonCodec, ProjectionStoreIdentity_UEBACodec } from './ProjectionStoreIdentity.js';
import { ProjectionTarget, ProjectionTarget_JsonCodec, ProjectionTarget_UEBACodec } from './ProjectionTarget.js';
import { ProjectionTargetOrigin, ProjectionTargetOrigin_JsonCodec, ProjectionTargetOrigin_UEBACodec } from './ProjectionTargetOrigin.js';
import { Provenance, Provenance_JsonCodec, Provenance_UEBACodec } from './Provenance.js';
import { QueryLimitsResult, QueryLimitsResult_JsonCodec, QueryLimitsResult_UEBACodec } from './QueryLimitsResult.js';
import { ReadRequest, ReadRequest_JsonCodec, ReadRequest_UEBACodec } from './ReadRequest.js';
import { ReadResult, ReadResult_JsonCodec, ReadResult_UEBACodec } from './ReadResult.js';
import { ReadView, ReadView_JsonCodec, ReadView_UEBACodec } from './ReadView.js';
import { Ref, Ref_JsonCodec, Ref_UEBACodec } from './Ref.js';
import { Relation, Relation_JsonCodec, Relation_UEBACodec } from './Relation.js';
import { RelationDetail, RelationDetail_JsonCodec, RelationDetail_UEBACodec } from './RelationDetail.js';
import { RelationDetailInput, RelationDetailInput_JsonCodec, RelationDetailInput_UEBACodec } from './RelationDetailInput.js';
import { RelationKind, RelationKind_JsonCodec, RelationKind_UEBACodec } from './RelationKind.js';
import { ReportedBoundaryDigest, ReportedBoundaryDigest_JsonCodec, ReportedBoundaryDigest_UEBACodec } from './ReportedBoundaryDigest.js';
import { ReportedInheritance, ReportedInheritance_JsonCodec, ReportedInheritance_UEBACodec } from './ReportedInheritance.js';
import { RequestTrace, RequestTrace_JsonCodec, RequestTrace_UEBACodec } from './RequestTrace.js';
import { RequestTransport, RequestTransport_JsonCodec, RequestTransport_UEBACodec } from './RequestTransport.js';
import { Resolution, Resolution_JsonCodec, Resolution_UEBACodec } from './Resolution.js';
import { ReviewAction, ReviewAction_JsonCodec, ReviewAction_UEBACodec } from './ReviewAction.js';
import { ReviewResponseLink, ReviewResponseLink_JsonCodec, ReviewResponseLink_UEBACodec } from './ReviewResponseLink.js';
import { ScopeRequest, ScopeRequest_JsonCodec, ScopeRequest_UEBACodec } from './ScopeRequest.js';
import { ScopeSummary, ScopeSummary_JsonCodec, ScopeSummary_UEBACodec } from './ScopeSummary.js';
import { ScopesResult, ScopesResult_JsonCodec, ScopesResult_UEBACodec } from './ScopesResult.js';
import { SearchHit, SearchHit_JsonCodec, SearchHit_UEBACodec } from './SearchHit.js';
import { SourceDescriptor, SourceDescriptor_JsonCodec, SourceDescriptor_UEBACodec } from './SourceDescriptor.js';
import { SourceRepresentation, SourceRepresentation_JsonCodec, SourceRepresentation_UEBACodec } from './SourceRepresentation.js';
import { SourceRequest, SourceRequest_JsonCodec, SourceRequest_UEBACodec } from './SourceRequest.js';
import { SourceResult, SourceResult_JsonCodec, SourceResult_UEBACodec } from './SourceResult.js';
import { Standing, Standing_JsonCodec, Standing_UEBACodec } from './Standing.js';
import { StateEvent, StateEvent_JsonCodec, StateEvent_UEBACodec } from './StateEvent.js';
import { Target, Target_JsonCodec, Target_UEBACodec } from './Target.js';
import { VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec } from './VersionInfo.js';

class DomainOntologyApiV0_1_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Acceptance_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Acceptance_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AcceptanceInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AcceptanceInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Ack_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Ack_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Actor_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Actor_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActorKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActorKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ActorRecord_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ActorRecord_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AdoptionOrigin_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AdoptionOrigin_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AliasRef_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AliasRef_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Applicability_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Applicability_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ApplicabilityContext_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ApplicabilityContext_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ApplicabilityContextInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ApplicabilityContextInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ApplicabilityInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ApplicabilityInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ApplyRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ApplyRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ApplyResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ApplyResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Assessment_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Assessment_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AssessmentUseDisposition_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AssessmentUseDisposition_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Binding_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Binding_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(BindingSelection_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => BindingSelection_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Capability_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Capability_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Capsule_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Capsule_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleChange_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleChange_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleCut_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleCut_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleLimits_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleLimits_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleManifest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleManifest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleManifestEntry_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleManifestEntry_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsulePartition_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsulePartition_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsulePayload_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsulePayload_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsulePolicyIdentity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsulePolicyIdentity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleQualification_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleQualification_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleQualificationCode_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleQualificationCode_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapsuleRole_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapsuleRole_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CaptureContext_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CaptureContext_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CaptureMetadata_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CaptureMetadata_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CapturedEvent_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CapturedEvent_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ConflictState_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ConflictState_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Consumption_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Consumption_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Content_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Content_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ContentInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ContentInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ContextRecord_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ContextRecord_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ContextRecordInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ContextRecordInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CoordinatorFence_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CoordinatorFence_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CoordinatorLease_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CoordinatorLease_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Correction_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Correction_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationAdmissionLimits_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationAdmissionLimits_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationAttempt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationAttempt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationAttemptState_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationAttemptState_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationAttemptSummary_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationAttemptSummary_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationAuditPayload_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationAuditPayload_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationAuditRecord_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationAuditRecord_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationAuditStage_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationAuditStage_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationCandidate_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationCandidate_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationClaim_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationClaim_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationInputManifest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationInputManifest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationProposal_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationProposal_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationPublicationInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationPublicationInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationPublicationReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationPublicationReceipt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationRecordPin_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationRecordPin_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationSourcePin_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationSourcePin_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationState_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationState_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CurationStatus_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CurationStatus_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Definition_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Definition_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DefinitionKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DefinitionKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DeliveryBoundary_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DeliveryBoundary_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DeliveryCutComparison_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DeliveryCutComparison_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DeliveryReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DeliveryReceipt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DeliveryRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DeliveryRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Escalation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Escalation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(EventOrigin_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => EventOrigin_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Execution_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Execution_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Failure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Force_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Force_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Gate_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Gate_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(GateBasis_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => GateBasis_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(GraphRecord_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => GraphRecord_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(GraphSnapshot_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => GraphSnapshot_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Grouping_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Grouping_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Identity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Identity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IngestRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IngestRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(IngestResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => IngestResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InheritanceAnchor_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InheritanceAnchor_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InheritanceKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InheritanceKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InputKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InputKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(InputReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => InputReceipt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Judgment_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Judgment_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JudgmentKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JudgmentKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JudgmentRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JudgmentRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(JudgmentsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => JudgmentsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LineageStatus_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LineageStatus_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LoginRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LoginRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LoginResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LoginResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Modality_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Modality_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Observation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Observation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Operation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Operation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(OriginContext_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => OriginContext_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(OriginContextInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => OriginContextInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Phase_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Phase_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Polarity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Polarity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PresentRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PresentRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Presentation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Presentation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PresentationManifest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PresentationManifest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PresentationPayload_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PresentationPayload_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PresentationPublication_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PresentationPublication_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PresentedSelection_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PresentedSelection_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PresentedSelectionInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PresentedSelectionInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionAckInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionAckInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionAckReceipt_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionAckReceipt_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionCheckpoint_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionCheckpoint_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionCheckpointWitness_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionCheckpointWitness_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionDisposition_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionDisposition_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionInstance_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionInstance_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionIssuedBatch_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionIssuedBatch_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionProgress_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionProgress_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionSession_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionSession_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionStoreIdentity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionStoreIdentity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionTarget_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionTarget_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ProjectionTargetOrigin_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ProjectionTargetOrigin_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Provenance_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Provenance_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(QueryLimitsResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => QueryLimitsResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReadRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReadRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReadResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReadResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReadView_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReadView_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Ref_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Ref_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Relation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Relation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RelationDetail_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RelationDetail_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RelationDetailInput_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RelationDetailInput_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RelationKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RelationKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReportedBoundaryDigest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReportedBoundaryDigest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReportedInheritance_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReportedInheritance_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RequestTrace_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RequestTrace_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RequestTransport_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RequestTransport_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Resolution_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Resolution_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReviewAction_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReviewAction_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ReviewResponseLink_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ReviewResponseLink_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ScopeRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ScopeRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ScopeSummary_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ScopeSummary_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ScopesResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ScopesResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchHit_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchHit_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SourceDescriptor_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SourceDescriptor_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SourceRepresentation_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SourceRepresentation_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SourceRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SourceRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SourceResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SourceResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Standing_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Standing_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(StateEvent_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => StateEvent_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Target_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Target_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(VersionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => VersionInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainOntologyApiV0_1_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(Acceptance_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Acceptance_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AcceptanceInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AcceptanceInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Ack_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Ack_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Actor_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Actor_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActorKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActorKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ActorRecord_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ActorRecord_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AdoptionOrigin_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AdoptionOrigin_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AliasRef_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AliasRef_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Applicability_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Applicability_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ApplicabilityContext_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ApplicabilityContext_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ApplicabilityContextInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ApplicabilityContextInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ApplicabilityInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ApplicabilityInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ApplyRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ApplyRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ApplyResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ApplyResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Assessment_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Assessment_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AssessmentUseDisposition_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AssessmentUseDisposition_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Binding_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Binding_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(BindingSelection_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => BindingSelection_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Capability_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Capability_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Capsule_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Capsule_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleChange_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleChange_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleCut_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleCut_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleLimits_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleLimits_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleManifest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleManifest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleManifestEntry_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleManifestEntry_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsulePartition_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsulePartition_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsulePayload_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsulePayload_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsulePolicyIdentity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsulePolicyIdentity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleQualification_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleQualification_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleQualificationCode_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleQualificationCode_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapsuleRole_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapsuleRole_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CaptureContext_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CaptureContext_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CaptureMetadata_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CaptureMetadata_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CapturedEvent_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CapturedEvent_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ConflictState_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ConflictState_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Consumption_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Consumption_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Content_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Content_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ContentInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ContentInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ContextRecord_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ContextRecord_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ContextRecordInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ContextRecordInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CoordinatorFence_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CoordinatorFence_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CoordinatorLease_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CoordinatorLease_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Correction_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Correction_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationAdmissionLimits_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationAdmissionLimits_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationAttempt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationAttempt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationAttemptState_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationAttemptState_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationAttemptSummary_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationAttemptSummary_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationAuditPayload_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationAuditPayload_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationAuditRecord_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationAuditRecord_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationAuditStage_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationAuditStage_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationCandidate_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationCandidate_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationClaim_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationClaim_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationInputManifest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationInputManifest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationProposal_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationProposal_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationPublicationInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationPublicationInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationPublicationReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationPublicationReceipt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationRecordPin_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationRecordPin_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationSourcePin_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationSourcePin_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationState_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationState_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CurationStatus_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CurationStatus_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Definition_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Definition_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DefinitionKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DefinitionKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DeliveryBoundary_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DeliveryBoundary_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DeliveryCutComparison_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DeliveryCutComparison_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DeliveryReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DeliveryReceipt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DeliveryRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DeliveryRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Escalation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Escalation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(EventOrigin_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => EventOrigin_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Execution_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Execution_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Failure_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Failure_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Force_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Force_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Gate_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Gate_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(GateBasis_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => GateBasis_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(GraphRecord_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => GraphRecord_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(GraphSnapshot_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => GraphSnapshot_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Grouping_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Grouping_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Identity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Identity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IngestRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IngestRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(IngestResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => IngestResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InheritanceAnchor_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InheritanceAnchor_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InheritanceKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InheritanceKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InputKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InputKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(InputReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => InputReceipt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Judgment_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Judgment_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JudgmentKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JudgmentKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JudgmentRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JudgmentRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(JudgmentsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => JudgmentsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LineageStatus_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LineageStatus_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LoginRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LoginRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LoginResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LoginResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Modality_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Modality_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Observation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Observation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Operation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Operation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(OriginContext_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => OriginContext_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(OriginContextInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => OriginContextInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Phase_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Phase_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Polarity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Polarity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PresentRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PresentRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Presentation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Presentation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PresentationManifest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PresentationManifest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PresentationPayload_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PresentationPayload_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PresentationPublication_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PresentationPublication_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PresentedSelection_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PresentedSelection_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PresentedSelectionInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PresentedSelectionInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionAckInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionAckInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionAckReceipt_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionAckReceipt_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionCheckpoint_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionCheckpoint_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionCheckpointWitness_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionCheckpointWitness_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionDisposition_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionDisposition_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionInstance_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionInstance_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionIssuedBatch_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionIssuedBatch_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionProgress_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionProgress_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionSession_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionSession_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionStoreIdentity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionStoreIdentity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionTarget_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionTarget_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ProjectionTargetOrigin_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ProjectionTargetOrigin_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Provenance_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Provenance_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(QueryLimitsResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => QueryLimitsResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReadRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReadRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReadResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReadResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReadView_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReadView_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Ref_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Ref_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Relation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Relation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RelationDetail_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RelationDetail_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RelationDetailInput_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RelationDetailInput_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RelationKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RelationKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReportedBoundaryDigest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReportedBoundaryDigest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReportedInheritance_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReportedInheritance_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RequestTrace_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RequestTrace_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RequestTransport_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RequestTransport_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Resolution_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Resolution_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReviewAction_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReviewAction_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ReviewResponseLink_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ReviewResponseLink_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ScopeRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ScopeRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ScopeSummary_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ScopeSummary_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ScopesResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ScopesResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchHit_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchHit_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SourceDescriptor_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SourceDescriptor_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SourceRepresentation_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SourceRepresentation_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SourceRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SourceRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SourceResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SourceResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Standing_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Standing_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(StateEvent_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => StateEvent_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Target_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Target_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(VersionInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => VersionInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
    }
}

class DomainOntologyApiV0_1_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '0.1.0'; }
}

class DomainOntologyApiV0_1_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "ontology.api/:#Acceptance": ['0.1.0'],
        "ontology.api/:#AcceptanceInput": ['0.1.0'],
        "ontology.api/:#Ack": ['0.1.0'],
        "ontology.api/:#Actor": ['0.1.0'],
        "ontology.api/:#ActorKind": ['0.1.0'],
        "ontology.api/:#ActorRecord": ['0.1.0'],
        "ontology.api/:#AdoptionOrigin": ['0.1.0'],
        "ontology.api/:#AliasRef": ['0.1.0'],
        "ontology.api/:#Applicability": ['0.1.0'],
        "ontology.api/:#ApplicabilityContext": ['0.1.0'],
        "ontology.api/:#ApplicabilityContextInput": ['0.1.0'],
        "ontology.api/:#ApplicabilityInput": ['0.1.0'],
        "ontology.api/:#ApplyRequest": ['0.1.0'],
        "ontology.api/:#ApplyResult": ['0.1.0'],
        "ontology.api/:#Assessment": ['0.1.0'],
        "ontology.api/:#AssessmentUseDisposition": ['0.1.0'],
        "ontology.api/:#Binding": ['0.1.0'],
        "ontology.api/:#BindingSelection": ['0.1.0'],
        "ontology.api/:#Capability": ['0.1.0'],
        "ontology.api/:#Capsule": ['0.1.0'],
        "ontology.api/:#CapsuleChange": ['0.1.0'],
        "ontology.api/:#CapsuleCut": ['0.1.0'],
        "ontology.api/:#CapsuleLimits": ['0.1.0'],
        "ontology.api/:#CapsuleManifest": ['0.1.0'],
        "ontology.api/:#CapsuleManifestEntry": ['0.1.0'],
        "ontology.api/:#CapsulePartition": ['0.1.0'],
        "ontology.api/:#CapsulePayload": ['0.1.0'],
        "ontology.api/:#CapsulePolicyIdentity": ['0.1.0'],
        "ontology.api/:#CapsuleQualification": ['0.1.0'],
        "ontology.api/:#CapsuleQualificationCode": ['0.1.0'],
        "ontology.api/:#CapsuleRequest": ['0.1.0'],
        "ontology.api/:#CapsuleRole": ['0.1.0'],
        "ontology.api/:#CaptureContext": ['0.1.0'],
        "ontology.api/:#CaptureMetadata": ['0.1.0'],
        "ontology.api/:#CapturedEvent": ['0.1.0'],
        "ontology.api/:#ConflictState": ['0.1.0'],
        "ontology.api/:#Consumption": ['0.1.0'],
        "ontology.api/:#Content": ['0.1.0'],
        "ontology.api/:#ContentInput": ['0.1.0'],
        "ontology.api/:#ContextRecord": ['0.1.0'],
        "ontology.api/:#ContextRecordInput": ['0.1.0'],
        "ontology.api/:#CoordinatorFence": ['0.1.0'],
        "ontology.api/:#CoordinatorLease": ['0.1.0'],
        "ontology.api/:#Correction": ['0.1.0'],
        "ontology.api/:#CurationAdmissionLimits": ['0.1.0'],
        "ontology.api/:#CurationAttempt": ['0.1.0'],
        "ontology.api/:#CurationAttemptState": ['0.1.0'],
        "ontology.api/:#CurationAttemptSummary": ['0.1.0'],
        "ontology.api/:#CurationAuditPayload": ['0.1.0'],
        "ontology.api/:#CurationAuditRecord": ['0.1.0'],
        "ontology.api/:#CurationAuditStage": ['0.1.0'],
        "ontology.api/:#CurationCandidate": ['0.1.0'],
        "ontology.api/:#CurationClaim": ['0.1.0'],
        "ontology.api/:#CurationInputManifest": ['0.1.0'],
        "ontology.api/:#CurationProposal": ['0.1.0'],
        "ontology.api/:#CurationPublicationInput": ['0.1.0'],
        "ontology.api/:#CurationPublicationReceipt": ['0.1.0'],
        "ontology.api/:#CurationRecordPin": ['0.1.0'],
        "ontology.api/:#CurationSourcePin": ['0.1.0'],
        "ontology.api/:#CurationState": ['0.1.0'],
        "ontology.api/:#CurationStatus": ['0.1.0'],
        "ontology.api/:#Definition": ['0.1.0'],
        "ontology.api/:#DefinitionKind": ['0.1.0'],
        "ontology.api/:#DeliveryBoundary": ['0.1.0'],
        "ontology.api/:#DeliveryCutComparison": ['0.1.0'],
        "ontology.api/:#DeliveryReceipt": ['0.1.0'],
        "ontology.api/:#DeliveryRequest": ['0.1.0'],
        "ontology.api/:#Escalation": ['0.1.0'],
        "ontology.api/:#EventOrigin": ['0.1.0'],
        "ontology.api/:#Execution": ['0.1.0'],
        "ontology.api/:#Failure": ['0.1.0'],
        "ontology.api/:#FindRequest": ['0.1.0'],
        "ontology.api/:#FindResult": ['0.1.0'],
        "ontology.api/:#Force": ['0.1.0'],
        "ontology.api/:#Gate": ['0.1.0'],
        "ontology.api/:#GateBasis": ['0.1.0'],
        "ontology.api/:#GraphRecord": ['0.1.0'],
        "ontology.api/:#GraphSnapshot": ['0.1.0'],
        "ontology.api/:#Grouping": ['0.1.0'],
        "ontology.api/:#Identity": ['0.1.0'],
        "ontology.api/:#IngestRequest": ['0.1.0'],
        "ontology.api/:#IngestResult": ['0.1.0'],
        "ontology.api/:#InheritanceAnchor": ['0.1.0'],
        "ontology.api/:#InheritanceKind": ['0.1.0'],
        "ontology.api/:#InputKind": ['0.1.0'],
        "ontology.api/:#InputReceipt": ['0.1.0'],
        "ontology.api/:#Judgment": ['0.1.0'],
        "ontology.api/:#JudgmentKind": ['0.1.0'],
        "ontology.api/:#JudgmentRequest": ['0.1.0'],
        "ontology.api/:#JudgmentsResult": ['0.1.0'],
        "ontology.api/:#LineageStatus": ['0.1.0'],
        "ontology.api/:#LoginRequest": ['0.1.0'],
        "ontology.api/:#LoginResult": ['0.1.0'],
        "ontology.api/:#Modality": ['0.1.0'],
        "ontology.api/:#Observation": ['0.1.0'],
        "ontology.api/:#Operation": ['0.1.0'],
        "ontology.api/:#OriginContext": ['0.1.0'],
        "ontology.api/:#OriginContextInput": ['0.1.0'],
        "ontology.api/:#Phase": ['0.1.0'],
        "ontology.api/:#Polarity": ['0.1.0'],
        "ontology.api/:#PresentRequest": ['0.1.0'],
        "ontology.api/:#Presentation": ['0.1.0'],
        "ontology.api/:#PresentationManifest": ['0.1.0'],
        "ontology.api/:#PresentationPayload": ['0.1.0'],
        "ontology.api/:#PresentationPublication": ['0.1.0'],
        "ontology.api/:#PresentedSelection": ['0.1.0'],
        "ontology.api/:#PresentedSelectionInput": ['0.1.0'],
        "ontology.api/:#ProjectionAckInput": ['0.1.0'],
        "ontology.api/:#ProjectionAckReceipt": ['0.1.0'],
        "ontology.api/:#ProjectionCheckpoint": ['0.1.0'],
        "ontology.api/:#ProjectionCheckpointWitness": ['0.1.0'],
        "ontology.api/:#ProjectionDisposition": ['0.1.0'],
        "ontology.api/:#ProjectionInstance": ['0.1.0'],
        "ontology.api/:#ProjectionIssuedBatch": ['0.1.0'],
        "ontology.api/:#ProjectionProgress": ['0.1.0'],
        "ontology.api/:#ProjectionSession": ['0.1.0'],
        "ontology.api/:#ProjectionStoreIdentity": ['0.1.0'],
        "ontology.api/:#ProjectionTarget": ['0.1.0'],
        "ontology.api/:#ProjectionTargetOrigin": ['0.1.0'],
        "ontology.api/:#Provenance": ['0.1.0'],
        "ontology.api/:#QueryLimitsResult": ['0.1.0'],
        "ontology.api/:#ReadRequest": ['0.1.0'],
        "ontology.api/:#ReadResult": ['0.1.0'],
        "ontology.api/:#ReadView": ['0.1.0'],
        "ontology.api/:#Ref": ['0.1.0'],
        "ontology.api/:#Relation": ['0.1.0'],
        "ontology.api/:#RelationDetail": ['0.1.0'],
        "ontology.api/:#RelationDetailInput": ['0.1.0'],
        "ontology.api/:#RelationKind": ['0.1.0'],
        "ontology.api/:#ReportedBoundaryDigest": ['0.1.0'],
        "ontology.api/:#ReportedInheritance": ['0.1.0'],
        "ontology.api/:#RequestTrace": ['0.1.0'],
        "ontology.api/:#RequestTransport": ['0.1.0'],
        "ontology.api/:#Resolution": ['0.1.0'],
        "ontology.api/:#ReviewAction": ['0.1.0'],
        "ontology.api/:#ReviewResponseLink": ['0.1.0'],
        "ontology.api/:#ScopeRequest": ['0.1.0'],
        "ontology.api/:#ScopeSummary": ['0.1.0'],
        "ontology.api/:#ScopesResult": ['0.1.0'],
        "ontology.api/:#SearchHit": ['0.1.0'],
        "ontology.api/:#SourceDescriptor": ['0.1.0'],
        "ontology.api/:#SourceRepresentation": ['0.1.0'],
        "ontology.api/:#SourceRequest": ['0.1.0'],
        "ontology.api/:#SourceResult": ['0.1.0'],
        "ontology.api/:#Standing": ['0.1.0'],
        "ontology.api/:#StateEvent": ['0.1.0'],
        "ontology.api/:#Target": ['0.1.0'],
        "ontology.api/:#VersionInfo": ['0.1.0'],
        "ontology.api/[ontology.api/:#ApplicabilityContextInput]#Capture": ['0.1.0'],
        "ontology.api/[ontology.api/:#ApplicabilityContextInput]#Subject": ['0.1.0'],
        "ontology.api/[ontology.api/:#ApplicabilityContext]#Capture": ['0.1.0'],
        "ontology.api/[ontology.api/:#ApplicabilityContext]#Subject": ['0.1.0'],
        "ontology.api/[ontology.api/:#ApplicabilityInput]#Declared": ['0.1.0'],
        "ontology.api/[ontology.api/:#ApplicabilityInput]#Unresolved": ['0.1.0'],
        "ontology.api/[ontology.api/:#Applicability]#Captured": ['0.1.0'],
        "ontology.api/[ontology.api/:#Applicability]#Declared": ['0.1.0'],
        "ontology.api/[ontology.api/:#Applicability]#Unresolved": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Conflict": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Constraint": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Decision": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Defect": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Hypothesis": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Outcome": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Question": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Review": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Statement": ['0.1.0'],
        "ontology.api/[ontology.api/:#ContentInput]#Task": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Artifact": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Conflict": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Constraint": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Decision": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Defect": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Hypothesis": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Outcome": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Question": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Review": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Source": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Statement": ['0.1.0'],
        "ontology.api/[ontology.api/:#Content]#Task": ['0.1.0'],
        "ontology.api/[ontology.api/:#GraphRecord]#Contract": ['0.1.0'],
        "ontology.api/[ontology.api/:#GraphRecord]#Edge": ['0.1.0'],
        "ontology.api/[ontology.api/:#GraphRecord]#Input": ['0.1.0'],
        "ontology.api/[ontology.api/:#GraphRecord]#Node": ['0.1.0'],
        "ontology.api/[ontology.api/:#GraphRecord]#Person": ['0.1.0'],
        "ontology.api/[ontology.api/:#GraphRecord]#Progress": ['0.1.0'],
        "ontology.api/[ontology.api/:#GraphRecord]#Selection": ['0.1.0'],
        "ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedEpoch": ['0.1.0'],
        "ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedParent": ['0.1.0'],
        "ontology.api/[ontology.api/:#Observation]#Execution": ['0.1.0'],
        "ontology.api/[ontology.api/:#Observation]#FileAbsent": ['0.1.0'],
        "ontology.api/[ontology.api/:#Observation]#FileVersion": ['0.1.0'],
        "ontology.api/[ontology.api/:#Observation]#None": ['0.1.0'],
        "ontology.api/[ontology.api/:#Operation]#Bind": ['0.1.0'],
        "ontology.api/[ontology.api/:#Operation]#Create": ['0.1.0'],
        "ontology.api/[ontology.api/:#Operation]#Relate": ['0.1.0'],
        "ontology.api/[ontology.api/:#Operation]#Revise": ['0.1.0'],
        "ontology.api/[ontology.api/:#Operation]#ReviseRelation": ['0.1.0'],
        "ontology.api/[ontology.api/:#Operation]#SelectBinding": ['0.1.0'],
        "ontology.api/[ontology.api/:#Operation]#State": ['0.1.0'],
        "ontology.api/[ontology.api/:#OriginContextInput]#ReportedNative": ['0.1.0'],
        "ontology.api/[ontology.api/:#OriginContextInput]#Unknown": ['0.1.0'],
        "ontology.api/[ontology.api/:#OriginContext]#ReportedNative": ['0.1.0'],
        "ontology.api/[ontology.api/:#OriginContext]#ServiceRequest": ['0.1.0'],
        "ontology.api/[ontology.api/:#OriginContext]#Unknown": ['0.1.0'],
        "ontology.api/[ontology.api/:#PresentedSelectionInput]#Alternative": ['0.1.0'],
        "ontology.api/[ontology.api/:#PresentedSelectionInput]#Whole": ['0.1.0'],
        "ontology.api/[ontology.api/:#PresentedSelection]#Alternative": ['0.1.0'],
        "ontology.api/[ontology.api/:#PresentedSelection]#Whole": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetailInput]#Adoption": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetailInput]#AssessmentUse": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetailInput]#Decomposition": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetailInput]#Delegation": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetailInput]#Dependency": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetailInput]#Empty": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetailInput]#PlanRequirement": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetail]#Adoption": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetail]#AssessmentUse": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetail]#Decomposition": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetail]#Delegation": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetail]#Dependency": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetail]#Empty": ['0.1.0'],
        "ontology.api/[ontology.api/:#RelationDetail]#PlanRequirement": ['0.1.0'],
        "ontology.api/[ontology.api/:#ReviewAction]#Adopt": ['0.1.0'],
        "ontology.api/[ontology.api/:#ReviewAction]#Choose": ['0.1.0'],
        "ontology.api/[ontology.api/:#ReviewAction]#Review": ['0.1.0'],
        "ontology.api/[ontology.api/:#SourceDescriptor]#DerivedPresentation": ['0.1.0'],
        "ontology.api/[ontology.api/:#SourceDescriptor]#PrimaryCapture": ['0.1.0'],
        "ontology.api/[ontology.api/:#Target]#Created": ['0.1.0'],
        "ontology.api/[ontology.api/:#Target]#Exact": ['0.1.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "ontology.api/:#Acceptance": { '0.1.0': 'identical' },
        "ontology.api/:#AcceptanceInput": { '0.1.0': 'identical' },
        "ontology.api/:#Ack": { '0.1.0': 'identical' },
        "ontology.api/:#Actor": { '0.1.0': 'identical' },
        "ontology.api/:#ActorKind": { '0.1.0': 'identical' },
        "ontology.api/:#ActorRecord": { '0.1.0': 'identical' },
        "ontology.api/:#AdoptionOrigin": { '0.1.0': 'identical' },
        "ontology.api/:#AliasRef": { '0.1.0': 'identical' },
        "ontology.api/:#Applicability": { '0.1.0': 'identical' },
        "ontology.api/:#ApplicabilityContext": { '0.1.0': 'identical' },
        "ontology.api/:#ApplicabilityContextInput": { '0.1.0': 'identical' },
        "ontology.api/:#ApplicabilityInput": { '0.1.0': 'identical' },
        "ontology.api/:#ApplyRequest": { '0.1.0': 'identical' },
        "ontology.api/:#ApplyResult": { '0.1.0': 'identical' },
        "ontology.api/:#Assessment": { '0.1.0': 'identical' },
        "ontology.api/:#AssessmentUseDisposition": { '0.1.0': 'identical' },
        "ontology.api/:#Binding": { '0.1.0': 'identical' },
        "ontology.api/:#BindingSelection": { '0.1.0': 'identical' },
        "ontology.api/:#Capability": { '0.1.0': 'identical' },
        "ontology.api/:#Capsule": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleChange": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleCut": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleLimits": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleManifest": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleManifestEntry": { '0.1.0': 'identical' },
        "ontology.api/:#CapsulePartition": { '0.1.0': 'identical' },
        "ontology.api/:#CapsulePayload": { '0.1.0': 'identical' },
        "ontology.api/:#CapsulePolicyIdentity": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleQualification": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleQualificationCode": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleRequest": { '0.1.0': 'identical' },
        "ontology.api/:#CapsuleRole": { '0.1.0': 'identical' },
        "ontology.api/:#CaptureContext": { '0.1.0': 'identical' },
        "ontology.api/:#CaptureMetadata": { '0.1.0': 'identical' },
        "ontology.api/:#CapturedEvent": { '0.1.0': 'identical' },
        "ontology.api/:#ConflictState": { '0.1.0': 'identical' },
        "ontology.api/:#Consumption": { '0.1.0': 'identical' },
        "ontology.api/:#Content": { '0.1.0': 'identical' },
        "ontology.api/:#ContentInput": { '0.1.0': 'identical' },
        "ontology.api/:#ContextRecord": { '0.1.0': 'identical' },
        "ontology.api/:#ContextRecordInput": { '0.1.0': 'identical' },
        "ontology.api/:#CoordinatorFence": { '0.1.0': 'identical' },
        "ontology.api/:#CoordinatorLease": { '0.1.0': 'identical' },
        "ontology.api/:#Correction": { '0.1.0': 'identical' },
        "ontology.api/:#CurationAdmissionLimits": { '0.1.0': 'identical' },
        "ontology.api/:#CurationAttempt": { '0.1.0': 'identical' },
        "ontology.api/:#CurationAttemptState": { '0.1.0': 'identical' },
        "ontology.api/:#CurationAttemptSummary": { '0.1.0': 'identical' },
        "ontology.api/:#CurationAuditPayload": { '0.1.0': 'identical' },
        "ontology.api/:#CurationAuditRecord": { '0.1.0': 'identical' },
        "ontology.api/:#CurationAuditStage": { '0.1.0': 'identical' },
        "ontology.api/:#CurationCandidate": { '0.1.0': 'identical' },
        "ontology.api/:#CurationClaim": { '0.1.0': 'identical' },
        "ontology.api/:#CurationInputManifest": { '0.1.0': 'identical' },
        "ontology.api/:#CurationProposal": { '0.1.0': 'identical' },
        "ontology.api/:#CurationPublicationInput": { '0.1.0': 'identical' },
        "ontology.api/:#CurationPublicationReceipt": { '0.1.0': 'identical' },
        "ontology.api/:#CurationRecordPin": { '0.1.0': 'identical' },
        "ontology.api/:#CurationSourcePin": { '0.1.0': 'identical' },
        "ontology.api/:#CurationState": { '0.1.0': 'identical' },
        "ontology.api/:#CurationStatus": { '0.1.0': 'identical' },
        "ontology.api/:#Definition": { '0.1.0': 'identical' },
        "ontology.api/:#DefinitionKind": { '0.1.0': 'identical' },
        "ontology.api/:#DeliveryBoundary": { '0.1.0': 'identical' },
        "ontology.api/:#DeliveryCutComparison": { '0.1.0': 'identical' },
        "ontology.api/:#DeliveryReceipt": { '0.1.0': 'identical' },
        "ontology.api/:#DeliveryRequest": { '0.1.0': 'identical' },
        "ontology.api/:#Escalation": { '0.1.0': 'identical' },
        "ontology.api/:#EventOrigin": { '0.1.0': 'identical' },
        "ontology.api/:#Execution": { '0.1.0': 'identical' },
        "ontology.api/:#Failure": { '0.1.0': 'identical' },
        "ontology.api/:#FindRequest": { '0.1.0': 'identical' },
        "ontology.api/:#FindResult": { '0.1.0': 'identical' },
        "ontology.api/:#Force": { '0.1.0': 'identical' },
        "ontology.api/:#Gate": { '0.1.0': 'identical' },
        "ontology.api/:#GateBasis": { '0.1.0': 'identical' },
        "ontology.api/:#GraphRecord": { '0.1.0': 'identical' },
        "ontology.api/:#GraphSnapshot": { '0.1.0': 'identical' },
        "ontology.api/:#Grouping": { '0.1.0': 'identical' },
        "ontology.api/:#Identity": { '0.1.0': 'identical' },
        "ontology.api/:#IngestRequest": { '0.1.0': 'identical' },
        "ontology.api/:#IngestResult": { '0.1.0': 'identical' },
        "ontology.api/:#InheritanceAnchor": { '0.1.0': 'identical' },
        "ontology.api/:#InheritanceKind": { '0.1.0': 'identical' },
        "ontology.api/:#InputKind": { '0.1.0': 'identical' },
        "ontology.api/:#InputReceipt": { '0.1.0': 'identical' },
        "ontology.api/:#Judgment": { '0.1.0': 'identical' },
        "ontology.api/:#JudgmentKind": { '0.1.0': 'identical' },
        "ontology.api/:#JudgmentRequest": { '0.1.0': 'identical' },
        "ontology.api/:#JudgmentsResult": { '0.1.0': 'identical' },
        "ontology.api/:#LineageStatus": { '0.1.0': 'identical' },
        "ontology.api/:#LoginRequest": { '0.1.0': 'identical' },
        "ontology.api/:#LoginResult": { '0.1.0': 'identical' },
        "ontology.api/:#Modality": { '0.1.0': 'identical' },
        "ontology.api/:#Observation": { '0.1.0': 'identical' },
        "ontology.api/:#Operation": { '0.1.0': 'identical' },
        "ontology.api/:#OriginContext": { '0.1.0': 'identical' },
        "ontology.api/:#OriginContextInput": { '0.1.0': 'identical' },
        "ontology.api/:#Phase": { '0.1.0': 'identical' },
        "ontology.api/:#Polarity": { '0.1.0': 'identical' },
        "ontology.api/:#PresentRequest": { '0.1.0': 'identical' },
        "ontology.api/:#Presentation": { '0.1.0': 'identical' },
        "ontology.api/:#PresentationManifest": { '0.1.0': 'identical' },
        "ontology.api/:#PresentationPayload": { '0.1.0': 'identical' },
        "ontology.api/:#PresentationPublication": { '0.1.0': 'identical' },
        "ontology.api/:#PresentedSelection": { '0.1.0': 'identical' },
        "ontology.api/:#PresentedSelectionInput": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionAckInput": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionAckReceipt": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionCheckpoint": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionCheckpointWitness": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionDisposition": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionInstance": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionIssuedBatch": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionProgress": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionSession": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionStoreIdentity": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionTarget": { '0.1.0': 'identical' },
        "ontology.api/:#ProjectionTargetOrigin": { '0.1.0': 'identical' },
        "ontology.api/:#Provenance": { '0.1.0': 'identical' },
        "ontology.api/:#QueryLimitsResult": { '0.1.0': 'identical' },
        "ontology.api/:#ReadRequest": { '0.1.0': 'identical' },
        "ontology.api/:#ReadResult": { '0.1.0': 'identical' },
        "ontology.api/:#ReadView": { '0.1.0': 'identical' },
        "ontology.api/:#Ref": { '0.1.0': 'identical' },
        "ontology.api/:#Relation": { '0.1.0': 'identical' },
        "ontology.api/:#RelationDetail": { '0.1.0': 'identical' },
        "ontology.api/:#RelationDetailInput": { '0.1.0': 'identical' },
        "ontology.api/:#RelationKind": { '0.1.0': 'identical' },
        "ontology.api/:#ReportedBoundaryDigest": { '0.1.0': 'identical' },
        "ontology.api/:#ReportedInheritance": { '0.1.0': 'identical' },
        "ontology.api/:#RequestTrace": { '0.1.0': 'identical' },
        "ontology.api/:#RequestTransport": { '0.1.0': 'identical' },
        "ontology.api/:#Resolution": { '0.1.0': 'identical' },
        "ontology.api/:#ReviewAction": { '0.1.0': 'identical' },
        "ontology.api/:#ReviewResponseLink": { '0.1.0': 'identical' },
        "ontology.api/:#ScopeRequest": { '0.1.0': 'identical' },
        "ontology.api/:#ScopeSummary": { '0.1.0': 'identical' },
        "ontology.api/:#ScopesResult": { '0.1.0': 'identical' },
        "ontology.api/:#SearchHit": { '0.1.0': 'identical' },
        "ontology.api/:#SourceDescriptor": { '0.1.0': 'identical' },
        "ontology.api/:#SourceRepresentation": { '0.1.0': 'identical' },
        "ontology.api/:#SourceRequest": { '0.1.0': 'identical' },
        "ontology.api/:#SourceResult": { '0.1.0': 'identical' },
        "ontology.api/:#Standing": { '0.1.0': 'identical' },
        "ontology.api/:#StateEvent": { '0.1.0': 'identical' },
        "ontology.api/:#Target": { '0.1.0': 'identical' },
        "ontology.api/:#VersionInfo": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ApplicabilityContextInput]#Capture": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ApplicabilityContextInput]#Subject": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ApplicabilityContext]#Capture": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ApplicabilityContext]#Subject": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ApplicabilityInput]#Declared": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ApplicabilityInput]#Unresolved": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Applicability]#Captured": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Applicability]#Declared": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Applicability]#Unresolved": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Conflict": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Constraint": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Decision": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Defect": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Hypothesis": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Outcome": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Question": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Review": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Statement": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ContentInput]#Task": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Artifact": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Conflict": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Constraint": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Decision": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Defect": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Hypothesis": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Outcome": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Question": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Review": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Source": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Statement": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Content]#Task": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#GraphRecord]#Contract": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#GraphRecord]#Edge": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#GraphRecord]#Input": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#GraphRecord]#Node": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#GraphRecord]#Person": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#GraphRecord]#Progress": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#GraphRecord]#Selection": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedEpoch": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#InheritanceAnchor]#ReportedParent": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Observation]#Execution": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Observation]#FileAbsent": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Observation]#FileVersion": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Observation]#None": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Operation]#Bind": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Operation]#Create": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Operation]#Relate": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Operation]#Revise": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Operation]#ReviseRelation": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Operation]#SelectBinding": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Operation]#State": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#OriginContextInput]#ReportedNative": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#OriginContextInput]#Unknown": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#OriginContext]#ReportedNative": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#OriginContext]#ServiceRequest": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#OriginContext]#Unknown": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#PresentedSelectionInput]#Alternative": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#PresentedSelectionInput]#Whole": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#PresentedSelection]#Alternative": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#PresentedSelection]#Whole": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetailInput]#Adoption": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetailInput]#AssessmentUse": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetailInput]#Decomposition": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetailInput]#Delegation": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetailInput]#Dependency": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetailInput]#Empty": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetailInput]#PlanRequirement": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetail]#Adoption": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetail]#AssessmentUse": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetail]#Decomposition": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetail]#Delegation": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetail]#Dependency": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetail]#Empty": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#RelationDetail]#PlanRequirement": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ReviewAction]#Adopt": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ReviewAction]#Choose": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#ReviewAction]#Review": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#SourceDescriptor]#DerivedPresentation": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#SourceDescriptor]#PrimaryCapture": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Target]#Created": { '0.1.0': 'identical' },
        "ontology.api/[ontology.api/:#Target]#Exact": { '0.1.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainOntologyApiV0_1_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainOntologyApiV0_1_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainOntologyApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('ontology.api', '0.1.0'),
            () => new DomainOntologyApiV0_1_0JsonCodecs(),
            () => new DomainOntologyApiV0_1_0UebaCodecs(),
            () => new DomainOntologyApiV0_1_0Conversions(),
            () => new DomainOntologyApiV0_1_0Meta(),
        );
    }
}