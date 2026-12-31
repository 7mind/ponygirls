import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityClaimOrderJobsResult, ActivityClaimOrderJobsResult_JsonCodec, ActivityClaimOrderJobsResult_UEBACodec} from './ActivityClaimOrderJobsResult.js'
import {ActivityClaimOrderSummaryResult, ActivityClaimOrderSummaryResult_JsonCodec, ActivityClaimOrderSummaryResult_UEBACodec} from './ActivityClaimOrderSummaryResult.js'
import {ActivityJobsResult, ActivityJobsResult_JsonCodec, ActivityJobsResult_UEBACodec} from './ActivityJobsResult.js'
import {ActivityResult, ActivityResult_JsonCodec, ActivityResult_UEBACodec} from './ActivityResult.js'
import {ArchiveResult, ArchiveResult_JsonCodec, ArchiveResult_UEBACodec} from './ArchiveResult.js'
import {ArchiveSearchResult, ArchiveSearchResult_JsonCodec, ArchiveSearchResult_UEBACodec} from './ArchiveSearchResult.js'
import {ChunksResult, ChunksResult_JsonCodec, ChunksResult_UEBACodec} from './ChunksResult.js'
import {CollectorStatusResult, CollectorStatusResult_JsonCodec, CollectorStatusResult_UEBACodec} from './CollectorStatusResult.js'
import {ExpressionHintsResult, ExpressionHintsResult_JsonCodec, ExpressionHintsResult_UEBACodec} from './ExpressionHintsResult.js'
import {FacetsResult, FacetsResult_JsonCodec, FacetsResult_UEBACodec} from './FacetsResult.js'
import {Failure, Failure_JsonCodec, Failure_UEBACodec} from './Failure.js'
import {GroupsResult, GroupsResult_JsonCodec, GroupsResult_UEBACodec} from './GroupsResult.js'
import {MassRetryPlan, MassRetryPlan_JsonCodec, MassRetryPlan_UEBACodec} from './MassRetryPlan.js'
import {MassRetryResult, MassRetryResult_JsonCodec, MassRetryResult_UEBACodec} from './MassRetryResult.js'
import {McpTestCatalog, McpTestCatalog_JsonCodec, McpTestCatalog_UEBACodec} from './McpTestCatalog.js'
import {McpTestSnapshot, McpTestSnapshot_JsonCodec, McpTestSnapshot_UEBACodec} from './McpTestSnapshot.js'
import {MessageContextResult, MessageContextResult_JsonCodec, MessageContextResult_UEBACodec} from './MessageContextResult.js'
import {MessageLocation, MessageLocation_JsonCodec, MessageLocation_UEBACodec} from './MessageLocation.js'
import {MessagesResult, MessagesResult_JsonCodec, MessagesResult_UEBACodec} from './MessagesResult.js'
import {ModelUsageResult, ModelUsageResult_JsonCodec, ModelUsageResult_UEBACodec} from './ModelUsageResult.js'
import {MutationReceipt, MutationReceipt_JsonCodec, MutationReceipt_UEBACodec} from './MutationReceipt.js'
import {OwnerReindexPlan, OwnerReindexPlan_JsonCodec, OwnerReindexPlan_UEBACodec} from './OwnerReindexPlan.js'
import {OwnerReindexResult, OwnerReindexResult_JsonCodec, OwnerReindexResult_UEBACodec} from './OwnerReindexResult.js'
import {PassageSpansResult, PassageSpansResult_JsonCodec, PassageSpansResult_UEBACodec} from './PassageSpansResult.js'
import {PassagesResult, PassagesResult_JsonCodec, PassagesResult_UEBACodec} from './PassagesResult.js'
import {RawResult, RawResult_JsonCodec, RawResult_UEBACodec} from './RawResult.js'
import {ReindexStatusResult, ReindexStatusResult_JsonCodec, ReindexStatusResult_UEBACodec} from './ReindexStatusResult.js'
import {RelatedResult, RelatedResult_JsonCodec, RelatedResult_UEBACodec} from './RelatedResult.js'
import {RetryFailedPlan, RetryFailedPlan_JsonCodec, RetryFailedPlan_UEBACodec} from './RetryFailedPlan.js'
import {RetryFailedResult, RetryFailedResult_JsonCodec, RetryFailedResult_UEBACodec} from './RetryFailedResult.js'
import {SearchResult, SearchResult_JsonCodec, SearchResult_UEBACodec} from './SearchResult.js'
import {SessionMessageSearchResult, SessionMessageSearchResult_JsonCodec, SessionMessageSearchResult_UEBACodec} from './SessionMessageSearchResult.js'
import {SessionResult, SessionResult_JsonCodec, SessionResult_UEBACodec} from './SessionResult.js'
import {StatusResult, StatusResult_JsonCodec, StatusResult_UEBACodec} from './StatusResult.js'
import {TokenResult, TokenResult_JsonCodec, TokenResult_UEBACodec} from './TokenResult.js'
import {TokensResult, TokensResult_JsonCodec, TokensResult_UEBACodec} from './TokensResult.js'
import {UserInfo, UserInfo_JsonCodec, UserInfo_UEBACodec} from './UserInfo.js'
import {VersionInfo, VersionInfo_JsonCodec, VersionInfo_UEBACodec} from './VersionInfo.js'

export type Result = Result_Hello | Result_HelloWithArchiveReader | Result_Pong | Result_Whoami | Result_Search | Result_Session | Result_Chunks | Result_Messages | Result_SessionMessageSearch | Result_MessageContext | Result_Raw | Result_Related | Result_Facets | Result_CollectionStatus | Result_Status | Result_Tokens | Result_Token | Result_Groups | Result_Mutation | Result_Error | Result_Ping | Result_Archive | Result_ArchiveSearch | Result_Activity | Result_ActivityJobs | Result_LocatedMessage | Result_RetryFailedPreview | Result_RetryFailed | Result_ExpressionHints | Result_ModelUsage | Result_Passages | Result_PassageSpans | Result_OwnerReindexPreview | Result_OwnerReindexed | Result_ReindexStatus | Result_McpTestTools | Result_McpTestRun | Result_ActivityClaimOrderSummary | Result_ActivityClaimOrderJobs | Result_MassRetryPreview | Result_MassRetried

