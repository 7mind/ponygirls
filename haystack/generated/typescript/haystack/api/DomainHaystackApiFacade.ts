

import { AbstractBaboonJsonCodecs, AbstractBaboonUebaCodecs, BaboonBinCodec, BaboonJsonCodec, BaboonDomainVersion, BaboonMeta, Lazy } from '../../BaboonSharedRuntime.js';
import type { AbstractBaboonConversions } from '../../BaboonSharedRuntime.js';
import { BaboonCodecsFacade } from '../../BaboonCodecsFacade.js';
import { Ack, Ack_JsonCodec, Ack_UEBACodec } from './Ack.js';
import { AnalyzeResult, AnalyzeResult_JsonCodec, AnalyzeResult_UEBACodec } from './AnalyzeResult.js';
import { CompletionResult, CompletionResult_JsonCodec, CompletionResult_UEBACodec } from './CompletionResult.js';
import { DocumentPayload, DocumentPayload_JsonCodec, DocumentPayload_UEBACodec } from './DocumentPayload.js';
import { Failure, Failure_JsonCodec, Failure_UEBACodec } from './Failure.js';
import { FindDescription, FindDescription_JsonCodec, FindDescription_UEBACodec } from './FindDescription.js';
import { FindEvidence, FindEvidence_JsonCodec, FindEvidence_UEBACodec } from './FindEvidence.js';
import { FindEvidenceKind, FindEvidenceKind_JsonCodec, FindEvidenceKind_UEBACodec } from './FindEvidenceKind.js';
import { FindMark, FindMark_JsonCodec, FindMark_UEBACodec } from './FindMark.js';
import { FindRecord, FindRecord_JsonCodec, FindRecord_UEBACodec } from './FindRecord.js';
import { FindRequest, FindRequest_JsonCodec, FindRequest_UEBACodec } from './FindRequest.js';
import { FindResult, FindResult_JsonCodec, FindResult_UEBACodec } from './FindResult.js';
import { GetRequest, GetRequest_JsonCodec, GetRequest_UEBACodec } from './GetRequest.js';
import { HistoryRequest, HistoryRequest_JsonCodec, HistoryRequest_UEBACodec } from './HistoryRequest.js';
import { HistoryResult, HistoryResult_JsonCodec, HistoryResult_UEBACodec } from './HistoryResult.js';
import { Identity, Identity_JsonCodec, Identity_UEBACodec } from './Identity.js';
import { Item, Item_JsonCodec, Item_UEBACodec } from './Item.js';
import { LiveFrame, LiveFrame_JsonCodec, LiveFrame_UEBACodec } from './LiveFrame.js';
import { LoginRequest, LoginRequest_JsonCodec, LoginRequest_UEBACodec } from './LoginRequest.js';
import { LoginResult, LoginResult_JsonCodec, LoginResult_UEBACodec } from './LoginResult.js';
import { Metadata, Metadata_JsonCodec, Metadata_UEBACodec } from './Metadata.js';
import { PutRequest, PutRequest_JsonCodec, PutRequest_UEBACodec } from './PutRequest.js';
import { PutResult, PutResult_JsonCodec, PutResult_UEBACodec } from './PutResult.js';
import { QueryRequest, QueryRequest_JsonCodec, QueryRequest_UEBACodec } from './QueryRequest.js';
import { RetrievalCapabilities, RetrievalCapabilities_JsonCodec, RetrievalCapabilities_UEBACodec } from './RetrievalCapabilities.js';
import { RetrievalMode, RetrievalMode_JsonCodec, RetrievalMode_UEBACodec } from './RetrievalMode.js';
import { RetrieveRequest, RetrieveRequest_JsonCodec, RetrieveRequest_UEBACodec } from './RetrieveRequest.js';
import { RetrieveResult, RetrieveResult_JsonCodec, RetrieveResult_UEBACodec } from './RetrieveResult.js';
import { RetrievedSource, RetrievedSource_JsonCodec, RetrievedSource_UEBACodec } from './RetrievedSource.js';
import { RevisionInfo, RevisionInfo_JsonCodec, RevisionInfo_UEBACodec } from './RevisionInfo.js';
import { SearchRequest, SearchRequest_JsonCodec, SearchRequest_UEBACodec } from './SearchRequest.js';
import { SearchResult, SearchResult_JsonCodec, SearchResult_UEBACodec } from './SearchResult.js';
import { SearchSort, SearchSort_JsonCodec, SearchSort_UEBACodec } from './SearchSort.js';
import { Span, Span_JsonCodec, Span_UEBACodec } from './Span.js';
import { Summary, Summary_JsonCodec, Summary_UEBACodec } from './Summary.js';
import { ValuesRequest, ValuesRequest_JsonCodec, ValuesRequest_UEBACodec } from './ValuesRequest.js';
import { ValuesResult, ValuesResult_JsonCodec, ValuesResult_UEBACodec } from './ValuesResult.js';
import { VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec } from './VersionInfo.js';