export const Result = {
    BaboonDomainVersion: '1.9.0',
    BaboonDomainIdentifier: 'chronicle.api',
    BaboonTypeIdentifier: 'chronicle.api/:#Result',
    BaboonSameInVersions: ["1.9.0"],
    BaboonForwardReadable: { "1.9.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'chronicle.api/:#Result',
    jsonCodec(): Result_JsonCodec {
        return Result_JsonCodec.instance
    },
    binCodec(): Result_UEBACodec {
        return Result_UEBACodec.instance
    }
} as const

export class Result_Hello implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Hello' as const;
    private readonly _versions: VersionInfo;
    private readonly _user: UserInfo;

    constructor(versions: VersionInfo, user: UserInfo) {
        this._versions = versions
        this._user = user
    }

    public get versions(): VersionInfo {
        return this._versions;
    }
    public get user(): UserInfo {
        return this._user;
    }

    public toJSON(): Record<string, unknown> {
        return {
            versions: this._versions,
            user: this._user
        };
    }

    public with(overrides: {versions?: VersionInfo; user?: UserInfo}): Result_Hello {
        return new Result_Hello(
            'versions' in overrides ? overrides.versions! : this._versions,
            'user' in overrides ? overrides.user! : this._user
        );
    }

    public static fromPlain(obj: {versions: VersionInfo; user: UserInfo}): Result_Hello {
        return new Result_Hello(
            obj.versions,
            obj.user
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Hello.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Hello.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Hello'
    public baboonTypeIdentifier() {
        return Result_Hello.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Hello.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Hello.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Hello.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Hello.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Hello_JsonCodec {
        return Result_Hello_JsonCodec.instance
    }
    public static binCodec(): Result_Hello_UEBACodec {
        return Result_Hello_UEBACodec.instance
    }
}

export class Result_Hello_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Hello): unknown {
        if (this !== Result_Hello_JsonCodec.lazyInstance.value) {
          return Result_Hello_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
            "user": UserInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Hello {
        if (this !== Result_Hello_JsonCodec .lazyInstance.value) {
            return Result_Hello_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Hello (
            VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]),
            UserInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Hello_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Hello_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Hello'
    public baboonTypeIdentifier() {
        return Result_Hello_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Hello_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Hello_JsonCodec())
    public static get instance(): Result_Hello_JsonCodec {
        return Result_Hello_JsonCodec.lazyInstance.value
    }
}

export class Result_Hello_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Hello, writer: BaboonBinWriter): void {
        if (this !== Result_Hello_UEBACodec.lazyInstance.value) {
            Result_Hello_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                VersionInfo_UEBACodec.instance.encode(ctx, value.versions, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                UserInfo_UEBACodec.instance.encode(ctx, value.user, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            VersionInfo_UEBACodec.instance.encode(ctx, value.versions, writer);
            UserInfo_UEBACodec.instance.encode(ctx, value.user, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Hello {
        if (this !== Result_Hello_UEBACodec .lazyInstance.value) {
            return Result_Hello_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const versions = VersionInfo_UEBACodec.instance.decode(ctx, reader);
        const user = UserInfo_UEBACodec.instance.decode(ctx, reader);
        return new Result_Hello(
            versions,
            user,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Hello_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Hello_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Hello'
    public baboonTypeIdentifier() {
        return Result_Hello_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Hello_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Hello_UEBACodec())
    public static get instance(): Result_Hello_UEBACodec {
        return Result_Hello_UEBACodec.lazyInstance.value
    }
}

export class Result_HelloWithArchiveReader implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#HelloWithArchiveReader' as const;
    private readonly _versions: VersionInfo;
    private readonly _user: UserInfo;
    private readonly _archiveReader: string;

    constructor(versions: VersionInfo, user: UserInfo, archiveReader: string) {
        this._versions = versions
        this._user = user
        this._archiveReader = archiveReader
    }

    public get versions(): VersionInfo {
        return this._versions;
    }
    public get user(): UserInfo {
        return this._user;
    }
    public get archiveReader(): string {
        return this._archiveReader;
    }

    public toJSON(): Record<string, unknown> {
        return {
            versions: this._versions,
            user: this._user,
            archiveReader: this._archiveReader
        };
    }

    public with(overrides: {versions?: VersionInfo; user?: UserInfo; archiveReader?: string}): Result_HelloWithArchiveReader {
        return new Result_HelloWithArchiveReader(
            'versions' in overrides ? overrides.versions! : this._versions,
            'user' in overrides ? overrides.user! : this._user,
            'archiveReader' in overrides ? overrides.archiveReader! : this._archiveReader
        );
    }

    public static fromPlain(obj: {versions: VersionInfo; user: UserInfo; archiveReader: string}): Result_HelloWithArchiveReader {
        return new Result_HelloWithArchiveReader(
            obj.versions,
            obj.user,
            obj.archiveReader
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_HelloWithArchiveReader.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_HelloWithArchiveReader.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#HelloWithArchiveReader'
    public baboonTypeIdentifier() {
        return Result_HelloWithArchiveReader.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_HelloWithArchiveReader.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_HelloWithArchiveReader.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_HelloWithArchiveReader.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_HelloWithArchiveReader.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_HelloWithArchiveReader_JsonCodec {
        return Result_HelloWithArchiveReader_JsonCodec.instance
    }
    public static binCodec(): Result_HelloWithArchiveReader_UEBACodec {
        return Result_HelloWithArchiveReader_UEBACodec.instance
    }
}

export class Result_HelloWithArchiveReader_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_HelloWithArchiveReader): unknown {
        if (this !== Result_HelloWithArchiveReader_JsonCodec.lazyInstance.value) {
          return Result_HelloWithArchiveReader_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "versions": VersionInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.versions),
            "user": UserInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
            "archiveReader": value.archiveReader,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_HelloWithArchiveReader {
        if (this !== Result_HelloWithArchiveReader_JsonCodec .lazyInstance.value) {
            return Result_HelloWithArchiveReader_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_HelloWithArchiveReader (
            VersionInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["versions"]),
            UserInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
            obj["archiveReader"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_HelloWithArchiveReader_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_HelloWithArchiveReader_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#HelloWithArchiveReader'
    public baboonTypeIdentifier() {
        return Result_HelloWithArchiveReader_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_HelloWithArchiveReader_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_HelloWithArchiveReader_JsonCodec())
    public static get instance(): Result_HelloWithArchiveReader_JsonCodec {
        return Result_HelloWithArchiveReader_JsonCodec.lazyInstance.value
    }
}

export class Result_HelloWithArchiveReader_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_HelloWithArchiveReader, writer: BaboonBinWriter): void {
        if (this !== Result_HelloWithArchiveReader_UEBACodec.lazyInstance.value) {
            Result_HelloWithArchiveReader_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                VersionInfo_UEBACodec.instance.encode(ctx, value.versions, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                UserInfo_UEBACodec.instance.encode(ctx, value.user, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.archiveReader);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            VersionInfo_UEBACodec.instance.encode(ctx, value.versions, writer);
            UserInfo_UEBACodec.instance.encode(ctx, value.user, writer);
            BinTools.writeString(writer, value.archiveReader);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_HelloWithArchiveReader {
        if (this !== Result_HelloWithArchiveReader_UEBACodec .lazyInstance.value) {
            return Result_HelloWithArchiveReader_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const versions = VersionInfo_UEBACodec.instance.decode(ctx, reader);
        const user = UserInfo_UEBACodec.instance.decode(ctx, reader);
        const archiveReader = BinTools.readString(reader);
        return new Result_HelloWithArchiveReader(
            versions,
            user,
            archiveReader,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_HelloWithArchiveReader_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_HelloWithArchiveReader_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#HelloWithArchiveReader'
    public baboonTypeIdentifier() {
        return Result_HelloWithArchiveReader_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_HelloWithArchiveReader_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_HelloWithArchiveReader_UEBACodec())
    public static get instance(): Result_HelloWithArchiveReader_UEBACodec {
        return Result_HelloWithArchiveReader_UEBACodec.lazyInstance.value
    }
}

export class Result_Pong implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Pong' as const;
    private readonly _nonce: string;

    constructor(nonce: string) {
        this._nonce = nonce
    }

    public get nonce(): string {
        return this._nonce;
    }

    public toJSON(): Record<string, unknown> {
        return {
            nonce: this._nonce
        };
    }

    public with(overrides: {nonce?: string}): Result_Pong {
        return new Result_Pong(
            'nonce' in overrides ? overrides.nonce! : this._nonce
        );
    }

    public static fromPlain(obj: {nonce: string}): Result_Pong {
        return new Result_Pong(
            obj.nonce
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Pong.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Pong.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Pong'
    public baboonTypeIdentifier() {
        return Result_Pong.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Pong.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Pong.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Pong.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Pong.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Pong_JsonCodec {
        return Result_Pong_JsonCodec.instance
    }
    public static binCodec(): Result_Pong_UEBACodec {
        return Result_Pong_UEBACodec.instance
    }
}

export class Result_Pong_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Pong): unknown {
        if (this !== Result_Pong_JsonCodec.lazyInstance.value) {
          return Result_Pong_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "nonce": value.nonce,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Pong {
        if (this !== Result_Pong_JsonCodec .lazyInstance.value) {
            return Result_Pong_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Pong (
            obj["nonce"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Pong_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Pong_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Pong'
    public baboonTypeIdentifier() {
        return Result_Pong_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Pong_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Pong_JsonCodec())
    public static get instance(): Result_Pong_JsonCodec {
        return Result_Pong_JsonCodec.lazyInstance.value
    }
}

export class Result_Pong_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Pong, writer: BaboonBinWriter): void {
        if (this !== Result_Pong_UEBACodec.lazyInstance.value) {
            Result_Pong_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.nonce);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.nonce);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Pong {
        if (this !== Result_Pong_UEBACodec .lazyInstance.value) {
            return Result_Pong_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const nonce = BinTools.readString(reader);
        return new Result_Pong(
            nonce,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Pong_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Pong_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Pong'
    public baboonTypeIdentifier() {
        return Result_Pong_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Pong_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Pong_UEBACodec())
    public static get instance(): Result_Pong_UEBACodec {
        return Result_Pong_UEBACodec.lazyInstance.value
    }
}

export class Result_Whoami implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Whoami' as const;
    private readonly _user: UserInfo;

    constructor(user: UserInfo) {
        this._user = user
    }

    public get user(): UserInfo {
        return this._user;
    }

    public toJSON(): Record<string, unknown> {
        return {
            user: this._user
        };
    }

    public with(overrides: {user?: UserInfo}): Result_Whoami {
        return new Result_Whoami(
            'user' in overrides ? overrides.user! : this._user
        );
    }

    public static fromPlain(obj: {user: UserInfo}): Result_Whoami {
        return new Result_Whoami(
            obj.user
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Whoami.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Whoami.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Whoami'
    public baboonTypeIdentifier() {
        return Result_Whoami.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Whoami.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Whoami.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Whoami.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Whoami.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Whoami_JsonCodec {
        return Result_Whoami_JsonCodec.instance
    }
    public static binCodec(): Result_Whoami_UEBACodec {
        return Result_Whoami_UEBACodec.instance
    }
}

export class Result_Whoami_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Whoami): unknown {
        if (this !== Result_Whoami_JsonCodec.lazyInstance.value) {
          return Result_Whoami_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "user": UserInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Whoami {
        if (this !== Result_Whoami_JsonCodec .lazyInstance.value) {
            return Result_Whoami_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Whoami (
            UserInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Whoami_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Whoami_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Whoami'
    public baboonTypeIdentifier() {
        return Result_Whoami_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Whoami_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Whoami_JsonCodec())
    public static get instance(): Result_Whoami_JsonCodec {
        return Result_Whoami_JsonCodec.lazyInstance.value
    }
}

export class Result_Whoami_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Whoami, writer: BaboonBinWriter): void {
        if (this !== Result_Whoami_UEBACodec.lazyInstance.value) {
            Result_Whoami_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                UserInfo_UEBACodec.instance.encode(ctx, value.user, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            UserInfo_UEBACodec.instance.encode(ctx, value.user, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Whoami {
        if (this !== Result_Whoami_UEBACodec .lazyInstance.value) {
            return Result_Whoami_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const user = UserInfo_UEBACodec.instance.decode(ctx, reader);
        return new Result_Whoami(
            user,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Whoami_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Whoami_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Whoami'
    public baboonTypeIdentifier() {
        return Result_Whoami_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Whoami_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Whoami_UEBACodec())
    public static get instance(): Result_Whoami_UEBACodec {
        return Result_Whoami_UEBACodec.lazyInstance.value
    }
}

export class Result_Search implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Search' as const;
    private readonly _result: SearchResult;

    constructor(result: SearchResult) {
        this._result = result
    }

    public get result(): SearchResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: SearchResult}): Result_Search {
        return new Result_Search(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: SearchResult}): Result_Search {
        return new Result_Search(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Search.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Search.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Search'
    public baboonTypeIdentifier() {
        return Result_Search.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Search.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Search.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Search.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Search.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Search_JsonCodec {
        return Result_Search_JsonCodec.instance
    }
    public static binCodec(): Result_Search_UEBACodec {
        return Result_Search_UEBACodec.instance
    }
}

export class Result_Search_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Search): unknown {
        if (this !== Result_Search_JsonCodec.lazyInstance.value) {
          return Result_Search_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": SearchResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Search {
        if (this !== Result_Search_JsonCodec .lazyInstance.value) {
            return Result_Search_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Search (
            SearchResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Search_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Search_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Search'
    public baboonTypeIdentifier() {
        return Result_Search_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Search_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Search_JsonCodec())
    public static get instance(): Result_Search_JsonCodec {
        return Result_Search_JsonCodec.lazyInstance.value
    }
}

export class Result_Search_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Search, writer: BaboonBinWriter): void {
        if (this !== Result_Search_UEBACodec.lazyInstance.value) {
            Result_Search_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SearchResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SearchResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Search {
        if (this !== Result_Search_UEBACodec .lazyInstance.value) {
            return Result_Search_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = SearchResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Search(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Search_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Search_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Search'
    public baboonTypeIdentifier() {
        return Result_Search_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Search_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Search_UEBACodec())
    public static get instance(): Result_Search_UEBACodec {
        return Result_Search_UEBACodec.lazyInstance.value
    }
}

export class Result_Session implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Session' as const;
    private readonly _result: SessionResult;

    constructor(result: SessionResult) {
        this._result = result
    }

    public get result(): SessionResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: SessionResult}): Result_Session {
        return new Result_Session(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: SessionResult}): Result_Session {
        return new Result_Session(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Session.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Session.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Session'
    public baboonTypeIdentifier() {
        return Result_Session.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Session.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Session.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Session.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Session.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Session_JsonCodec {
        return Result_Session_JsonCodec.instance
    }
    public static binCodec(): Result_Session_UEBACodec {
        return Result_Session_UEBACodec.instance
    }
}

export class Result_Session_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Session): unknown {
        if (this !== Result_Session_JsonCodec.lazyInstance.value) {
          return Result_Session_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": SessionResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Session {
        if (this !== Result_Session_JsonCodec .lazyInstance.value) {
            return Result_Session_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Session (
            SessionResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Session_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Session_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Session'
    public baboonTypeIdentifier() {
        return Result_Session_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Session_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Session_JsonCodec())
    public static get instance(): Result_Session_JsonCodec {
        return Result_Session_JsonCodec.lazyInstance.value
    }
}

export class Result_Session_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Session, writer: BaboonBinWriter): void {
        if (this !== Result_Session_UEBACodec.lazyInstance.value) {
            Result_Session_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SessionResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SessionResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Session {
        if (this !== Result_Session_UEBACodec .lazyInstance.value) {
            return Result_Session_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = SessionResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Session(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Session_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Session_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Session'
    public baboonTypeIdentifier() {
        return Result_Session_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Session_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Session_UEBACodec())
    public static get instance(): Result_Session_UEBACodec {
        return Result_Session_UEBACodec.lazyInstance.value
    }
}

export class Result_Chunks implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Chunks' as const;
    private readonly _result: ChunksResult;

    constructor(result: ChunksResult) {
        this._result = result
    }

    public get result(): ChunksResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ChunksResult}): Result_Chunks {
        return new Result_Chunks(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ChunksResult}): Result_Chunks {
        return new Result_Chunks(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Chunks.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Chunks.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Chunks'
    public baboonTypeIdentifier() {
        return Result_Chunks.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Chunks.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Chunks.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Chunks.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Chunks.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Chunks_JsonCodec {
        return Result_Chunks_JsonCodec.instance
    }
    public static binCodec(): Result_Chunks_UEBACodec {
        return Result_Chunks_UEBACodec.instance
    }
}

export class Result_Chunks_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Chunks): unknown {
        if (this !== Result_Chunks_JsonCodec.lazyInstance.value) {
          return Result_Chunks_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ChunksResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Chunks {
        if (this !== Result_Chunks_JsonCodec .lazyInstance.value) {
            return Result_Chunks_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Chunks (
            ChunksResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Chunks_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Chunks_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Chunks'
    public baboonTypeIdentifier() {
        return Result_Chunks_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Chunks_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Chunks_JsonCodec())
    public static get instance(): Result_Chunks_JsonCodec {
        return Result_Chunks_JsonCodec.lazyInstance.value
    }
}

export class Result_Chunks_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Chunks, writer: BaboonBinWriter): void {
        if (this !== Result_Chunks_UEBACodec.lazyInstance.value) {
            Result_Chunks_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ChunksResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ChunksResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Chunks {
        if (this !== Result_Chunks_UEBACodec .lazyInstance.value) {
            return Result_Chunks_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ChunksResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Chunks(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Chunks_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Chunks_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Chunks'
    public baboonTypeIdentifier() {
        return Result_Chunks_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Chunks_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Chunks_UEBACodec())
    public static get instance(): Result_Chunks_UEBACodec {
        return Result_Chunks_UEBACodec.lazyInstance.value
    }
}

export class Result_Messages implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Messages' as const;
    private readonly _result: MessagesResult;

    constructor(result: MessagesResult) {
        this._result = result
    }

    public get result(): MessagesResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: MessagesResult}): Result_Messages {
        return new Result_Messages(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: MessagesResult}): Result_Messages {
        return new Result_Messages(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Messages.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Messages.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Messages'
    public baboonTypeIdentifier() {
        return Result_Messages.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Messages.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Messages.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Messages.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Messages.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Messages_JsonCodec {
        return Result_Messages_JsonCodec.instance
    }
    public static binCodec(): Result_Messages_UEBACodec {
        return Result_Messages_UEBACodec.instance
    }
}

export class Result_Messages_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Messages): unknown {
        if (this !== Result_Messages_JsonCodec.lazyInstance.value) {
          return Result_Messages_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": MessagesResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Messages {
        if (this !== Result_Messages_JsonCodec .lazyInstance.value) {
            return Result_Messages_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Messages (
            MessagesResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Messages_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Messages_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Messages'
    public baboonTypeIdentifier() {
        return Result_Messages_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Messages_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Messages_JsonCodec())
    public static get instance(): Result_Messages_JsonCodec {
        return Result_Messages_JsonCodec.lazyInstance.value
    }
}

export class Result_Messages_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Messages, writer: BaboonBinWriter): void {
        if (this !== Result_Messages_UEBACodec.lazyInstance.value) {
            Result_Messages_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                MessagesResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            MessagesResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Messages {
        if (this !== Result_Messages_UEBACodec .lazyInstance.value) {
            return Result_Messages_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = MessagesResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Messages(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Messages_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Messages_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Messages'
    public baboonTypeIdentifier() {
        return Result_Messages_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Messages_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Messages_UEBACodec())
    public static get instance(): Result_Messages_UEBACodec {
        return Result_Messages_UEBACodec.lazyInstance.value
    }
}

export class Result_SessionMessageSearch implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#SessionMessageSearch' as const;
    private readonly _result: SessionMessageSearchResult;

    constructor(result: SessionMessageSearchResult) {
        this._result = result
    }

    public get result(): SessionMessageSearchResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: SessionMessageSearchResult}): Result_SessionMessageSearch {
        return new Result_SessionMessageSearch(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: SessionMessageSearchResult}): Result_SessionMessageSearch {
        return new Result_SessionMessageSearch(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_SessionMessageSearch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_SessionMessageSearch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#SessionMessageSearch'
    public baboonTypeIdentifier() {
        return Result_SessionMessageSearch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_SessionMessageSearch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_SessionMessageSearch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_SessionMessageSearch.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_SessionMessageSearch.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_SessionMessageSearch_JsonCodec {
        return Result_SessionMessageSearch_JsonCodec.instance
    }
    public static binCodec(): Result_SessionMessageSearch_UEBACodec {
        return Result_SessionMessageSearch_UEBACodec.instance
    }
}

export class Result_SessionMessageSearch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_SessionMessageSearch): unknown {
        if (this !== Result_SessionMessageSearch_JsonCodec.lazyInstance.value) {
          return Result_SessionMessageSearch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": SessionMessageSearchResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_SessionMessageSearch {
        if (this !== Result_SessionMessageSearch_JsonCodec .lazyInstance.value) {
            return Result_SessionMessageSearch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_SessionMessageSearch (
            SessionMessageSearchResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_SessionMessageSearch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_SessionMessageSearch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#SessionMessageSearch'
    public baboonTypeIdentifier() {
        return Result_SessionMessageSearch_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_SessionMessageSearch_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_SessionMessageSearch_JsonCodec())
    public static get instance(): Result_SessionMessageSearch_JsonCodec {
        return Result_SessionMessageSearch_JsonCodec.lazyInstance.value
    }
}

export class Result_SessionMessageSearch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_SessionMessageSearch, writer: BaboonBinWriter): void {
        if (this !== Result_SessionMessageSearch_UEBACodec.lazyInstance.value) {
            Result_SessionMessageSearch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SessionMessageSearchResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SessionMessageSearchResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_SessionMessageSearch {
        if (this !== Result_SessionMessageSearch_UEBACodec .lazyInstance.value) {
            return Result_SessionMessageSearch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = SessionMessageSearchResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_SessionMessageSearch(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_SessionMessageSearch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_SessionMessageSearch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#SessionMessageSearch'
    public baboonTypeIdentifier() {
        return Result_SessionMessageSearch_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_SessionMessageSearch_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_SessionMessageSearch_UEBACodec())
    public static get instance(): Result_SessionMessageSearch_UEBACodec {
        return Result_SessionMessageSearch_UEBACodec.lazyInstance.value
    }
}

export class Result_MessageContext implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#MessageContext' as const;
    private readonly _result: MessageContextResult;

    constructor(result: MessageContextResult) {
        this._result = result
    }

    public get result(): MessageContextResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: MessageContextResult}): Result_MessageContext {
        return new Result_MessageContext(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: MessageContextResult}): Result_MessageContext {
        return new Result_MessageContext(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MessageContext.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MessageContext.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MessageContext'
    public baboonTypeIdentifier() {
        return Result_MessageContext.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_MessageContext.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_MessageContext.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_MessageContext.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MessageContext.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_MessageContext_JsonCodec {
        return Result_MessageContext_JsonCodec.instance
    }
    public static binCodec(): Result_MessageContext_UEBACodec {
        return Result_MessageContext_UEBACodec.instance
    }
}

export class Result_MessageContext_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_MessageContext): unknown {
        if (this !== Result_MessageContext_JsonCodec.lazyInstance.value) {
          return Result_MessageContext_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": MessageContextResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_MessageContext {
        if (this !== Result_MessageContext_JsonCodec .lazyInstance.value) {
            return Result_MessageContext_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_MessageContext (
            MessageContextResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MessageContext_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MessageContext_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MessageContext'
    public baboonTypeIdentifier() {
        return Result_MessageContext_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MessageContext_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_MessageContext_JsonCodec())
    public static get instance(): Result_MessageContext_JsonCodec {
        return Result_MessageContext_JsonCodec.lazyInstance.value
    }
}

export class Result_MessageContext_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_MessageContext, writer: BaboonBinWriter): void {
        if (this !== Result_MessageContext_UEBACodec.lazyInstance.value) {
            Result_MessageContext_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                MessageContextResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            MessageContextResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_MessageContext {
        if (this !== Result_MessageContext_UEBACodec .lazyInstance.value) {
            return Result_MessageContext_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = MessageContextResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_MessageContext(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MessageContext_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MessageContext_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MessageContext'
    public baboonTypeIdentifier() {
        return Result_MessageContext_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MessageContext_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_MessageContext_UEBACodec())
    public static get instance(): Result_MessageContext_UEBACodec {
        return Result_MessageContext_UEBACodec.lazyInstance.value
    }
}

export class Result_Raw implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Raw' as const;
    private readonly _result: RawResult;

    constructor(result: RawResult) {
        this._result = result
    }

    public get result(): RawResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: RawResult}): Result_Raw {
        return new Result_Raw(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: RawResult}): Result_Raw {
        return new Result_Raw(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Raw.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Raw.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Raw'
    public baboonTypeIdentifier() {
        return Result_Raw.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Raw.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Raw.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Raw.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Raw.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Raw_JsonCodec {
        return Result_Raw_JsonCodec.instance
    }
    public static binCodec(): Result_Raw_UEBACodec {
        return Result_Raw_UEBACodec.instance
    }
}

export class Result_Raw_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Raw): unknown {
        if (this !== Result_Raw_JsonCodec.lazyInstance.value) {
          return Result_Raw_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": RawResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Raw {
        if (this !== Result_Raw_JsonCodec .lazyInstance.value) {
            return Result_Raw_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Raw (
            RawResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Raw_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Raw_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Raw'
    public baboonTypeIdentifier() {
        return Result_Raw_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Raw_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Raw_JsonCodec())
    public static get instance(): Result_Raw_JsonCodec {
        return Result_Raw_JsonCodec.lazyInstance.value
    }
}

export class Result_Raw_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Raw, writer: BaboonBinWriter): void {
        if (this !== Result_Raw_UEBACodec.lazyInstance.value) {
            Result_Raw_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RawResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            RawResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Raw {
        if (this !== Result_Raw_UEBACodec .lazyInstance.value) {
            return Result_Raw_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = RawResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Raw(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Raw_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Raw_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Raw'
    public baboonTypeIdentifier() {
        return Result_Raw_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Raw_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Raw_UEBACodec())
    public static get instance(): Result_Raw_UEBACodec {
        return Result_Raw_UEBACodec.lazyInstance.value
    }
}

export class Result_Related implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Related' as const;
    private readonly _result: RelatedResult;

    constructor(result: RelatedResult) {
        this._result = result
    }

    public get result(): RelatedResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: RelatedResult}): Result_Related {
        return new Result_Related(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: RelatedResult}): Result_Related {
        return new Result_Related(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Related.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Related.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Related'
    public baboonTypeIdentifier() {
        return Result_Related.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Related.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Related.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Related.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Related.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Related_JsonCodec {
        return Result_Related_JsonCodec.instance
    }
    public static binCodec(): Result_Related_UEBACodec {
        return Result_Related_UEBACodec.instance
    }
}

export class Result_Related_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Related): unknown {
        if (this !== Result_Related_JsonCodec.lazyInstance.value) {
          return Result_Related_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": RelatedResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Related {
        if (this !== Result_Related_JsonCodec .lazyInstance.value) {
            return Result_Related_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Related (
            RelatedResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Related_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Related_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Related'
    public baboonTypeIdentifier() {
        return Result_Related_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Related_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Related_JsonCodec())
    public static get instance(): Result_Related_JsonCodec {
        return Result_Related_JsonCodec.lazyInstance.value
    }
}

export class Result_Related_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Related, writer: BaboonBinWriter): void {
        if (this !== Result_Related_UEBACodec.lazyInstance.value) {
            Result_Related_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RelatedResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            RelatedResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Related {
        if (this !== Result_Related_UEBACodec .lazyInstance.value) {
            return Result_Related_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = RelatedResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Related(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Related_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Related_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Related'
    public baboonTypeIdentifier() {
        return Result_Related_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Related_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Related_UEBACodec())
    public static get instance(): Result_Related_UEBACodec {
        return Result_Related_UEBACodec.lazyInstance.value
    }
}

export class Result_Facets implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Facets' as const;
    private readonly _result: FacetsResult;

    constructor(result: FacetsResult) {
        this._result = result
    }

    public get result(): FacetsResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: FacetsResult}): Result_Facets {
        return new Result_Facets(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: FacetsResult}): Result_Facets {
        return new Result_Facets(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Facets.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Facets.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Facets'
    public baboonTypeIdentifier() {
        return Result_Facets.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Facets.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Facets.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Facets.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Facets.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Facets_JsonCodec {
        return Result_Facets_JsonCodec.instance
    }
    public static binCodec(): Result_Facets_UEBACodec {
        return Result_Facets_UEBACodec.instance
    }
}

export class Result_Facets_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Facets): unknown {
        if (this !== Result_Facets_JsonCodec.lazyInstance.value) {
          return Result_Facets_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": FacetsResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Facets {
        if (this !== Result_Facets_JsonCodec .lazyInstance.value) {
            return Result_Facets_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Facets (
            FacetsResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Facets_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Facets_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Facets'
    public baboonTypeIdentifier() {
        return Result_Facets_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Facets_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Facets_JsonCodec())
    public static get instance(): Result_Facets_JsonCodec {
        return Result_Facets_JsonCodec.lazyInstance.value
    }
}

export class Result_Facets_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Facets, writer: BaboonBinWriter): void {
        if (this !== Result_Facets_UEBACodec.lazyInstance.value) {
            Result_Facets_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                FacetsResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            FacetsResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Facets {
        if (this !== Result_Facets_UEBACodec .lazyInstance.value) {
            return Result_Facets_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = FacetsResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Facets(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Facets_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Facets_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Facets'
    public baboonTypeIdentifier() {
        return Result_Facets_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Facets_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Facets_UEBACodec())
    public static get instance(): Result_Facets_UEBACodec {
        return Result_Facets_UEBACodec.lazyInstance.value
    }
}

export class Result_CollectionStatus implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#CollectionStatus' as const;
    private readonly _result: CollectorStatusResult;

    constructor(result: CollectorStatusResult) {
        this._result = result
    }

    public get result(): CollectorStatusResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: CollectorStatusResult}): Result_CollectionStatus {
        return new Result_CollectionStatus(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: CollectorStatusResult}): Result_CollectionStatus {
        return new Result_CollectionStatus(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_CollectionStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_CollectionStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#CollectionStatus'
    public baboonTypeIdentifier() {
        return Result_CollectionStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_CollectionStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_CollectionStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_CollectionStatus.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_CollectionStatus.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_CollectionStatus_JsonCodec {
        return Result_CollectionStatus_JsonCodec.instance
    }
    public static binCodec(): Result_CollectionStatus_UEBACodec {
        return Result_CollectionStatus_UEBACodec.instance
    }
}

export class Result_CollectionStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_CollectionStatus): unknown {
        if (this !== Result_CollectionStatus_JsonCodec.lazyInstance.value) {
          return Result_CollectionStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": CollectorStatusResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_CollectionStatus {
        if (this !== Result_CollectionStatus_JsonCodec .lazyInstance.value) {
            return Result_CollectionStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_CollectionStatus (
            CollectorStatusResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_CollectionStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_CollectionStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#CollectionStatus'
    public baboonTypeIdentifier() {
        return Result_CollectionStatus_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_CollectionStatus_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_CollectionStatus_JsonCodec())
    public static get instance(): Result_CollectionStatus_JsonCodec {
        return Result_CollectionStatus_JsonCodec.lazyInstance.value
    }
}

export class Result_CollectionStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_CollectionStatus, writer: BaboonBinWriter): void {
        if (this !== Result_CollectionStatus_UEBACodec.lazyInstance.value) {
            Result_CollectionStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                CollectorStatusResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            CollectorStatusResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_CollectionStatus {
        if (this !== Result_CollectionStatus_UEBACodec .lazyInstance.value) {
            return Result_CollectionStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = CollectorStatusResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_CollectionStatus(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_CollectionStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_CollectionStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#CollectionStatus'
    public baboonTypeIdentifier() {
        return Result_CollectionStatus_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_CollectionStatus_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_CollectionStatus_UEBACodec())
    public static get instance(): Result_CollectionStatus_UEBACodec {
        return Result_CollectionStatus_UEBACodec.lazyInstance.value
    }
}

export class Result_Status implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Status' as const;
    private readonly _result: StatusResult;

    constructor(result: StatusResult) {
        this._result = result
    }

    public get result(): StatusResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: StatusResult}): Result_Status {
        return new Result_Status(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: StatusResult}): Result_Status {
        return new Result_Status(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Status.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Status.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Status'
    public baboonTypeIdentifier() {
        return Result_Status.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Status.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Status.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Status.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Status.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Status_JsonCodec {
        return Result_Status_JsonCodec.instance
    }
    public static binCodec(): Result_Status_UEBACodec {
        return Result_Status_UEBACodec.instance
    }
}

export class Result_Status_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Status): unknown {
        if (this !== Result_Status_JsonCodec.lazyInstance.value) {
          return Result_Status_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": StatusResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Status {
        if (this !== Result_Status_JsonCodec .lazyInstance.value) {
            return Result_Status_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Status (
            StatusResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Status_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Status_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Status'
    public baboonTypeIdentifier() {
        return Result_Status_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Status_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Status_JsonCodec())
    public static get instance(): Result_Status_JsonCodec {
        return Result_Status_JsonCodec.lazyInstance.value
    }
}

export class Result_Status_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Status, writer: BaboonBinWriter): void {
        if (this !== Result_Status_UEBACodec.lazyInstance.value) {
            Result_Status_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                StatusResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            StatusResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Status {
        if (this !== Result_Status_UEBACodec .lazyInstance.value) {
            return Result_Status_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = StatusResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Status(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Status_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Status_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Status'
    public baboonTypeIdentifier() {
        return Result_Status_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Status_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Status_UEBACodec())
    public static get instance(): Result_Status_UEBACodec {
        return Result_Status_UEBACodec.lazyInstance.value
    }
}

export class Result_Tokens implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Tokens' as const;
    private readonly _result: TokensResult;

    constructor(result: TokensResult) {
        this._result = result
    }

    public get result(): TokensResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: TokensResult}): Result_Tokens {
        return new Result_Tokens(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: TokensResult}): Result_Tokens {
        return new Result_Tokens(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Tokens.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Tokens.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Tokens'
    public baboonTypeIdentifier() {
        return Result_Tokens.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Tokens.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Tokens.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Tokens.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Tokens.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Tokens_JsonCodec {
        return Result_Tokens_JsonCodec.instance
    }
    public static binCodec(): Result_Tokens_UEBACodec {
        return Result_Tokens_UEBACodec.instance
    }
}

export class Result_Tokens_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Tokens): unknown {
        if (this !== Result_Tokens_JsonCodec.lazyInstance.value) {
          return Result_Tokens_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": TokensResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Tokens {
        if (this !== Result_Tokens_JsonCodec .lazyInstance.value) {
            return Result_Tokens_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Tokens (
            TokensResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Tokens_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Tokens_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Tokens'
    public baboonTypeIdentifier() {
        return Result_Tokens_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Tokens_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Tokens_JsonCodec())
    public static get instance(): Result_Tokens_JsonCodec {
        return Result_Tokens_JsonCodec.lazyInstance.value
    }
}

export class Result_Tokens_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Tokens, writer: BaboonBinWriter): void {
        if (this !== Result_Tokens_UEBACodec.lazyInstance.value) {
            Result_Tokens_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                TokensResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            TokensResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Tokens {
        if (this !== Result_Tokens_UEBACodec .lazyInstance.value) {
            return Result_Tokens_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = TokensResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Tokens(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Tokens_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Tokens_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Tokens'
    public baboonTypeIdentifier() {
        return Result_Tokens_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Tokens_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Tokens_UEBACodec())
    public static get instance(): Result_Tokens_UEBACodec {
        return Result_Tokens_UEBACodec.lazyInstance.value
    }
}

export class Result_Token implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Token' as const;
    private readonly _result: TokenResult;

    constructor(result: TokenResult) {
        this._result = result
    }

    public get result(): TokenResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: TokenResult}): Result_Token {
        return new Result_Token(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: TokenResult}): Result_Token {
        return new Result_Token(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Token.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Token.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Token'
    public baboonTypeIdentifier() {
        return Result_Token.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Token.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Token.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Token.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Token.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Token_JsonCodec {
        return Result_Token_JsonCodec.instance
    }
    public static binCodec(): Result_Token_UEBACodec {
        return Result_Token_UEBACodec.instance
    }
}

export class Result_Token_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Token): unknown {
        if (this !== Result_Token_JsonCodec.lazyInstance.value) {
          return Result_Token_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": TokenResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Token {
        if (this !== Result_Token_JsonCodec .lazyInstance.value) {
            return Result_Token_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Token (
            TokenResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Token_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Token_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Token'
    public baboonTypeIdentifier() {
        return Result_Token_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Token_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Token_JsonCodec())
    public static get instance(): Result_Token_JsonCodec {
        return Result_Token_JsonCodec.lazyInstance.value
    }
}

export class Result_Token_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Token, writer: BaboonBinWriter): void {
        if (this !== Result_Token_UEBACodec.lazyInstance.value) {
            Result_Token_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                TokenResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            TokenResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Token {
        if (this !== Result_Token_UEBACodec .lazyInstance.value) {
            return Result_Token_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = TokenResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Token(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Token_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Token_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Token'
    public baboonTypeIdentifier() {
        return Result_Token_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Token_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Token_UEBACodec())
    public static get instance(): Result_Token_UEBACodec {
        return Result_Token_UEBACodec.lazyInstance.value
    }
}

export class Result_Groups implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Groups' as const;
    private readonly _result: GroupsResult;

    constructor(result: GroupsResult) {
        this._result = result
    }

    public get result(): GroupsResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: GroupsResult}): Result_Groups {
        return new Result_Groups(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: GroupsResult}): Result_Groups {
        return new Result_Groups(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Groups.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Groups.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Groups'
    public baboonTypeIdentifier() {
        return Result_Groups.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Groups.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Groups.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Groups.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Groups.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Groups_JsonCodec {
        return Result_Groups_JsonCodec.instance
    }
    public static binCodec(): Result_Groups_UEBACodec {
        return Result_Groups_UEBACodec.instance
    }
}

export class Result_Groups_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Groups): unknown {
        if (this !== Result_Groups_JsonCodec.lazyInstance.value) {
          return Result_Groups_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": GroupsResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Groups {
        if (this !== Result_Groups_JsonCodec .lazyInstance.value) {
            return Result_Groups_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Groups (
            GroupsResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Groups_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Groups_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Groups'
    public baboonTypeIdentifier() {
        return Result_Groups_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Groups_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Groups_JsonCodec())
    public static get instance(): Result_Groups_JsonCodec {
        return Result_Groups_JsonCodec.lazyInstance.value
    }
}

export class Result_Groups_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Groups, writer: BaboonBinWriter): void {
        if (this !== Result_Groups_UEBACodec.lazyInstance.value) {
            Result_Groups_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                GroupsResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            GroupsResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Groups {
        if (this !== Result_Groups_UEBACodec .lazyInstance.value) {
            return Result_Groups_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = GroupsResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Groups(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Groups_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Groups_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Groups'
    public baboonTypeIdentifier() {
        return Result_Groups_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Groups_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Groups_UEBACodec())
    public static get instance(): Result_Groups_UEBACodec {
        return Result_Groups_UEBACodec.lazyInstance.value
    }
}

export class Result_Mutation implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Mutation' as const;
    private readonly _receipt: MutationReceipt;

    constructor(receipt: MutationReceipt) {
        this._receipt = receipt
    }

    public get receipt(): MutationReceipt {
        return this._receipt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            receipt: this._receipt
        };
    }

    public with(overrides: {receipt?: MutationReceipt}): Result_Mutation {
        return new Result_Mutation(
            'receipt' in overrides ? overrides.receipt! : this._receipt
        );
    }

    public static fromPlain(obj: {receipt: MutationReceipt}): Result_Mutation {
        return new Result_Mutation(
            obj.receipt
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Mutation.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Mutation.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Mutation'
    public baboonTypeIdentifier() {
        return Result_Mutation.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Mutation.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Mutation.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Mutation.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Mutation.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Mutation_JsonCodec {
        return Result_Mutation_JsonCodec.instance
    }
    public static binCodec(): Result_Mutation_UEBACodec {
        return Result_Mutation_UEBACodec.instance
    }
}

export class Result_Mutation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Mutation): unknown {
        if (this !== Result_Mutation_JsonCodec.lazyInstance.value) {
          return Result_Mutation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "receipt": MutationReceipt_JsonCodec.instance.encode(BaboonCodecContext.Default, value.receipt),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Mutation {
        if (this !== Result_Mutation_JsonCodec .lazyInstance.value) {
            return Result_Mutation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Mutation (
            MutationReceipt_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["receipt"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Mutation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Mutation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Mutation'
    public baboonTypeIdentifier() {
        return Result_Mutation_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Mutation_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Mutation_JsonCodec())
    public static get instance(): Result_Mutation_JsonCodec {
        return Result_Mutation_JsonCodec.lazyInstance.value
    }
}

export class Result_Mutation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Mutation, writer: BaboonBinWriter): void {
        if (this !== Result_Mutation_UEBACodec.lazyInstance.value) {
            Result_Mutation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                MutationReceipt_UEBACodec.instance.encode(ctx, value.receipt, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            MutationReceipt_UEBACodec.instance.encode(ctx, value.receipt, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Mutation {
        if (this !== Result_Mutation_UEBACodec .lazyInstance.value) {
            return Result_Mutation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const receipt = MutationReceipt_UEBACodec.instance.decode(ctx, reader);
        return new Result_Mutation(
            receipt,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Mutation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Mutation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Mutation'
    public baboonTypeIdentifier() {
        return Result_Mutation_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Mutation_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Mutation_UEBACodec())
    public static get instance(): Result_Mutation_UEBACodec {
        return Result_Mutation_UEBACodec.lazyInstance.value
    }
}

export class Result_Error implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Error' as const;
    private readonly _failure: Failure;

    constructor(failure: Failure) {
        this._failure = failure
    }

    public get failure(): Failure {
        return this._failure;
    }

    public toJSON(): Record<string, unknown> {
        return {
            failure: this._failure
        };
    }

    public with(overrides: {failure?: Failure}): Result_Error {
        return new Result_Error(
            'failure' in overrides ? overrides.failure! : this._failure
        );
    }

    public static fromPlain(obj: {failure: Failure}): Result_Error {
        return new Result_Error(
            obj.failure
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Error.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Error.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Error'
    public baboonTypeIdentifier() {
        return Result_Error.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Error.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Error.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Error.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Error.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Error_JsonCodec {
        return Result_Error_JsonCodec.instance
    }
    public static binCodec(): Result_Error_UEBACodec {
        return Result_Error_UEBACodec.instance
    }
}

export class Result_Error_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Error): unknown {
        if (this !== Result_Error_JsonCodec.lazyInstance.value) {
          return Result_Error_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "failure": Failure_JsonCodec.instance.encode(BaboonCodecContext.Default, value.failure),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Error {
        if (this !== Result_Error_JsonCodec .lazyInstance.value) {
            return Result_Error_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Error (
            Failure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["failure"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Error_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Error_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Error'
    public baboonTypeIdentifier() {
        return Result_Error_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Error_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Error_JsonCodec())
    public static get instance(): Result_Error_JsonCodec {
        return Result_Error_JsonCodec.lazyInstance.value
    }
}

export class Result_Error_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Error, writer: BaboonBinWriter): void {
        if (this !== Result_Error_UEBACodec.lazyInstance.value) {
            Result_Error_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Failure_UEBACodec.instance.encode(ctx, value.failure, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Failure_UEBACodec.instance.encode(ctx, value.failure, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Error {
        if (this !== Result_Error_UEBACodec .lazyInstance.value) {
            return Result_Error_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const failure = Failure_UEBACodec.instance.decode(ctx, reader);
        return new Result_Error(
            failure,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Error_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Error_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Error'
    public baboonTypeIdentifier() {
        return Result_Error_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Error_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Error_UEBACodec())
    public static get instance(): Result_Error_UEBACodec {
        return Result_Error_UEBACodec.lazyInstance.value
    }
}

export class Result_Ping implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Ping' as const;
    private readonly _nonce: string;

    constructor(nonce: string) {
        this._nonce = nonce
    }

    public get nonce(): string {
        return this._nonce;
    }

    public toJSON(): Record<string, unknown> {
        return {
            nonce: this._nonce
        };
    }

    public with(overrides: {nonce?: string}): Result_Ping {
        return new Result_Ping(
            'nonce' in overrides ? overrides.nonce! : this._nonce
        );
    }

    public static fromPlain(obj: {nonce: string}): Result_Ping {
        return new Result_Ping(
            obj.nonce
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Ping.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Ping.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Ping'
    public baboonTypeIdentifier() {
        return Result_Ping.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Ping.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Ping.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Ping.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Ping.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Ping_JsonCodec {
        return Result_Ping_JsonCodec.instance
    }
    public static binCodec(): Result_Ping_UEBACodec {
        return Result_Ping_UEBACodec.instance
    }
}

export class Result_Ping_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Ping): unknown {
        if (this !== Result_Ping_JsonCodec.lazyInstance.value) {
          return Result_Ping_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "nonce": value.nonce,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Ping {
        if (this !== Result_Ping_JsonCodec .lazyInstance.value) {
            return Result_Ping_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Ping (
            obj["nonce"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Ping_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Ping_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Ping'
    public baboonTypeIdentifier() {
        return Result_Ping_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Ping_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Ping_JsonCodec())
    public static get instance(): Result_Ping_JsonCodec {
        return Result_Ping_JsonCodec.lazyInstance.value
    }
}

export class Result_Ping_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Ping, writer: BaboonBinWriter): void {
        if (this !== Result_Ping_UEBACodec.lazyInstance.value) {
            Result_Ping_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.nonce);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.nonce);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Ping {
        if (this !== Result_Ping_UEBACodec .lazyInstance.value) {
            return Result_Ping_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const nonce = BinTools.readString(reader);
        return new Result_Ping(
            nonce,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Ping_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Ping_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Ping'
    public baboonTypeIdentifier() {
        return Result_Ping_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Ping_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Ping_UEBACodec())
    public static get instance(): Result_Ping_UEBACodec {
        return Result_Ping_UEBACodec.lazyInstance.value
    }
}

export class Result_Archive implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Archive' as const;
    private readonly _result: ArchiveResult;

    constructor(result: ArchiveResult) {
        this._result = result
    }

    public get result(): ArchiveResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ArchiveResult}): Result_Archive {
        return new Result_Archive(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ArchiveResult}): Result_Archive {
        return new Result_Archive(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Archive.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Archive.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Archive'
    public baboonTypeIdentifier() {
        return Result_Archive.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Archive.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Archive.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Archive.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Archive.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Archive_JsonCodec {
        return Result_Archive_JsonCodec.instance
    }
    public static binCodec(): Result_Archive_UEBACodec {
        return Result_Archive_UEBACodec.instance
    }
}

export class Result_Archive_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Archive): unknown {
        if (this !== Result_Archive_JsonCodec.lazyInstance.value) {
          return Result_Archive_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ArchiveResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Archive {
        if (this !== Result_Archive_JsonCodec .lazyInstance.value) {
            return Result_Archive_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Archive (
            ArchiveResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Archive_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Archive_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Archive'
    public baboonTypeIdentifier() {
        return Result_Archive_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Archive_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Archive_JsonCodec())
    public static get instance(): Result_Archive_JsonCodec {
        return Result_Archive_JsonCodec.lazyInstance.value
    }
}

export class Result_Archive_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Archive, writer: BaboonBinWriter): void {
        if (this !== Result_Archive_UEBACodec.lazyInstance.value) {
            Result_Archive_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ArchiveResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ArchiveResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Archive {
        if (this !== Result_Archive_UEBACodec .lazyInstance.value) {
            return Result_Archive_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ArchiveResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Archive(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Archive_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Archive_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Archive'
    public baboonTypeIdentifier() {
        return Result_Archive_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Archive_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Archive_UEBACodec())
    public static get instance(): Result_Archive_UEBACodec {
        return Result_Archive_UEBACodec.lazyInstance.value
    }
}

export class Result_ArchiveSearch implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#ArchiveSearch' as const;
    private readonly _result: ArchiveSearchResult;

    constructor(result: ArchiveSearchResult) {
        this._result = result
    }

    public get result(): ArchiveSearchResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ArchiveSearchResult}): Result_ArchiveSearch {
        return new Result_ArchiveSearch(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ArchiveSearchResult}): Result_ArchiveSearch {
        return new Result_ArchiveSearch(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ArchiveSearch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ArchiveSearch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ArchiveSearch'
    public baboonTypeIdentifier() {
        return Result_ArchiveSearch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_ArchiveSearch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_ArchiveSearch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_ArchiveSearch.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ArchiveSearch.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_ArchiveSearch_JsonCodec {
        return Result_ArchiveSearch_JsonCodec.instance
    }
    public static binCodec(): Result_ArchiveSearch_UEBACodec {
        return Result_ArchiveSearch_UEBACodec.instance
    }
}

export class Result_ArchiveSearch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_ArchiveSearch): unknown {
        if (this !== Result_ArchiveSearch_JsonCodec.lazyInstance.value) {
          return Result_ArchiveSearch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ArchiveSearchResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_ArchiveSearch {
        if (this !== Result_ArchiveSearch_JsonCodec .lazyInstance.value) {
            return Result_ArchiveSearch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_ArchiveSearch (
            ArchiveSearchResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ArchiveSearch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ArchiveSearch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ArchiveSearch'
    public baboonTypeIdentifier() {
        return Result_ArchiveSearch_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ArchiveSearch_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ArchiveSearch_JsonCodec())
    public static get instance(): Result_ArchiveSearch_JsonCodec {
        return Result_ArchiveSearch_JsonCodec.lazyInstance.value
    }
}

export class Result_ArchiveSearch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_ArchiveSearch, writer: BaboonBinWriter): void {
        if (this !== Result_ArchiveSearch_UEBACodec.lazyInstance.value) {
            Result_ArchiveSearch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ArchiveSearchResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ArchiveSearchResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_ArchiveSearch {
        if (this !== Result_ArchiveSearch_UEBACodec .lazyInstance.value) {
            return Result_ArchiveSearch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ArchiveSearchResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_ArchiveSearch(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ArchiveSearch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ArchiveSearch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ArchiveSearch'
    public baboonTypeIdentifier() {
        return Result_ArchiveSearch_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ArchiveSearch_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ArchiveSearch_UEBACodec())
    public static get instance(): Result_ArchiveSearch_UEBACodec {
        return Result_ArchiveSearch_UEBACodec.lazyInstance.value
    }
}

export class Result_Activity implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Activity' as const;
    private readonly _result: ActivityResult;

    constructor(result: ActivityResult) {
        this._result = result
    }

    public get result(): ActivityResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ActivityResult}): Result_Activity {
        return new Result_Activity(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ActivityResult}): Result_Activity {
        return new Result_Activity(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Activity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Activity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Activity'
    public baboonTypeIdentifier() {
        return Result_Activity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Activity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Activity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Activity.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Activity.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Activity_JsonCodec {
        return Result_Activity_JsonCodec.instance
    }
    public static binCodec(): Result_Activity_UEBACodec {
        return Result_Activity_UEBACodec.instance
    }
}

export class Result_Activity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Activity): unknown {
        if (this !== Result_Activity_JsonCodec.lazyInstance.value) {
          return Result_Activity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ActivityResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Activity {
        if (this !== Result_Activity_JsonCodec .lazyInstance.value) {
            return Result_Activity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Activity (
            ActivityResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Activity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Activity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Activity'
    public baboonTypeIdentifier() {
        return Result_Activity_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Activity_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Activity_JsonCodec())
    public static get instance(): Result_Activity_JsonCodec {
        return Result_Activity_JsonCodec.lazyInstance.value
    }
}

export class Result_Activity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Activity, writer: BaboonBinWriter): void {
        if (this !== Result_Activity_UEBACodec.lazyInstance.value) {
            Result_Activity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Activity {
        if (this !== Result_Activity_UEBACodec .lazyInstance.value) {
            return Result_Activity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ActivityResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Activity(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Activity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Activity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Activity'
    public baboonTypeIdentifier() {
        return Result_Activity_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Activity_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Activity_UEBACodec())
    public static get instance(): Result_Activity_UEBACodec {
        return Result_Activity_UEBACodec.lazyInstance.value
    }
}

export class Result_ActivityJobs implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#ActivityJobs' as const;
    private readonly _result: ActivityJobsResult;

    constructor(result: ActivityJobsResult) {
        this._result = result
    }

    public get result(): ActivityJobsResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ActivityJobsResult}): Result_ActivityJobs {
        return new Result_ActivityJobs(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ActivityJobsResult}): Result_ActivityJobs {
        return new Result_ActivityJobs(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityJobs.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityJobs.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityJobs'
    public baboonTypeIdentifier() {
        return Result_ActivityJobs.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_ActivityJobs.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_ActivityJobs.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_ActivityJobs.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityJobs.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_ActivityJobs_JsonCodec {
        return Result_ActivityJobs_JsonCodec.instance
    }
    public static binCodec(): Result_ActivityJobs_UEBACodec {
        return Result_ActivityJobs_UEBACodec.instance
    }
}

export class Result_ActivityJobs_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_ActivityJobs): unknown {
        if (this !== Result_ActivityJobs_JsonCodec.lazyInstance.value) {
          return Result_ActivityJobs_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ActivityJobsResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_ActivityJobs {
        if (this !== Result_ActivityJobs_JsonCodec .lazyInstance.value) {
            return Result_ActivityJobs_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_ActivityJobs (
            ActivityJobsResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityJobs_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityJobs_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityJobs'
    public baboonTypeIdentifier() {
        return Result_ActivityJobs_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityJobs_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ActivityJobs_JsonCodec())
    public static get instance(): Result_ActivityJobs_JsonCodec {
        return Result_ActivityJobs_JsonCodec.lazyInstance.value
    }
}

export class Result_ActivityJobs_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_ActivityJobs, writer: BaboonBinWriter): void {
        if (this !== Result_ActivityJobs_UEBACodec.lazyInstance.value) {
            Result_ActivityJobs_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityJobsResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityJobsResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_ActivityJobs {
        if (this !== Result_ActivityJobs_UEBACodec .lazyInstance.value) {
            return Result_ActivityJobs_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ActivityJobsResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_ActivityJobs(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityJobs_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityJobs_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityJobs'
    public baboonTypeIdentifier() {
        return Result_ActivityJobs_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityJobs_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ActivityJobs_UEBACodec())
    public static get instance(): Result_ActivityJobs_UEBACodec {
        return Result_ActivityJobs_UEBACodec.lazyInstance.value
    }
}

export class Result_LocatedMessage implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#LocatedMessage' as const;
    private readonly _result: MessageLocation;

    constructor(result: MessageLocation) {
        this._result = result
    }

    public get result(): MessageLocation {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: MessageLocation}): Result_LocatedMessage {
        return new Result_LocatedMessage(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: MessageLocation}): Result_LocatedMessage {
        return new Result_LocatedMessage(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_LocatedMessage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_LocatedMessage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#LocatedMessage'
    public baboonTypeIdentifier() {
        return Result_LocatedMessage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_LocatedMessage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_LocatedMessage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_LocatedMessage.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_LocatedMessage.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_LocatedMessage_JsonCodec {
        return Result_LocatedMessage_JsonCodec.instance
    }
    public static binCodec(): Result_LocatedMessage_UEBACodec {
        return Result_LocatedMessage_UEBACodec.instance
    }
}

export class Result_LocatedMessage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_LocatedMessage): unknown {
        if (this !== Result_LocatedMessage_JsonCodec.lazyInstance.value) {
          return Result_LocatedMessage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": MessageLocation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_LocatedMessage {
        if (this !== Result_LocatedMessage_JsonCodec .lazyInstance.value) {
            return Result_LocatedMessage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_LocatedMessage (
            MessageLocation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_LocatedMessage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_LocatedMessage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#LocatedMessage'
    public baboonTypeIdentifier() {
        return Result_LocatedMessage_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_LocatedMessage_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_LocatedMessage_JsonCodec())
    public static get instance(): Result_LocatedMessage_JsonCodec {
        return Result_LocatedMessage_JsonCodec.lazyInstance.value
    }
}

export class Result_LocatedMessage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_LocatedMessage, writer: BaboonBinWriter): void {
        if (this !== Result_LocatedMessage_UEBACodec.lazyInstance.value) {
            Result_LocatedMessage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                MessageLocation_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            MessageLocation_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_LocatedMessage {
        if (this !== Result_LocatedMessage_UEBACodec .lazyInstance.value) {
            return Result_LocatedMessage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = MessageLocation_UEBACodec.instance.decode(ctx, reader);
        return new Result_LocatedMessage(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_LocatedMessage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_LocatedMessage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#LocatedMessage'
    public baboonTypeIdentifier() {
        return Result_LocatedMessage_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_LocatedMessage_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_LocatedMessage_UEBACodec())
    public static get instance(): Result_LocatedMessage_UEBACodec {
        return Result_LocatedMessage_UEBACodec.lazyInstance.value
    }
}

export class Result_RetryFailedPreview implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#RetryFailedPreview' as const;
    private readonly _result: RetryFailedPlan;

    constructor(result: RetryFailedPlan) {
        this._result = result
    }

    public get result(): RetryFailedPlan {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: RetryFailedPlan}): Result_RetryFailedPreview {
        return new Result_RetryFailedPreview(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: RetryFailedPlan}): Result_RetryFailedPreview {
        return new Result_RetryFailedPreview(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_RetryFailedPreview.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_RetryFailedPreview.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#RetryFailedPreview'
    public baboonTypeIdentifier() {
        return Result_RetryFailedPreview.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_RetryFailedPreview.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_RetryFailedPreview.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_RetryFailedPreview.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_RetryFailedPreview.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_RetryFailedPreview_JsonCodec {
        return Result_RetryFailedPreview_JsonCodec.instance
    }
    public static binCodec(): Result_RetryFailedPreview_UEBACodec {
        return Result_RetryFailedPreview_UEBACodec.instance
    }
}

export class Result_RetryFailedPreview_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_RetryFailedPreview): unknown {
        if (this !== Result_RetryFailedPreview_JsonCodec.lazyInstance.value) {
          return Result_RetryFailedPreview_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": RetryFailedPlan_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_RetryFailedPreview {
        if (this !== Result_RetryFailedPreview_JsonCodec .lazyInstance.value) {
            return Result_RetryFailedPreview_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_RetryFailedPreview (
            RetryFailedPlan_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_RetryFailedPreview_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_RetryFailedPreview_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#RetryFailedPreview'
    public baboonTypeIdentifier() {
        return Result_RetryFailedPreview_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_RetryFailedPreview_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_RetryFailedPreview_JsonCodec())
    public static get instance(): Result_RetryFailedPreview_JsonCodec {
        return Result_RetryFailedPreview_JsonCodec.lazyInstance.value
    }
}

export class Result_RetryFailedPreview_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_RetryFailedPreview, writer: BaboonBinWriter): void {
        if (this !== Result_RetryFailedPreview_UEBACodec.lazyInstance.value) {
            Result_RetryFailedPreview_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RetryFailedPlan_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            RetryFailedPlan_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_RetryFailedPreview {
        if (this !== Result_RetryFailedPreview_UEBACodec .lazyInstance.value) {
            return Result_RetryFailedPreview_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = RetryFailedPlan_UEBACodec.instance.decode(ctx, reader);
        return new Result_RetryFailedPreview(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_RetryFailedPreview_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_RetryFailedPreview_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#RetryFailedPreview'
    public baboonTypeIdentifier() {
        return Result_RetryFailedPreview_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_RetryFailedPreview_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_RetryFailedPreview_UEBACodec())
    public static get instance(): Result_RetryFailedPreview_UEBACodec {
        return Result_RetryFailedPreview_UEBACodec.lazyInstance.value
    }
}

export class Result_RetryFailed implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#RetryFailed' as const;
    private readonly _result: RetryFailedResult;

    constructor(result: RetryFailedResult) {
        this._result = result
    }

    public get result(): RetryFailedResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: RetryFailedResult}): Result_RetryFailed {
        return new Result_RetryFailed(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: RetryFailedResult}): Result_RetryFailed {
        return new Result_RetryFailed(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_RetryFailed.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_RetryFailed.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#RetryFailed'
    public baboonTypeIdentifier() {
        return Result_RetryFailed.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_RetryFailed.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_RetryFailed.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_RetryFailed.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_RetryFailed.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_RetryFailed_JsonCodec {
        return Result_RetryFailed_JsonCodec.instance
    }
    public static binCodec(): Result_RetryFailed_UEBACodec {
        return Result_RetryFailed_UEBACodec.instance
    }
}

export class Result_RetryFailed_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_RetryFailed): unknown {
        if (this !== Result_RetryFailed_JsonCodec.lazyInstance.value) {
          return Result_RetryFailed_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": RetryFailedResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_RetryFailed {
        if (this !== Result_RetryFailed_JsonCodec .lazyInstance.value) {
            return Result_RetryFailed_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_RetryFailed (
            RetryFailedResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_RetryFailed_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_RetryFailed_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#RetryFailed'
    public baboonTypeIdentifier() {
        return Result_RetryFailed_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_RetryFailed_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_RetryFailed_JsonCodec())
    public static get instance(): Result_RetryFailed_JsonCodec {
        return Result_RetryFailed_JsonCodec.lazyInstance.value
    }
}

export class Result_RetryFailed_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_RetryFailed, writer: BaboonBinWriter): void {
        if (this !== Result_RetryFailed_UEBACodec.lazyInstance.value) {
            Result_RetryFailed_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                RetryFailedResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            RetryFailedResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_RetryFailed {
        if (this !== Result_RetryFailed_UEBACodec .lazyInstance.value) {
            return Result_RetryFailed_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = RetryFailedResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_RetryFailed(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_RetryFailed_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_RetryFailed_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#RetryFailed'
    public baboonTypeIdentifier() {
        return Result_RetryFailed_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_RetryFailed_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_RetryFailed_UEBACodec())
    public static get instance(): Result_RetryFailed_UEBACodec {
        return Result_RetryFailed_UEBACodec.lazyInstance.value
    }
}

export class Result_ExpressionHints implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#ExpressionHints' as const;
    private readonly _result: ExpressionHintsResult;

    constructor(result: ExpressionHintsResult) {
        this._result = result
    }

    public get result(): ExpressionHintsResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ExpressionHintsResult}): Result_ExpressionHints {
        return new Result_ExpressionHints(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ExpressionHintsResult}): Result_ExpressionHints {
        return new Result_ExpressionHints(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ExpressionHints.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ExpressionHints.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ExpressionHints'
    public baboonTypeIdentifier() {
        return Result_ExpressionHints.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_ExpressionHints.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_ExpressionHints.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_ExpressionHints.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ExpressionHints.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_ExpressionHints_JsonCodec {
        return Result_ExpressionHints_JsonCodec.instance
    }
    public static binCodec(): Result_ExpressionHints_UEBACodec {
        return Result_ExpressionHints_UEBACodec.instance
    }
}

export class Result_ExpressionHints_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_ExpressionHints): unknown {
        if (this !== Result_ExpressionHints_JsonCodec.lazyInstance.value) {
          return Result_ExpressionHints_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ExpressionHintsResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_ExpressionHints {
        if (this !== Result_ExpressionHints_JsonCodec .lazyInstance.value) {
            return Result_ExpressionHints_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_ExpressionHints (
            ExpressionHintsResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ExpressionHints_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ExpressionHints_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ExpressionHints'
    public baboonTypeIdentifier() {
        return Result_ExpressionHints_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ExpressionHints_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ExpressionHints_JsonCodec())
    public static get instance(): Result_ExpressionHints_JsonCodec {
        return Result_ExpressionHints_JsonCodec.lazyInstance.value
    }
}

export class Result_ExpressionHints_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_ExpressionHints, writer: BaboonBinWriter): void {
        if (this !== Result_ExpressionHints_UEBACodec.lazyInstance.value) {
            Result_ExpressionHints_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ExpressionHintsResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ExpressionHintsResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_ExpressionHints {
        if (this !== Result_ExpressionHints_UEBACodec .lazyInstance.value) {
            return Result_ExpressionHints_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ExpressionHintsResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_ExpressionHints(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ExpressionHints_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ExpressionHints_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ExpressionHints'
    public baboonTypeIdentifier() {
        return Result_ExpressionHints_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ExpressionHints_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ExpressionHints_UEBACodec())
    public static get instance(): Result_ExpressionHints_UEBACodec {
        return Result_ExpressionHints_UEBACodec.lazyInstance.value
    }
}

export class Result_ModelUsage implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#ModelUsage' as const;
    private readonly _result: ModelUsageResult;

    constructor(result: ModelUsageResult) {
        this._result = result
    }

    public get result(): ModelUsageResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ModelUsageResult}): Result_ModelUsage {
        return new Result_ModelUsage(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ModelUsageResult}): Result_ModelUsage {
        return new Result_ModelUsage(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ModelUsage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ModelUsage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ModelUsage'
    public baboonTypeIdentifier() {
        return Result_ModelUsage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_ModelUsage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_ModelUsage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_ModelUsage.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ModelUsage.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_ModelUsage_JsonCodec {
        return Result_ModelUsage_JsonCodec.instance
    }
    public static binCodec(): Result_ModelUsage_UEBACodec {
        return Result_ModelUsage_UEBACodec.instance
    }
}

export class Result_ModelUsage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_ModelUsage): unknown {
        if (this !== Result_ModelUsage_JsonCodec.lazyInstance.value) {
          return Result_ModelUsage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ModelUsageResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_ModelUsage {
        if (this !== Result_ModelUsage_JsonCodec .lazyInstance.value) {
            return Result_ModelUsage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_ModelUsage (
            ModelUsageResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ModelUsage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ModelUsage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ModelUsage'
    public baboonTypeIdentifier() {
        return Result_ModelUsage_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ModelUsage_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ModelUsage_JsonCodec())
    public static get instance(): Result_ModelUsage_JsonCodec {
        return Result_ModelUsage_JsonCodec.lazyInstance.value
    }
}

export class Result_ModelUsage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_ModelUsage, writer: BaboonBinWriter): void {
        if (this !== Result_ModelUsage_UEBACodec.lazyInstance.value) {
            Result_ModelUsage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ModelUsageResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ModelUsageResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_ModelUsage {
        if (this !== Result_ModelUsage_UEBACodec .lazyInstance.value) {
            return Result_ModelUsage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ModelUsageResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_ModelUsage(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ModelUsage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ModelUsage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ModelUsage'
    public baboonTypeIdentifier() {
        return Result_ModelUsage_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ModelUsage_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ModelUsage_UEBACodec())
    public static get instance(): Result_ModelUsage_UEBACodec {
        return Result_ModelUsage_UEBACodec.lazyInstance.value
    }
}

export class Result_Passages implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#Passages' as const;
    private readonly _result: PassagesResult;

    constructor(result: PassagesResult) {
        this._result = result
    }

    public get result(): PassagesResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: PassagesResult}): Result_Passages {
        return new Result_Passages(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: PassagesResult}): Result_Passages {
        return new Result_Passages(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Passages.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Passages.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Passages'
    public baboonTypeIdentifier() {
        return Result_Passages.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_Passages.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_Passages.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_Passages.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Passages.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_Passages_JsonCodec {
        return Result_Passages_JsonCodec.instance
    }
    public static binCodec(): Result_Passages_UEBACodec {
        return Result_Passages_UEBACodec.instance
    }
}

export class Result_Passages_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_Passages): unknown {
        if (this !== Result_Passages_JsonCodec.lazyInstance.value) {
          return Result_Passages_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": PassagesResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_Passages {
        if (this !== Result_Passages_JsonCodec .lazyInstance.value) {
            return Result_Passages_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_Passages (
            PassagesResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Passages_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Passages_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Passages'
    public baboonTypeIdentifier() {
        return Result_Passages_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Passages_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Passages_JsonCodec())
    public static get instance(): Result_Passages_JsonCodec {
        return Result_Passages_JsonCodec.lazyInstance.value
    }
}

export class Result_Passages_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_Passages, writer: BaboonBinWriter): void {
        if (this !== Result_Passages_UEBACodec.lazyInstance.value) {
            Result_Passages_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                PassagesResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            PassagesResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_Passages {
        if (this !== Result_Passages_UEBACodec .lazyInstance.value) {
            return Result_Passages_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = PassagesResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_Passages(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_Passages_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_Passages_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#Passages'
    public baboonTypeIdentifier() {
        return Result_Passages_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_Passages_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_Passages_UEBACodec())
    public static get instance(): Result_Passages_UEBACodec {
        return Result_Passages_UEBACodec.lazyInstance.value
    }
}

export class Result_PassageSpans implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#PassageSpans' as const;
    private readonly _result: PassageSpansResult;

    constructor(result: PassageSpansResult) {
        this._result = result
    }

    public get result(): PassageSpansResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: PassageSpansResult}): Result_PassageSpans {
        return new Result_PassageSpans(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: PassageSpansResult}): Result_PassageSpans {
        return new Result_PassageSpans(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_PassageSpans.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_PassageSpans.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#PassageSpans'
    public baboonTypeIdentifier() {
        return Result_PassageSpans.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_PassageSpans.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_PassageSpans.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_PassageSpans.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_PassageSpans.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_PassageSpans_JsonCodec {
        return Result_PassageSpans_JsonCodec.instance
    }
    public static binCodec(): Result_PassageSpans_UEBACodec {
        return Result_PassageSpans_UEBACodec.instance
    }
}

export class Result_PassageSpans_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_PassageSpans): unknown {
        if (this !== Result_PassageSpans_JsonCodec.lazyInstance.value) {
          return Result_PassageSpans_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": PassageSpansResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_PassageSpans {
        if (this !== Result_PassageSpans_JsonCodec .lazyInstance.value) {
            return Result_PassageSpans_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_PassageSpans (
            PassageSpansResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_PassageSpans_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_PassageSpans_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#PassageSpans'
    public baboonTypeIdentifier() {
        return Result_PassageSpans_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_PassageSpans_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_PassageSpans_JsonCodec())
    public static get instance(): Result_PassageSpans_JsonCodec {
        return Result_PassageSpans_JsonCodec.lazyInstance.value
    }
}

export class Result_PassageSpans_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_PassageSpans, writer: BaboonBinWriter): void {
        if (this !== Result_PassageSpans_UEBACodec.lazyInstance.value) {
            Result_PassageSpans_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                PassageSpansResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            PassageSpansResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_PassageSpans {
        if (this !== Result_PassageSpans_UEBACodec .lazyInstance.value) {
            return Result_PassageSpans_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = PassageSpansResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_PassageSpans(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_PassageSpans_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_PassageSpans_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#PassageSpans'
    public baboonTypeIdentifier() {
        return Result_PassageSpans_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_PassageSpans_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_PassageSpans_UEBACodec())
    public static get instance(): Result_PassageSpans_UEBACodec {
        return Result_PassageSpans_UEBACodec.lazyInstance.value
    }
}

export class Result_OwnerReindexPreview implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexPreview' as const;
    private readonly _result: OwnerReindexPlan;

    constructor(result: OwnerReindexPlan) {
        this._result = result
    }

    public get result(): OwnerReindexPlan {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: OwnerReindexPlan}): Result_OwnerReindexPreview {
        return new Result_OwnerReindexPreview(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: OwnerReindexPlan}): Result_OwnerReindexPreview {
        return new Result_OwnerReindexPreview(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_OwnerReindexPreview.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_OwnerReindexPreview.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexPreview'
    public baboonTypeIdentifier() {
        return Result_OwnerReindexPreview.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_OwnerReindexPreview.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_OwnerReindexPreview.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_OwnerReindexPreview.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_OwnerReindexPreview.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_OwnerReindexPreview_JsonCodec {
        return Result_OwnerReindexPreview_JsonCodec.instance
    }
    public static binCodec(): Result_OwnerReindexPreview_UEBACodec {
        return Result_OwnerReindexPreview_UEBACodec.instance
    }
}

export class Result_OwnerReindexPreview_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_OwnerReindexPreview): unknown {
        if (this !== Result_OwnerReindexPreview_JsonCodec.lazyInstance.value) {
          return Result_OwnerReindexPreview_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": OwnerReindexPlan_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_OwnerReindexPreview {
        if (this !== Result_OwnerReindexPreview_JsonCodec .lazyInstance.value) {
            return Result_OwnerReindexPreview_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_OwnerReindexPreview (
            OwnerReindexPlan_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_OwnerReindexPreview_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_OwnerReindexPreview_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexPreview'
    public baboonTypeIdentifier() {
        return Result_OwnerReindexPreview_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_OwnerReindexPreview_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_OwnerReindexPreview_JsonCodec())
    public static get instance(): Result_OwnerReindexPreview_JsonCodec {
        return Result_OwnerReindexPreview_JsonCodec.lazyInstance.value
    }
}

export class Result_OwnerReindexPreview_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_OwnerReindexPreview, writer: BaboonBinWriter): void {
        if (this !== Result_OwnerReindexPreview_UEBACodec.lazyInstance.value) {
            Result_OwnerReindexPreview_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                OwnerReindexPlan_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            OwnerReindexPlan_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_OwnerReindexPreview {
        if (this !== Result_OwnerReindexPreview_UEBACodec .lazyInstance.value) {
            return Result_OwnerReindexPreview_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = OwnerReindexPlan_UEBACodec.instance.decode(ctx, reader);
        return new Result_OwnerReindexPreview(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_OwnerReindexPreview_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_OwnerReindexPreview_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexPreview'
    public baboonTypeIdentifier() {
        return Result_OwnerReindexPreview_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_OwnerReindexPreview_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_OwnerReindexPreview_UEBACodec())
    public static get instance(): Result_OwnerReindexPreview_UEBACodec {
        return Result_OwnerReindexPreview_UEBACodec.lazyInstance.value
    }
}

export class Result_OwnerReindexed implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexed' as const;
    private readonly _result: OwnerReindexResult;

    constructor(result: OwnerReindexResult) {
        this._result = result
    }

    public get result(): OwnerReindexResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: OwnerReindexResult}): Result_OwnerReindexed {
        return new Result_OwnerReindexed(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: OwnerReindexResult}): Result_OwnerReindexed {
        return new Result_OwnerReindexed(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_OwnerReindexed.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_OwnerReindexed.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexed'
    public baboonTypeIdentifier() {
        return Result_OwnerReindexed.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_OwnerReindexed.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_OwnerReindexed.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_OwnerReindexed.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_OwnerReindexed.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_OwnerReindexed_JsonCodec {
        return Result_OwnerReindexed_JsonCodec.instance
    }
    public static binCodec(): Result_OwnerReindexed_UEBACodec {
        return Result_OwnerReindexed_UEBACodec.instance
    }
}

export class Result_OwnerReindexed_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_OwnerReindexed): unknown {
        if (this !== Result_OwnerReindexed_JsonCodec.lazyInstance.value) {
          return Result_OwnerReindexed_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": OwnerReindexResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_OwnerReindexed {
        if (this !== Result_OwnerReindexed_JsonCodec .lazyInstance.value) {
            return Result_OwnerReindexed_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_OwnerReindexed (
            OwnerReindexResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_OwnerReindexed_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_OwnerReindexed_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexed'
    public baboonTypeIdentifier() {
        return Result_OwnerReindexed_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_OwnerReindexed_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_OwnerReindexed_JsonCodec())
    public static get instance(): Result_OwnerReindexed_JsonCodec {
        return Result_OwnerReindexed_JsonCodec.lazyInstance.value
    }
}

export class Result_OwnerReindexed_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_OwnerReindexed, writer: BaboonBinWriter): void {
        if (this !== Result_OwnerReindexed_UEBACodec.lazyInstance.value) {
            Result_OwnerReindexed_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                OwnerReindexResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            OwnerReindexResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_OwnerReindexed {
        if (this !== Result_OwnerReindexed_UEBACodec .lazyInstance.value) {
            return Result_OwnerReindexed_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = OwnerReindexResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_OwnerReindexed(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_OwnerReindexed_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_OwnerReindexed_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#OwnerReindexed'
    public baboonTypeIdentifier() {
        return Result_OwnerReindexed_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_OwnerReindexed_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_OwnerReindexed_UEBACodec())
    public static get instance(): Result_OwnerReindexed_UEBACodec {
        return Result_OwnerReindexed_UEBACodec.lazyInstance.value
    }
}

export class Result_ReindexStatus implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#ReindexStatus' as const;
    private readonly _result: ReindexStatusResult;

    constructor(result: ReindexStatusResult) {
        this._result = result
    }

    public get result(): ReindexStatusResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ReindexStatusResult}): Result_ReindexStatus {
        return new Result_ReindexStatus(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ReindexStatusResult}): Result_ReindexStatus {
        return new Result_ReindexStatus(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ReindexStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ReindexStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ReindexStatus'
    public baboonTypeIdentifier() {
        return Result_ReindexStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_ReindexStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_ReindexStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_ReindexStatus.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ReindexStatus.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_ReindexStatus_JsonCodec {
        return Result_ReindexStatus_JsonCodec.instance
    }
    public static binCodec(): Result_ReindexStatus_UEBACodec {
        return Result_ReindexStatus_UEBACodec.instance
    }
}

export class Result_ReindexStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_ReindexStatus): unknown {
        if (this !== Result_ReindexStatus_JsonCodec.lazyInstance.value) {
          return Result_ReindexStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ReindexStatusResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_ReindexStatus {
        if (this !== Result_ReindexStatus_JsonCodec .lazyInstance.value) {
            return Result_ReindexStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_ReindexStatus (
            ReindexStatusResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ReindexStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ReindexStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ReindexStatus'
    public baboonTypeIdentifier() {
        return Result_ReindexStatus_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ReindexStatus_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ReindexStatus_JsonCodec())
    public static get instance(): Result_ReindexStatus_JsonCodec {
        return Result_ReindexStatus_JsonCodec.lazyInstance.value
    }
}

export class Result_ReindexStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_ReindexStatus, writer: BaboonBinWriter): void {
        if (this !== Result_ReindexStatus_UEBACodec.lazyInstance.value) {
            Result_ReindexStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ReindexStatusResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ReindexStatusResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_ReindexStatus {
        if (this !== Result_ReindexStatus_UEBACodec .lazyInstance.value) {
            return Result_ReindexStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ReindexStatusResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_ReindexStatus(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ReindexStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ReindexStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ReindexStatus'
    public baboonTypeIdentifier() {
        return Result_ReindexStatus_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ReindexStatus_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ReindexStatus_UEBACodec())
    public static get instance(): Result_ReindexStatus_UEBACodec {
        return Result_ReindexStatus_UEBACodec.lazyInstance.value
    }
}

export class Result_McpTestTools implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#McpTestTools' as const;
    private readonly _result: McpTestCatalog;

    constructor(result: McpTestCatalog) {
        this._result = result
    }

    public get result(): McpTestCatalog {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: McpTestCatalog}): Result_McpTestTools {
        return new Result_McpTestTools(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: McpTestCatalog}): Result_McpTestTools {
        return new Result_McpTestTools(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_McpTestTools.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_McpTestTools.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#McpTestTools'
    public baboonTypeIdentifier() {
        return Result_McpTestTools.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_McpTestTools.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_McpTestTools.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_McpTestTools.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_McpTestTools.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_McpTestTools_JsonCodec {
        return Result_McpTestTools_JsonCodec.instance
    }
    public static binCodec(): Result_McpTestTools_UEBACodec {
        return Result_McpTestTools_UEBACodec.instance
    }
}

export class Result_McpTestTools_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_McpTestTools): unknown {
        if (this !== Result_McpTestTools_JsonCodec.lazyInstance.value) {
          return Result_McpTestTools_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": McpTestCatalog_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_McpTestTools {
        if (this !== Result_McpTestTools_JsonCodec .lazyInstance.value) {
            return Result_McpTestTools_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_McpTestTools (
            McpTestCatalog_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_McpTestTools_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_McpTestTools_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#McpTestTools'
    public baboonTypeIdentifier() {
        return Result_McpTestTools_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_McpTestTools_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_McpTestTools_JsonCodec())
    public static get instance(): Result_McpTestTools_JsonCodec {
        return Result_McpTestTools_JsonCodec.lazyInstance.value
    }
}

export class Result_McpTestTools_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_McpTestTools, writer: BaboonBinWriter): void {
        if (this !== Result_McpTestTools_UEBACodec.lazyInstance.value) {
            Result_McpTestTools_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                McpTestCatalog_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            McpTestCatalog_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_McpTestTools {
        if (this !== Result_McpTestTools_UEBACodec .lazyInstance.value) {
            return Result_McpTestTools_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = McpTestCatalog_UEBACodec.instance.decode(ctx, reader);
        return new Result_McpTestTools(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_McpTestTools_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_McpTestTools_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#McpTestTools'
    public baboonTypeIdentifier() {
        return Result_McpTestTools_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_McpTestTools_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_McpTestTools_UEBACodec())
    public static get instance(): Result_McpTestTools_UEBACodec {
        return Result_McpTestTools_UEBACodec.lazyInstance.value
    }
}

export class Result_McpTestRun implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#McpTestRun' as const;
    private readonly _result: McpTestSnapshot;

    constructor(result: McpTestSnapshot) {
        this._result = result
    }

    public get result(): McpTestSnapshot {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: McpTestSnapshot}): Result_McpTestRun {
        return new Result_McpTestRun(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: McpTestSnapshot}): Result_McpTestRun {
        return new Result_McpTestRun(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_McpTestRun.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_McpTestRun.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#McpTestRun'
    public baboonTypeIdentifier() {
        return Result_McpTestRun.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_McpTestRun.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_McpTestRun.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_McpTestRun.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_McpTestRun.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_McpTestRun_JsonCodec {
        return Result_McpTestRun_JsonCodec.instance
    }
    public static binCodec(): Result_McpTestRun_UEBACodec {
        return Result_McpTestRun_UEBACodec.instance
    }
}

export class Result_McpTestRun_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_McpTestRun): unknown {
        if (this !== Result_McpTestRun_JsonCodec.lazyInstance.value) {
          return Result_McpTestRun_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": McpTestSnapshot_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_McpTestRun {
        if (this !== Result_McpTestRun_JsonCodec .lazyInstance.value) {
            return Result_McpTestRun_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_McpTestRun (
            McpTestSnapshot_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_McpTestRun_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_McpTestRun_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#McpTestRun'
    public baboonTypeIdentifier() {
        return Result_McpTestRun_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_McpTestRun_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_McpTestRun_JsonCodec())
    public static get instance(): Result_McpTestRun_JsonCodec {
        return Result_McpTestRun_JsonCodec.lazyInstance.value
    }
}

export class Result_McpTestRun_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_McpTestRun, writer: BaboonBinWriter): void {
        if (this !== Result_McpTestRun_UEBACodec.lazyInstance.value) {
            Result_McpTestRun_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                McpTestSnapshot_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            McpTestSnapshot_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_McpTestRun {
        if (this !== Result_McpTestRun_UEBACodec .lazyInstance.value) {
            return Result_McpTestRun_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = McpTestSnapshot_UEBACodec.instance.decode(ctx, reader);
        return new Result_McpTestRun(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_McpTestRun_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_McpTestRun_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#McpTestRun'
    public baboonTypeIdentifier() {
        return Result_McpTestRun_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_McpTestRun_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_McpTestRun_UEBACodec())
    public static get instance(): Result_McpTestRun_UEBACodec {
        return Result_McpTestRun_UEBACodec.lazyInstance.value
    }
}

export class Result_ActivityClaimOrderSummary implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderSummary' as const;
    private readonly _result: ActivityClaimOrderSummaryResult;

    constructor(result: ActivityClaimOrderSummaryResult) {
        this._result = result
    }

    public get result(): ActivityClaimOrderSummaryResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ActivityClaimOrderSummaryResult}): Result_ActivityClaimOrderSummary {
        return new Result_ActivityClaimOrderSummary(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ActivityClaimOrderSummaryResult}): Result_ActivityClaimOrderSummary {
        return new Result_ActivityClaimOrderSummary(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityClaimOrderSummary.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityClaimOrderSummary.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderSummary'
    public baboonTypeIdentifier() {
        return Result_ActivityClaimOrderSummary.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_ActivityClaimOrderSummary.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_ActivityClaimOrderSummary.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_ActivityClaimOrderSummary.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityClaimOrderSummary.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_ActivityClaimOrderSummary_JsonCodec {
        return Result_ActivityClaimOrderSummary_JsonCodec.instance
    }
    public static binCodec(): Result_ActivityClaimOrderSummary_UEBACodec {
        return Result_ActivityClaimOrderSummary_UEBACodec.instance
    }
}

export class Result_ActivityClaimOrderSummary_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_ActivityClaimOrderSummary): unknown {
        if (this !== Result_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value) {
          return Result_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ActivityClaimOrderSummaryResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_ActivityClaimOrderSummary {
        if (this !== Result_ActivityClaimOrderSummary_JsonCodec .lazyInstance.value) {
            return Result_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_ActivityClaimOrderSummary (
            ActivityClaimOrderSummaryResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityClaimOrderSummary_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityClaimOrderSummary_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderSummary'
    public baboonTypeIdentifier() {
        return Result_ActivityClaimOrderSummary_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityClaimOrderSummary_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ActivityClaimOrderSummary_JsonCodec())
    public static get instance(): Result_ActivityClaimOrderSummary_JsonCodec {
        return Result_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value
    }
}

export class Result_ActivityClaimOrderSummary_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_ActivityClaimOrderSummary, writer: BaboonBinWriter): void {
        if (this !== Result_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value) {
            Result_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityClaimOrderSummaryResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityClaimOrderSummaryResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_ActivityClaimOrderSummary {
        if (this !== Result_ActivityClaimOrderSummary_UEBACodec .lazyInstance.value) {
            return Result_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ActivityClaimOrderSummaryResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_ActivityClaimOrderSummary(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityClaimOrderSummary_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityClaimOrderSummary_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderSummary'
    public baboonTypeIdentifier() {
        return Result_ActivityClaimOrderSummary_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityClaimOrderSummary_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ActivityClaimOrderSummary_UEBACodec())
    public static get instance(): Result_ActivityClaimOrderSummary_UEBACodec {
        return Result_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value
    }
}

export class Result_ActivityClaimOrderJobs implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderJobs' as const;
    private readonly _result: ActivityClaimOrderJobsResult;

    constructor(result: ActivityClaimOrderJobsResult) {
        this._result = result
    }

    public get result(): ActivityClaimOrderJobsResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: ActivityClaimOrderJobsResult}): Result_ActivityClaimOrderJobs {
        return new Result_ActivityClaimOrderJobs(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: ActivityClaimOrderJobsResult}): Result_ActivityClaimOrderJobs {
        return new Result_ActivityClaimOrderJobs(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityClaimOrderJobs.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityClaimOrderJobs.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderJobs'
    public baboonTypeIdentifier() {
        return Result_ActivityClaimOrderJobs.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_ActivityClaimOrderJobs.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_ActivityClaimOrderJobs.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_ActivityClaimOrderJobs.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityClaimOrderJobs.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_ActivityClaimOrderJobs_JsonCodec {
        return Result_ActivityClaimOrderJobs_JsonCodec.instance
    }
    public static binCodec(): Result_ActivityClaimOrderJobs_UEBACodec {
        return Result_ActivityClaimOrderJobs_UEBACodec.instance
    }
}

export class Result_ActivityClaimOrderJobs_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_ActivityClaimOrderJobs): unknown {
        if (this !== Result_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value) {
          return Result_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": ActivityClaimOrderJobsResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_ActivityClaimOrderJobs {
        if (this !== Result_ActivityClaimOrderJobs_JsonCodec .lazyInstance.value) {
            return Result_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_ActivityClaimOrderJobs (
            ActivityClaimOrderJobsResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityClaimOrderJobs_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityClaimOrderJobs_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderJobs'
    public baboonTypeIdentifier() {
        return Result_ActivityClaimOrderJobs_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityClaimOrderJobs_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ActivityClaimOrderJobs_JsonCodec())
    public static get instance(): Result_ActivityClaimOrderJobs_JsonCodec {
        return Result_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value
    }
}

export class Result_ActivityClaimOrderJobs_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_ActivityClaimOrderJobs, writer: BaboonBinWriter): void {
        if (this !== Result_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value) {
            Result_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityClaimOrderJobsResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityClaimOrderJobsResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_ActivityClaimOrderJobs {
        if (this !== Result_ActivityClaimOrderJobs_UEBACodec .lazyInstance.value) {
            return Result_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = ActivityClaimOrderJobsResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_ActivityClaimOrderJobs(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_ActivityClaimOrderJobs_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_ActivityClaimOrderJobs_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#ActivityClaimOrderJobs'
    public baboonTypeIdentifier() {
        return Result_ActivityClaimOrderJobs_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_ActivityClaimOrderJobs_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_ActivityClaimOrderJobs_UEBACodec())
    public static get instance(): Result_ActivityClaimOrderJobs_UEBACodec {
        return Result_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value
    }
}

export class Result_MassRetryPreview implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#MassRetryPreview' as const;
    private readonly _result: MassRetryPlan;

    constructor(result: MassRetryPlan) {
        this._result = result
    }

    public get result(): MassRetryPlan {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: MassRetryPlan}): Result_MassRetryPreview {
        return new Result_MassRetryPreview(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: MassRetryPlan}): Result_MassRetryPreview {
        return new Result_MassRetryPreview(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MassRetryPreview.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MassRetryPreview.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MassRetryPreview'
    public baboonTypeIdentifier() {
        return Result_MassRetryPreview.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_MassRetryPreview.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_MassRetryPreview.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_MassRetryPreview.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MassRetryPreview.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_MassRetryPreview_JsonCodec {
        return Result_MassRetryPreview_JsonCodec.instance
    }
    public static binCodec(): Result_MassRetryPreview_UEBACodec {
        return Result_MassRetryPreview_UEBACodec.instance
    }
}

export class Result_MassRetryPreview_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_MassRetryPreview): unknown {
        if (this !== Result_MassRetryPreview_JsonCodec.lazyInstance.value) {
          return Result_MassRetryPreview_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": MassRetryPlan_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_MassRetryPreview {
        if (this !== Result_MassRetryPreview_JsonCodec .lazyInstance.value) {
            return Result_MassRetryPreview_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_MassRetryPreview (
            MassRetryPlan_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MassRetryPreview_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MassRetryPreview_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MassRetryPreview'
    public baboonTypeIdentifier() {
        return Result_MassRetryPreview_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MassRetryPreview_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_MassRetryPreview_JsonCodec())
    public static get instance(): Result_MassRetryPreview_JsonCodec {
        return Result_MassRetryPreview_JsonCodec.lazyInstance.value
    }
}

export class Result_MassRetryPreview_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_MassRetryPreview, writer: BaboonBinWriter): void {
        if (this !== Result_MassRetryPreview_UEBACodec.lazyInstance.value) {
            Result_MassRetryPreview_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                MassRetryPlan_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            MassRetryPlan_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_MassRetryPreview {
        if (this !== Result_MassRetryPreview_UEBACodec .lazyInstance.value) {
            return Result_MassRetryPreview_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = MassRetryPlan_UEBACodec.instance.decode(ctx, reader);
        return new Result_MassRetryPreview(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MassRetryPreview_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MassRetryPreview_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MassRetryPreview'
    public baboonTypeIdentifier() {
        return Result_MassRetryPreview_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MassRetryPreview_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_MassRetryPreview_UEBACodec())
    public static get instance(): Result_MassRetryPreview_UEBACodec {
        return Result_MassRetryPreview_UEBACodec.lazyInstance.value
    }
}

export class Result_MassRetried implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Result]#MassRetried' as const;
    private readonly _result: MassRetryResult;

    constructor(result: MassRetryResult) {
        this._result = result
    }

    public get result(): MassRetryResult {
        return this._result;
    }

    public toJSON(): Record<string, unknown> {
        return {
            result: this._result
        };
    }

    public with(overrides: {result?: MassRetryResult}): Result_MassRetried {
        return new Result_MassRetried(
            'result' in overrides ? overrides.result! : this._result
        );
    }

    public static fromPlain(obj: {result: MassRetryResult}): Result_MassRetried {
        return new Result_MassRetried(
            obj.result
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MassRetried.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MassRetried.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MassRetried'
    public baboonTypeIdentifier() {
        return Result_MassRetried.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Result_MassRetried.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Result_MassRetried.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Result_MassRetried.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MassRetried.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Result_MassRetried_JsonCodec {
        return Result_MassRetried_JsonCodec.instance
    }
    public static binCodec(): Result_MassRetried_UEBACodec {
        return Result_MassRetried_UEBACodec.instance
    }
}

export class Result_MassRetried_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result_MassRetried): unknown {
        if (this !== Result_MassRetried_JsonCodec.lazyInstance.value) {
          return Result_MassRetried_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "result": MassRetryResult_JsonCodec.instance.encode(BaboonCodecContext.Default, value.result),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result_MassRetried {
        if (this !== Result_MassRetried_JsonCodec .lazyInstance.value) {
            return Result_MassRetried_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Result_MassRetried (
            MassRetryResult_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["result"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MassRetried_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MassRetried_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MassRetried'
    public baboonTypeIdentifier() {
        return Result_MassRetried_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MassRetried_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_MassRetried_JsonCodec())
    public static get instance(): Result_MassRetried_JsonCodec {
        return Result_MassRetried_JsonCodec.lazyInstance.value
    }
}

export class Result_MassRetried_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result_MassRetried, writer: BaboonBinWriter): void {
        if (this !== Result_MassRetried_UEBACodec.lazyInstance.value) {
            Result_MassRetried_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                MassRetryResult_UEBACodec.instance.encode(ctx, value.result, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            MassRetryResult_UEBACodec.instance.encode(ctx, value.result, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result_MassRetried {
        if (this !== Result_MassRetried_UEBACodec .lazyInstance.value) {
            return Result_MassRetried_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const result = MassRetryResult_UEBACodec.instance.decode(ctx, reader);
        return new Result_MassRetried(
            result,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_MassRetried_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_MassRetried_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Result]#MassRetried'
    public baboonTypeIdentifier() {
        return Result_MassRetried_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_MassRetried_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_MassRetried_UEBACodec())
    public static get instance(): Result_MassRetried_UEBACodec {
        return Result_MassRetried_UEBACodec.lazyInstance.value
    }
}


export class Result_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Result): unknown {
        if (this !== Result_JsonCodec.lazyInstance.value) {
          return Result_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Result_Hello) {
                return { "Hello": Result_Hello_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_HelloWithArchiveReader) {
                return { "HelloWithArchiveReader": Result_HelloWithArchiveReader_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Pong) {
                return { "Pong": Result_Pong_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Whoami) {
                return { "Whoami": Result_Whoami_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Search) {
                return { "Search": Result_Search_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Session) {
                return { "Session": Result_Session_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Chunks) {
                return { "Chunks": Result_Chunks_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Messages) {
                return { "Messages": Result_Messages_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_SessionMessageSearch) {
                return { "SessionMessageSearch": Result_SessionMessageSearch_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_MessageContext) {
                return { "MessageContext": Result_MessageContext_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Raw) {
                return { "Raw": Result_Raw_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Related) {
                return { "Related": Result_Related_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Facets) {
                return { "Facets": Result_Facets_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_CollectionStatus) {
                return { "CollectionStatus": Result_CollectionStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Status) {
                return { "Status": Result_Status_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Tokens) {
                return { "Tokens": Result_Tokens_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Token) {
                return { "Token": Result_Token_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Groups) {
                return { "Groups": Result_Groups_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Mutation) {
                return { "Mutation": Result_Mutation_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Error) {
                return { "Error": Result_Error_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Ping) {
                return { "Ping": Result_Ping_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Archive) {
                return { "Archive": Result_Archive_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_ArchiveSearch) {
                return { "ArchiveSearch": Result_ArchiveSearch_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Activity) {
                return { "Activity": Result_Activity_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_ActivityJobs) {
                return { "ActivityJobs": Result_ActivityJobs_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_LocatedMessage) {
                return { "LocatedMessage": Result_LocatedMessage_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_RetryFailedPreview) {
                return { "RetryFailedPreview": Result_RetryFailedPreview_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_RetryFailed) {
                return { "RetryFailed": Result_RetryFailed_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_ExpressionHints) {
                return { "ExpressionHints": Result_ExpressionHints_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_ModelUsage) {
                return { "ModelUsage": Result_ModelUsage_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_Passages) {
                return { "Passages": Result_Passages_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_PassageSpans) {
                return { "PassageSpans": Result_PassageSpans_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_OwnerReindexPreview) {
                return { "OwnerReindexPreview": Result_OwnerReindexPreview_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_OwnerReindexed) {
                return { "OwnerReindexed": Result_OwnerReindexed_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_ReindexStatus) {
                return { "ReindexStatus": Result_ReindexStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_McpTestTools) {
                return { "McpTestTools": Result_McpTestTools_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_McpTestRun) {
                return { "McpTestRun": Result_McpTestRun_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_ActivityClaimOrderSummary) {
                return { "ActivityClaimOrderSummary": Result_ActivityClaimOrderSummary_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_ActivityClaimOrderJobs) {
                return { "ActivityClaimOrderJobs": Result_ActivityClaimOrderJobs_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_MassRetryPreview) {
                return { "MassRetryPreview": Result_MassRetryPreview_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Result_MassRetried) {
                return { "MassRetried": Result_MassRetried_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Result {
        if (this !== Result_JsonCodec .lazyInstance.value) {
            return Result_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Hello": return Result_Hello_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "HelloWithArchiveReader": return Result_HelloWithArchiveReader_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Pong": return Result_Pong_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Whoami": return Result_Whoami_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Search": return Result_Search_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Session": return Result_Session_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Chunks": return Result_Chunks_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Messages": return Result_Messages_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "SessionMessageSearch": return Result_SessionMessageSearch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "MessageContext": return Result_MessageContext_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Raw": return Result_Raw_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Related": return Result_Related_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Facets": return Result_Facets_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "CollectionStatus": return Result_CollectionStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Status": return Result_Status_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Tokens": return Result_Tokens_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Token": return Result_Token_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Groups": return Result_Groups_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Mutation": return Result_Mutation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Error": return Result_Error_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Ping": return Result_Ping_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Archive": return Result_Archive_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ArchiveSearch": return Result_ArchiveSearch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Activity": return Result_Activity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityJobs": return Result_ActivityJobs_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "LocatedMessage": return Result_LocatedMessage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "RetryFailedPreview": return Result_RetryFailedPreview_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "RetryFailed": return Result_RetryFailed_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ExpressionHints": return Result_ExpressionHints_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ModelUsage": return Result_ModelUsage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Passages": return Result_Passages_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "PassageSpans": return Result_PassageSpans_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "OwnerReindexPreview": return Result_OwnerReindexPreview_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "OwnerReindexed": return Result_OwnerReindexed_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ReindexStatus": return Result_ReindexStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "McpTestTools": return Result_McpTestTools_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "McpTestRun": return Result_McpTestRun_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityClaimOrderSummary": return Result_ActivityClaimOrderSummary_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityClaimOrderJobs": return Result_ActivityClaimOrderJobs_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "MassRetryPreview": return Result_MassRetryPreview_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "MassRetried": return Result_MassRetried_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Result'
    public baboonTypeIdentifier() {
        return Result_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_JsonCodec())
    public static get instance(): Result_JsonCodec {
        return Result_JsonCodec.lazyInstance.value
    }
}

export class Result_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Result, writer: BaboonBinWriter): void {
        if (this !== Result_UEBACodec.lazyInstance.value) {
            Result_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Result_Hello) {
                BinTools.writeByte(writer, 0);
                Result_Hello_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_HelloWithArchiveReader) {
                BinTools.writeByte(writer, 1);
                Result_HelloWithArchiveReader_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Pong) {
                BinTools.writeByte(writer, 2);
                Result_Pong_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Whoami) {
                BinTools.writeByte(writer, 3);
                Result_Whoami_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Search) {
                BinTools.writeByte(writer, 4);
                Result_Search_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Session) {
                BinTools.writeByte(writer, 5);
                Result_Session_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Chunks) {
                BinTools.writeByte(writer, 6);
                Result_Chunks_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Messages) {
                BinTools.writeByte(writer, 7);
                Result_Messages_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_SessionMessageSearch) {
                BinTools.writeByte(writer, 8);
                Result_SessionMessageSearch_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_MessageContext) {
                BinTools.writeByte(writer, 9);
                Result_MessageContext_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Raw) {
                BinTools.writeByte(writer, 10);
                Result_Raw_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Related) {
                BinTools.writeByte(writer, 11);
                Result_Related_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Facets) {
                BinTools.writeByte(writer, 12);
                Result_Facets_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_CollectionStatus) {
                BinTools.writeByte(writer, 13);
                Result_CollectionStatus_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Status) {
                BinTools.writeByte(writer, 14);
                Result_Status_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Tokens) {
                BinTools.writeByte(writer, 15);
                Result_Tokens_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Token) {
                BinTools.writeByte(writer, 16);
                Result_Token_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Groups) {
                BinTools.writeByte(writer, 17);
                Result_Groups_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Mutation) {
                BinTools.writeByte(writer, 18);
                Result_Mutation_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Error) {
                BinTools.writeByte(writer, 19);
                Result_Error_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Ping) {
                BinTools.writeByte(writer, 20);
                Result_Ping_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Archive) {
                BinTools.writeByte(writer, 21);
                Result_Archive_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_ArchiveSearch) {
                BinTools.writeByte(writer, 22);
                Result_ArchiveSearch_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Activity) {
                BinTools.writeByte(writer, 23);
                Result_Activity_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_ActivityJobs) {
                BinTools.writeByte(writer, 24);
                Result_ActivityJobs_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_LocatedMessage) {
                BinTools.writeByte(writer, 25);
                Result_LocatedMessage_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_RetryFailedPreview) {
                BinTools.writeByte(writer, 26);
                Result_RetryFailedPreview_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_RetryFailed) {
                BinTools.writeByte(writer, 27);
                Result_RetryFailed_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_ExpressionHints) {
                BinTools.writeByte(writer, 28);
                Result_ExpressionHints_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_ModelUsage) {
                BinTools.writeByte(writer, 29);
                Result_ModelUsage_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_Passages) {
                BinTools.writeByte(writer, 30);
                Result_Passages_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_PassageSpans) {
                BinTools.writeByte(writer, 31);
                Result_PassageSpans_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_OwnerReindexPreview) {
                BinTools.writeByte(writer, 32);
                Result_OwnerReindexPreview_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_OwnerReindexed) {
                BinTools.writeByte(writer, 33);
                Result_OwnerReindexed_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_ReindexStatus) {
                BinTools.writeByte(writer, 34);
                Result_ReindexStatus_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_McpTestTools) {
                BinTools.writeByte(writer, 35);
                Result_McpTestTools_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_McpTestRun) {
                BinTools.writeByte(writer, 36);
                Result_McpTestRun_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_ActivityClaimOrderSummary) {
                BinTools.writeByte(writer, 37);
                Result_ActivityClaimOrderSummary_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_ActivityClaimOrderJobs) {
                BinTools.writeByte(writer, 38);
                Result_ActivityClaimOrderJobs_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_MassRetryPreview) {
                BinTools.writeByte(writer, 39);
                Result_MassRetryPreview_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Result_MassRetried) {
                BinTools.writeByte(writer, 40);
                Result_MassRetried_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Result {
        if (this !== Result_UEBACodec .lazyInstance.value) {
            return Result_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Result_Hello_UEBACodec.instance.decode(ctx, reader)
                case 1: return Result_HelloWithArchiveReader_UEBACodec.instance.decode(ctx, reader)
                case 2: return Result_Pong_UEBACodec.instance.decode(ctx, reader)
                case 3: return Result_Whoami_UEBACodec.instance.decode(ctx, reader)
                case 4: return Result_Search_UEBACodec.instance.decode(ctx, reader)
                case 5: return Result_Session_UEBACodec.instance.decode(ctx, reader)
                case 6: return Result_Chunks_UEBACodec.instance.decode(ctx, reader)
                case 7: return Result_Messages_UEBACodec.instance.decode(ctx, reader)
                case 8: return Result_SessionMessageSearch_UEBACodec.instance.decode(ctx, reader)
                case 9: return Result_MessageContext_UEBACodec.instance.decode(ctx, reader)
                case 10: return Result_Raw_UEBACodec.instance.decode(ctx, reader)
                case 11: return Result_Related_UEBACodec.instance.decode(ctx, reader)
                case 12: return Result_Facets_UEBACodec.instance.decode(ctx, reader)
                case 13: return Result_CollectionStatus_UEBACodec.instance.decode(ctx, reader)
                case 14: return Result_Status_UEBACodec.instance.decode(ctx, reader)
                case 15: return Result_Tokens_UEBACodec.instance.decode(ctx, reader)
                case 16: return Result_Token_UEBACodec.instance.decode(ctx, reader)
                case 17: return Result_Groups_UEBACodec.instance.decode(ctx, reader)
                case 18: return Result_Mutation_UEBACodec.instance.decode(ctx, reader)
                case 19: return Result_Error_UEBACodec.instance.decode(ctx, reader)
                case 20: return Result_Ping_UEBACodec.instance.decode(ctx, reader)
                case 21: return Result_Archive_UEBACodec.instance.decode(ctx, reader)
                case 22: return Result_ArchiveSearch_UEBACodec.instance.decode(ctx, reader)
                case 23: return Result_Activity_UEBACodec.instance.decode(ctx, reader)
                case 24: return Result_ActivityJobs_UEBACodec.instance.decode(ctx, reader)
                case 25: return Result_LocatedMessage_UEBACodec.instance.decode(ctx, reader)
                case 26: return Result_RetryFailedPreview_UEBACodec.instance.decode(ctx, reader)
                case 27: return Result_RetryFailed_UEBACodec.instance.decode(ctx, reader)
                case 28: return Result_ExpressionHints_UEBACodec.instance.decode(ctx, reader)
                case 29: return Result_ModelUsage_UEBACodec.instance.decode(ctx, reader)
                case 30: return Result_Passages_UEBACodec.instance.decode(ctx, reader)
                case 31: return Result_PassageSpans_UEBACodec.instance.decode(ctx, reader)
                case 32: return Result_OwnerReindexPreview_UEBACodec.instance.decode(ctx, reader)
                case 33: return Result_OwnerReindexed_UEBACodec.instance.decode(ctx, reader)
                case 34: return Result_ReindexStatus_UEBACodec.instance.decode(ctx, reader)
                case 35: return Result_McpTestTools_UEBACodec.instance.decode(ctx, reader)
                case 36: return Result_McpTestRun_UEBACodec.instance.decode(ctx, reader)
                case 37: return Result_ActivityClaimOrderSummary_UEBACodec.instance.decode(ctx, reader)
                case 38: return Result_ActivityClaimOrderJobs_UEBACodec.instance.decode(ctx, reader)
                case 39: return Result_MassRetryPreview_UEBACodec.instance.decode(ctx, reader)
                case 40: return Result_MassRetried_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Result_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Result_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Result'
    public baboonTypeIdentifier() {
        return Result_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Result'
    public baboonAdtTypeIdentifier() {
        return Result_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Result_UEBACodec())
    public static get instance(): Result_UEBACodec {
        return Result_UEBACodec.lazyInstance.value
    }
}