class DomainHaystackApiV1_0_0JsonCodecs extends AbstractBaboonJsonCodecs {
    constructor() {
        super();
        this.register(Ack_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Ack_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(AnalyzeResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => AnalyzeResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(CompletionResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => CompletionResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(DocumentPayload_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => DocumentPayload_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Failure_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Failure_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindDescription_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindDescription_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindEvidence_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindEvidence_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindEvidenceKind_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindEvidenceKind_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindMark_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindMark_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindRecord_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindRecord_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(FindResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => FindResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(GetRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => GetRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(HistoryRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => HistoryRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(HistoryResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => HistoryResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Identity_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Identity_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Item_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Item_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LiveFrame_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LiveFrame_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LoginRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LoginRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(LoginResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => LoginResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Metadata_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Metadata_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PutRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PutRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(PutResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => PutResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(QueryRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => QueryRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetrievalCapabilities_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetrievalCapabilities_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetrievalMode_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetrievalMode_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetrieveRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetrieveRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetrieveResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetrieveResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RetrievedSource_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RetrievedSource_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(RevisionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => RevisionInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(SearchSort_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => SearchSort_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Span_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Span_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(Summary_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => Summary_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ValuesRequest_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ValuesRequest_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(ValuesResult_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => ValuesResult_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
        this.register(VersionInfo_JsonCodec.BaboonTypeIdentifier, new Lazy<BaboonJsonCodec<unknown>>(() => VersionInfo_JsonCodec.instance as unknown as BaboonJsonCodec<unknown>));
    }
}

class DomainHaystackApiV1_0_0UebaCodecs extends AbstractBaboonUebaCodecs {
    constructor() {
        super();
        this.register(Ack_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Ack_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(AnalyzeResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => AnalyzeResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(CompletionResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => CompletionResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(DocumentPayload_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => DocumentPayload_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Failure_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Failure_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindDescription_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindDescription_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindEvidence_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindEvidence_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindEvidenceKind_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindEvidenceKind_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindMark_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindMark_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindRecord_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindRecord_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(FindResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => FindResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(GetRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => GetRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(HistoryRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => HistoryRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(HistoryResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => HistoryResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Identity_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Identity_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Item_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Item_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LiveFrame_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LiveFrame_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LoginRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LoginRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(LoginResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => LoginResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Metadata_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Metadata_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PutRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PutRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(PutResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => PutResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(QueryRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => QueryRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetrievalCapabilities_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetrievalCapabilities_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetrievalMode_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetrievalMode_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetrieveRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetrieveRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetrieveResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetrieveResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RetrievedSource_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RetrievedSource_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(RevisionInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => RevisionInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(SearchSort_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => SearchSort_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Span_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Span_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(Summary_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => Summary_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ValuesRequest_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ValuesRequest_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(ValuesResult_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => ValuesResult_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
        this.register(VersionInfo_UEBACodec.BaboonTypeIdentifier, new Lazy<BaboonBinCodec<unknown>>(() => VersionInfo_UEBACodec.instance as unknown as BaboonBinCodec<unknown>));
    }
}

class DomainHaystackApiV1_0_0Conversions implements AbstractBaboonConversions {
    public versionsFrom(): string[] { return []; }
    public versionTo(): string { return '1.0.0'; }
}

class DomainHaystackApiV1_0_0Meta implements BaboonMeta {
    private static readonly SAME_IN: { readonly [typeId: string]: readonly string[] } = {
        "haystack.api/:#Ack": ['1.0.0'],
        "haystack.api/:#AnalyzeResult": ['1.0.0'],
        "haystack.api/:#CompletionResult": ['1.0.0'],
        "haystack.api/:#DocumentPayload": ['1.0.0'],
        "haystack.api/:#Failure": ['1.0.0'],
        "haystack.api/:#FindDescription": ['1.0.0'],
        "haystack.api/:#FindEvidence": ['1.0.0'],
        "haystack.api/:#FindEvidenceKind": ['1.0.0'],
        "haystack.api/:#FindMark": ['1.0.0'],
        "haystack.api/:#FindRecord": ['1.0.0'],
        "haystack.api/:#FindRequest": ['1.0.0'],
        "haystack.api/:#FindResult": ['1.0.0'],
        "haystack.api/:#GetRequest": ['1.0.0'],
        "haystack.api/:#HistoryRequest": ['1.0.0'],
        "haystack.api/:#HistoryResult": ['1.0.0'],
        "haystack.api/:#Identity": ['1.0.0'],
        "haystack.api/:#Item": ['1.0.0'],
        "haystack.api/:#LiveFrame": ['1.0.0'],
        "haystack.api/:#LoginRequest": ['1.0.0'],
        "haystack.api/:#LoginResult": ['1.0.0'],
        "haystack.api/:#Metadata": ['1.0.0'],
        "haystack.api/:#PutRequest": ['1.0.0'],
        "haystack.api/:#PutResult": ['1.0.0'],
        "haystack.api/:#QueryRequest": ['1.0.0'],
        "haystack.api/:#RetrievalCapabilities": ['1.0.0'],
        "haystack.api/:#RetrievalMode": ['1.0.0'],
        "haystack.api/:#RetrieveRequest": ['1.0.0'],
        "haystack.api/:#RetrieveResult": ['1.0.0'],
        "haystack.api/:#RetrievedSource": ['1.0.0'],
        "haystack.api/:#RevisionInfo": ['1.0.0'],
        "haystack.api/:#SearchRequest": ['1.0.0'],
        "haystack.api/:#SearchResult": ['1.0.0'],
        "haystack.api/:#SearchSort": ['1.0.0'],
        "haystack.api/:#Span": ['1.0.0'],
        "haystack.api/:#Summary": ['1.0.0'],
        "haystack.api/:#ValuesRequest": ['1.0.0'],
        "haystack.api/:#ValuesResult": ['1.0.0'],
        "haystack.api/:#VersionInfo": ['1.0.0'],
    };
    private static readonly FORWARD: { readonly [typeId: string]: { readonly [version: string]: string } } = {
        "haystack.api/:#Ack": { '1.0.0': 'identical' },
        "haystack.api/:#AnalyzeResult": { '1.0.0': 'identical' },
        "haystack.api/:#CompletionResult": { '1.0.0': 'identical' },
        "haystack.api/:#DocumentPayload": { '1.0.0': 'identical' },
        "haystack.api/:#Failure": { '1.0.0': 'identical' },
        "haystack.api/:#FindDescription": { '1.0.0': 'identical' },
        "haystack.api/:#FindEvidence": { '1.0.0': 'identical' },
        "haystack.api/:#FindEvidenceKind": { '1.0.0': 'identical' },
        "haystack.api/:#FindMark": { '1.0.0': 'identical' },
        "haystack.api/:#FindRecord": { '1.0.0': 'identical' },
        "haystack.api/:#FindRequest": { '1.0.0': 'identical' },
        "haystack.api/:#FindResult": { '1.0.0': 'identical' },
        "haystack.api/:#GetRequest": { '1.0.0': 'identical' },
        "haystack.api/:#HistoryRequest": { '1.0.0': 'identical' },
        "haystack.api/:#HistoryResult": { '1.0.0': 'identical' },
        "haystack.api/:#Identity": { '1.0.0': 'identical' },
        "haystack.api/:#Item": { '1.0.0': 'identical' },
        "haystack.api/:#LiveFrame": { '1.0.0': 'identical' },
        "haystack.api/:#LoginRequest": { '1.0.0': 'identical' },
        "haystack.api/:#LoginResult": { '1.0.0': 'identical' },
        "haystack.api/:#Metadata": { '1.0.0': 'identical' },
        "haystack.api/:#PutRequest": { '1.0.0': 'identical' },
        "haystack.api/:#PutResult": { '1.0.0': 'identical' },
        "haystack.api/:#QueryRequest": { '1.0.0': 'identical' },
        "haystack.api/:#RetrievalCapabilities": { '1.0.0': 'identical' },
        "haystack.api/:#RetrievalMode": { '1.0.0': 'identical' },
        "haystack.api/:#RetrieveRequest": { '1.0.0': 'identical' },
        "haystack.api/:#RetrieveResult": { '1.0.0': 'identical' },
        "haystack.api/:#RetrievedSource": { '1.0.0': 'identical' },
        "haystack.api/:#RevisionInfo": { '1.0.0': 'identical' },
        "haystack.api/:#SearchRequest": { '1.0.0': 'identical' },
        "haystack.api/:#SearchResult": { '1.0.0': 'identical' },
        "haystack.api/:#SearchSort": { '1.0.0': 'identical' },
        "haystack.api/:#Span": { '1.0.0': 'identical' },
        "haystack.api/:#Summary": { '1.0.0': 'identical' },
        "haystack.api/:#ValuesRequest": { '1.0.0': 'identical' },
        "haystack.api/:#ValuesResult": { '1.0.0': 'identical' },
        "haystack.api/:#VersionInfo": { '1.0.0': 'identical' },
    };
    public sameInVersions(typeId: string): string[] { return [...(DomainHaystackApiV1_0_0Meta.SAME_IN[typeId] ?? [])]; }
    public forwardReadableVersions(typeId: string): { readonly [version: string]: string } { return DomainHaystackApiV1_0_0Meta.FORWARD[typeId] ?? {}; }
}

export class DomainHaystackApiFacade extends BaboonCodecsFacade {
    constructor() {
        super();
        this.register(
            new BaboonDomainVersion('haystack.api', '1.0.0'),
            () => new DomainHaystackApiV1_0_0JsonCodecs(),
            () => new DomainHaystackApiV1_0_0UebaCodecs(),
            () => new DomainHaystackApiV1_0_0Conversions(),
            () => new DomainHaystackApiV1_0_0Meta(),
        );
    }
}