import {type BaboonAdtMemberMeta, type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityClaimOrderJobsQuery, ActivityClaimOrderJobsQuery_JsonCodec, ActivityClaimOrderJobsQuery_UEBACodec} from './ActivityClaimOrderJobsQuery.js'
import {ActivityJobsQuery, ActivityJobsQuery_JsonCodec, ActivityJobsQuery_UEBACodec} from './ActivityJobsQuery.js'
import {ActivityQuery, ActivityQuery_JsonCodec, ActivityQuery_UEBACodec} from './ActivityQuery.js'
import {ArchiveQuery, ArchiveQuery_JsonCodec, ArchiveQuery_UEBACodec} from './ArchiveQuery.js'
import {ContentView, ContentView_JsonCodec, ContentView_UEBACodec} from './ContentView.js'
import {ExpressionHintQuery, ExpressionHintQuery_JsonCodec, ExpressionHintQuery_UEBACodec} from './ExpressionHintQuery.js'
import {Scope, Scope_JsonCodec, Scope_UEBACodec} from './Scope.js'
import {SearchFilter, SearchFilter_JsonCodec, SearchFilter_UEBACodec} from './SearchFilter.js'
import {SearchQuery, SearchQuery_JsonCodec, SearchQuery_UEBACodec} from './SearchQuery.js'
import {SearchScope, SearchScope_JsonCodec, SearchScope_UEBACodec} from './SearchScope.js'
import {Span, Span_JsonCodec, Span_UEBACodec} from './Span.js'

export type Operation = Operation_Hello | Operation_Ping | Operation_Pong | Operation_Whoami | Operation_Search | Operation_GetSession | Operation_GetChunks | Operation_GetMessages | Operation_SearchSessionMessages | Operation_ReadMessageContext | Operation_GetRaw | Operation_Related | Operation_Facets | Operation_CollectionStatus | Operation_IngestStatus | Operation_RetryJob | Operation_ListTokens | Operation_MintToken | Operation_RevokeToken | Operation_ListGroups | Operation_CreateGroup | Operation_Invite | Operation_AcceptInvite | Operation_RemoveMember | Operation_LeaveGroup | Operation_DeleteGroup | Operation_Receipt | Operation_Purge | Operation_Logout | Operation_Archive | Operation_ArchiveSearch | Operation_Activity | Operation_ActivityJobs | Operation_LocateMessage | Operation_PreviewRetryFailed | Operation_ApplyRetryFailed | Operation_ExpressionHints | Operation_ModelUsage | Operation_GetPassages | Operation_GetPassageSpans | Operation_PreviewOwnerReindex | Operation_ApplyOwnerReindex | Operation_GetReindexStatus | Operation_McpTestTools | Operation_StartMcpTest | Operation_ReadMcpTest | Operation_CancelMcpTest | Operation_ActivityClaimOrderSummary | Operation_ActivityClaimOrderJobs | Operation_ScopedSearch | Operation_ScopedFacets | Operation_PreviewMassRetry | Operation_ApplyMassRetry

export const Operation = {
    BaboonDomainVersion: '1.9.0',
    BaboonDomainIdentifier: 'chronicle.api',
    BaboonTypeIdentifier: 'chronicle.api/:#Operation',
    BaboonSameInVersions: ["1.9.0"],
    BaboonForwardReadable: { "1.9.0": "identical" } as { readonly [version: string]: string },
    BaboonMinReaderVersions: { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" } as { readonly [tier: string]: string },
    BaboonAdtTypeIdentifier: 'chronicle.api/:#Operation',
    jsonCodec(): Operation_JsonCodec {
        return Operation_JsonCodec.instance
    },
    binCodec(): Operation_UEBACodec {
        return Operation_UEBACodec.instance
    }
} as const

export class Operation_Hello implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Hello' as const;
    private readonly _versions: Array<string>;

    constructor(versions: Array<string>) {
        this._versions = versions
    }

    public get versions(): Array<string> {
        return this._versions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            versions: this._versions
        };
    }

    public with(overrides: {versions?: Array<string>}): Operation_Hello {
        return new Operation_Hello(
            'versions' in overrides ? overrides.versions! : this._versions
        );
    }

    public static fromPlain(obj: {versions: Array<string>}): Operation_Hello {
        return new Operation_Hello(
            obj.versions
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Hello.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Hello.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Hello'
    public baboonTypeIdentifier() {
        return Operation_Hello.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Hello.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Hello.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Hello.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Hello.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Hello_JsonCodec {
        return Operation_Hello_JsonCodec.instance
    }
    public static binCodec(): Operation_Hello_UEBACodec {
        return Operation_Hello_UEBACodec.instance
    }
}

export class Operation_Hello_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Hello): unknown {
        if (this !== Operation_Hello_JsonCodec.lazyInstance.value) {
          return Operation_Hello_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "versions": Array.from(value.versions),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Hello {
        if (this !== Operation_Hello_JsonCodec .lazyInstance.value) {
            return Operation_Hello_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Hello (
            (obj["versions"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Hello_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Hello_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Hello'
    public baboonTypeIdentifier() {
        return Operation_Hello_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Hello_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Hello_JsonCodec())
    public static get instance(): Operation_Hello_JsonCodec {
        return Operation_Hello_JsonCodec.lazyInstance.value
    }
}

export class Operation_Hello_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Hello, writer: BaboonBinWriter): void {
        if (this !== Operation_Hello_UEBACodec.lazyInstance.value) {
            Operation_Hello_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.versions).length);
            for (const item of value.versions) {
                BinTools.writeString(buffer, item);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.versions).length);
            for (const item of value.versions) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Hello {
        if (this !== Operation_Hello_UEBACodec .lazyInstance.value) {
            return Operation_Hello_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const versions = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new Operation_Hello(
            versions,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Hello_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Hello_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Hello'
    public baboonTypeIdentifier() {
        return Operation_Hello_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Hello_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Hello_UEBACodec())
    public static get instance(): Operation_Hello_UEBACodec {
        return Operation_Hello_UEBACodec.lazyInstance.value
    }
}

export class Operation_Ping implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Ping' as const;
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

    public with(overrides: {nonce?: string}): Operation_Ping {
        return new Operation_Ping(
            'nonce' in overrides ? overrides.nonce! : this._nonce
        );
    }

    public static fromPlain(obj: {nonce: string}): Operation_Ping {
        return new Operation_Ping(
            obj.nonce
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Ping.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Ping.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Ping'
    public baboonTypeIdentifier() {
        return Operation_Ping.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Ping.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Ping.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Ping.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Ping.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Ping_JsonCodec {
        return Operation_Ping_JsonCodec.instance
    }
    public static binCodec(): Operation_Ping_UEBACodec {
        return Operation_Ping_UEBACodec.instance
    }
}

export class Operation_Ping_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Ping): unknown {
        if (this !== Operation_Ping_JsonCodec.lazyInstance.value) {
          return Operation_Ping_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "nonce": value.nonce,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Ping {
        if (this !== Operation_Ping_JsonCodec .lazyInstance.value) {
            return Operation_Ping_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Ping (
            obj["nonce"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Ping_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Ping_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Ping'
    public baboonTypeIdentifier() {
        return Operation_Ping_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Ping_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Ping_JsonCodec())
    public static get instance(): Operation_Ping_JsonCodec {
        return Operation_Ping_JsonCodec.lazyInstance.value
    }
}

export class Operation_Ping_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Ping, writer: BaboonBinWriter): void {
        if (this !== Operation_Ping_UEBACodec.lazyInstance.value) {
            Operation_Ping_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Ping {
        if (this !== Operation_Ping_UEBACodec .lazyInstance.value) {
            return Operation_Ping_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const nonce = BinTools.readString(reader);
        return new Operation_Ping(
            nonce,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Ping_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Ping_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Ping'
    public baboonTypeIdentifier() {
        return Operation_Ping_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Ping_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Ping_UEBACodec())
    public static get instance(): Operation_Ping_UEBACodec {
        return Operation_Ping_UEBACodec.lazyInstance.value
    }
}

export class Operation_Pong implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Pong' as const;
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

    public with(overrides: {nonce?: string}): Operation_Pong {
        return new Operation_Pong(
            'nonce' in overrides ? overrides.nonce! : this._nonce
        );
    }

    public static fromPlain(obj: {nonce: string}): Operation_Pong {
        return new Operation_Pong(
            obj.nonce
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Pong.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Pong.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Pong'
    public baboonTypeIdentifier() {
        return Operation_Pong.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Pong.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Pong.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Pong.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Pong.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Pong_JsonCodec {
        return Operation_Pong_JsonCodec.instance
    }
    public static binCodec(): Operation_Pong_UEBACodec {
        return Operation_Pong_UEBACodec.instance
    }
}

export class Operation_Pong_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Pong): unknown {
        if (this !== Operation_Pong_JsonCodec.lazyInstance.value) {
          return Operation_Pong_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "nonce": value.nonce,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Pong {
        if (this !== Operation_Pong_JsonCodec .lazyInstance.value) {
            return Operation_Pong_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Pong (
            obj["nonce"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Pong_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Pong_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Pong'
    public baboonTypeIdentifier() {
        return Operation_Pong_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Pong_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Pong_JsonCodec())
    public static get instance(): Operation_Pong_JsonCodec {
        return Operation_Pong_JsonCodec.lazyInstance.value
    }
}

export class Operation_Pong_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Pong, writer: BaboonBinWriter): void {
        if (this !== Operation_Pong_UEBACodec.lazyInstance.value) {
            Operation_Pong_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Pong {
        if (this !== Operation_Pong_UEBACodec .lazyInstance.value) {
            return Operation_Pong_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const nonce = BinTools.readString(reader);
        return new Operation_Pong(
            nonce,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Pong_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Pong_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Pong'
    public baboonTypeIdentifier() {
        return Operation_Pong_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Pong_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Pong_UEBACodec())
    public static get instance(): Operation_Pong_UEBACodec {
        return Operation_Pong_UEBACodec.lazyInstance.value
    }
}

export class Operation_Whoami implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Whoami' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_Whoami {
        return new Operation_Whoami(
            
        );
    }

    public static fromPlain(obj: {}): Operation_Whoami {
        return new Operation_Whoami(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Whoami.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Whoami.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Whoami'
    public baboonTypeIdentifier() {
        return Operation_Whoami.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Whoami.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Whoami.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Whoami.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Whoami.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Whoami_JsonCodec {
        return Operation_Whoami_JsonCodec.instance
    }
    public static binCodec(): Operation_Whoami_UEBACodec {
        return Operation_Whoami_UEBACodec.instance
    }
}

export class Operation_Whoami_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Whoami): unknown {
        if (this !== Operation_Whoami_JsonCodec.lazyInstance.value) {
          return Operation_Whoami_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Whoami {
        if (this !== Operation_Whoami_JsonCodec .lazyInstance.value) {
            return Operation_Whoami_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Whoami (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Whoami_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Whoami_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Whoami'
    public baboonTypeIdentifier() {
        return Operation_Whoami_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Whoami_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Whoami_JsonCodec())
    public static get instance(): Operation_Whoami_JsonCodec {
        return Operation_Whoami_JsonCodec.lazyInstance.value
    }
}

export class Operation_Whoami_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Whoami, writer: BaboonBinWriter): void {
        if (this !== Operation_Whoami_UEBACodec.lazyInstance.value) {
            Operation_Whoami_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Whoami {
        if (this !== Operation_Whoami_UEBACodec .lazyInstance.value) {
            return Operation_Whoami_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_Whoami(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Whoami_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Whoami_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Whoami'
    public baboonTypeIdentifier() {
        return Operation_Whoami_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Whoami_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Whoami_UEBACodec())
    public static get instance(): Operation_Whoami_UEBACodec {
        return Operation_Whoami_UEBACodec.lazyInstance.value
    }
}

export class Operation_Search implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Search' as const;
    private readonly _query: SearchQuery;

    constructor(query: SearchQuery) {
        this._query = query
    }

    public get query(): SearchQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: SearchQuery}): Operation_Search {
        return new Operation_Search(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: SearchQuery}): Operation_Search {
        return new Operation_Search(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Search.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Search.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Search'
    public baboonTypeIdentifier() {
        return Operation_Search.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Search.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Search.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Search.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Search.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Search_JsonCodec {
        return Operation_Search_JsonCodec.instance
    }
    public static binCodec(): Operation_Search_UEBACodec {
        return Operation_Search_UEBACodec.instance
    }
}

export class Operation_Search_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Search): unknown {
        if (this !== Operation_Search_JsonCodec.lazyInstance.value) {
          return Operation_Search_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": SearchQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Search {
        if (this !== Operation_Search_JsonCodec .lazyInstance.value) {
            return Operation_Search_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Search (
            SearchQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Search_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Search_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Search'
    public baboonTypeIdentifier() {
        return Operation_Search_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Search_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Search_JsonCodec())
    public static get instance(): Operation_Search_JsonCodec {
        return Operation_Search_JsonCodec.lazyInstance.value
    }
}

export class Operation_Search_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Search, writer: BaboonBinWriter): void {
        if (this !== Operation_Search_UEBACodec.lazyInstance.value) {
            Operation_Search_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SearchQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SearchQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Search {
        if (this !== Operation_Search_UEBACodec .lazyInstance.value) {
            return Operation_Search_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = SearchQuery_UEBACodec.instance.decode(ctx, reader);
        return new Operation_Search(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Search_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Search_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Search'
    public baboonTypeIdentifier() {
        return Operation_Search_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Search_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Search_UEBACodec())
    public static get instance(): Operation_Search_UEBACodec {
        return Operation_Search_UEBACodec.lazyInstance.value
    }
}

export class Operation_GetSession implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#GetSession' as const;
    private readonly _sessionId: string;
    private readonly _view: ContentView | undefined;

    constructor(sessionId: string, view: ContentView | undefined) {
        this._sessionId = sessionId
        this._view = view
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get view(): ContentView | undefined {
        return this._view;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            view: this._view !== undefined ? this._view : undefined
        };
    }

    public with(overrides: {sessionId?: string; view?: ContentView | undefined}): Operation_GetSession {
        return new Operation_GetSession(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'view' in overrides ? overrides.view! : this._view
        );
    }

    public static fromPlain(obj: {sessionId: string; view: ContentView | undefined}): Operation_GetSession {
        return new Operation_GetSession(
            obj.sessionId,
            obj.view
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetSession.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetSession.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetSession'
    public baboonTypeIdentifier() {
        return Operation_GetSession.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_GetSession.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_GetSession.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_GetSession.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetSession.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_GetSession_JsonCodec {
        return Operation_GetSession_JsonCodec.instance
    }
    public static binCodec(): Operation_GetSession_UEBACodec {
        return Operation_GetSession_UEBACodec.instance
    }
}

export class Operation_GetSession_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetSession): unknown {
        if (this !== Operation_GetSession_JsonCodec.lazyInstance.value) {
          return Operation_GetSession_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "view": value.view === undefined ? null : ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_GetSession {
        if (this !== Operation_GetSession_JsonCodec .lazyInstance.value) {
            return Operation_GetSession_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_GetSession (
            obj["sessionId"] as string,
            obj["view"] === undefined || obj["view"] === null ? undefined : obj["view"] === undefined || obj["view"] === null ? undefined : ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetSession_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetSession_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetSession'
    public baboonTypeIdentifier() {
        return Operation_GetSession_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetSession_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetSession_JsonCodec())
    public static get instance(): Operation_GetSession_JsonCodec {
        return Operation_GetSession_JsonCodec.lazyInstance.value
    }
}

export class Operation_GetSession_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetSession, writer: BaboonBinWriter): void {
        if (this !== Operation_GetSession_UEBACodec.lazyInstance.value) {
            Operation_GetSession_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.view === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            if (value.view === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_GetSession {
        if (this !== Operation_GetSession_UEBACodec .lazyInstance.value) {
            return Operation_GetSession_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const view = (!BinTools.readBool(reader) ? undefined : ContentView_UEBACodec.instance.decode(ctx, reader));
        return new Operation_GetSession(
            sessionId,
            view,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetSession_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetSession_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetSession'
    public baboonTypeIdentifier() {
        return Operation_GetSession_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetSession_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetSession_UEBACodec())
    public static get instance(): Operation_GetSession_UEBACodec {
        return Operation_GetSession_UEBACodec.lazyInstance.value
    }
}

export class Operation_GetChunks implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#GetChunks' as const;
    private readonly _sessionId: string;
    private readonly _offset: number;
    private readonly _limit: number;
    private readonly _view: ContentView | undefined;

    constructor(sessionId: string, offset: number, limit: number, view: ContentView | undefined) {
        this._sessionId = sessionId
        this._offset = offset
        this._limit = limit
        this._view = view
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get offset(): number {
        return this._offset;
    }
    public get limit(): number {
        return this._limit;
    }
    public get view(): ContentView | undefined {
        return this._view;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            offset: this._offset,
            limit: this._limit,
            view: this._view !== undefined ? this._view : undefined
        };
    }

    public with(overrides: {sessionId?: string; offset?: number; limit?: number; view?: ContentView | undefined}): Operation_GetChunks {
        return new Operation_GetChunks(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit,
            'view' in overrides ? overrides.view! : this._view
        );
    }

    public static fromPlain(obj: {sessionId: string; offset: number; limit: number; view: ContentView | undefined}): Operation_GetChunks {
        return new Operation_GetChunks(
            obj.sessionId,
            obj.offset,
            obj.limit,
            obj.view
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetChunks.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetChunks.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetChunks'
    public baboonTypeIdentifier() {
        return Operation_GetChunks.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_GetChunks.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_GetChunks.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_GetChunks.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetChunks.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_GetChunks_JsonCodec {
        return Operation_GetChunks_JsonCodec.instance
    }
    public static binCodec(): Operation_GetChunks_UEBACodec {
        return Operation_GetChunks_UEBACodec.instance
    }
}

export class Operation_GetChunks_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetChunks): unknown {
        if (this !== Operation_GetChunks_JsonCodec.lazyInstance.value) {
          return Operation_GetChunks_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "offset": value.offset,
            "limit": value.limit,
            "view": value.view === undefined ? null : ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_GetChunks {
        if (this !== Operation_GetChunks_JsonCodec .lazyInstance.value) {
            return Operation_GetChunks_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_GetChunks (
            obj["sessionId"] as string,
            BaboonJsonDecode.i32(obj["offset"]),
            BaboonJsonDecode.i32(obj["limit"]),
            obj["view"] === undefined || obj["view"] === null ? undefined : obj["view"] === undefined || obj["view"] === null ? undefined : ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetChunks_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetChunks_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetChunks'
    public baboonTypeIdentifier() {
        return Operation_GetChunks_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetChunks_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetChunks_JsonCodec())
    public static get instance(): Operation_GetChunks_JsonCodec {
        return Operation_GetChunks_JsonCodec.lazyInstance.value
    }
}

export class Operation_GetChunks_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetChunks, writer: BaboonBinWriter): void {
        if (this !== Operation_GetChunks_UEBACodec.lazyInstance.value) {
            Operation_GetChunks_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.view === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeI32(writer, value.offset);
            BinTools.writeI32(writer, value.limit);
            if (value.view === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_GetChunks {
        if (this !== Operation_GetChunks_UEBACodec .lazyInstance.value) {
            return Operation_GetChunks_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const offset = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        const view = (!BinTools.readBool(reader) ? undefined : ContentView_UEBACodec.instance.decode(ctx, reader));
        return new Operation_GetChunks(
            sessionId,
            offset,
            limit,
            view,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetChunks_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetChunks_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetChunks'
    public baboonTypeIdentifier() {
        return Operation_GetChunks_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetChunks_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetChunks_UEBACodec())
    public static get instance(): Operation_GetChunks_UEBACodec {
        return Operation_GetChunks_UEBACodec.lazyInstance.value
    }
}

export class Operation_GetMessages implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#GetMessages' as const;
    private readonly _sessionId: string;
    private readonly _offset: number;
    private readonly _limit: number;
    private readonly _view: ContentView | undefined;

    constructor(sessionId: string, offset: number, limit: number, view: ContentView | undefined) {
        this._sessionId = sessionId
        this._offset = offset
        this._limit = limit
        this._view = view
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get offset(): number {
        return this._offset;
    }
    public get limit(): number {
        return this._limit;
    }
    public get view(): ContentView | undefined {
        return this._view;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            offset: this._offset,
            limit: this._limit,
            view: this._view !== undefined ? this._view : undefined
        };
    }

    public with(overrides: {sessionId?: string; offset?: number; limit?: number; view?: ContentView | undefined}): Operation_GetMessages {
        return new Operation_GetMessages(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit,
            'view' in overrides ? overrides.view! : this._view
        );
    }

    public static fromPlain(obj: {sessionId: string; offset: number; limit: number; view: ContentView | undefined}): Operation_GetMessages {
        return new Operation_GetMessages(
            obj.sessionId,
            obj.offset,
            obj.limit,
            obj.view
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetMessages.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetMessages.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetMessages'
    public baboonTypeIdentifier() {
        return Operation_GetMessages.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_GetMessages.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_GetMessages.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_GetMessages.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetMessages.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_GetMessages_JsonCodec {
        return Operation_GetMessages_JsonCodec.instance
    }
    public static binCodec(): Operation_GetMessages_UEBACodec {
        return Operation_GetMessages_UEBACodec.instance
    }
}

export class Operation_GetMessages_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetMessages): unknown {
        if (this !== Operation_GetMessages_JsonCodec.lazyInstance.value) {
          return Operation_GetMessages_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "offset": value.offset,
            "limit": value.limit,
            "view": value.view === undefined ? null : ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_GetMessages {
        if (this !== Operation_GetMessages_JsonCodec .lazyInstance.value) {
            return Operation_GetMessages_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_GetMessages (
            obj["sessionId"] as string,
            BaboonJsonDecode.i32(obj["offset"]),
            BaboonJsonDecode.i32(obj["limit"]),
            obj["view"] === undefined || obj["view"] === null ? undefined : obj["view"] === undefined || obj["view"] === null ? undefined : ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetMessages_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetMessages_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetMessages'
    public baboonTypeIdentifier() {
        return Operation_GetMessages_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetMessages_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetMessages_JsonCodec())
    public static get instance(): Operation_GetMessages_JsonCodec {
        return Operation_GetMessages_JsonCodec.lazyInstance.value
    }
}

export class Operation_GetMessages_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetMessages, writer: BaboonBinWriter): void {
        if (this !== Operation_GetMessages_UEBACodec.lazyInstance.value) {
            Operation_GetMessages_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.view === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeI32(writer, value.offset);
            BinTools.writeI32(writer, value.limit);
            if (value.view === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_GetMessages {
        if (this !== Operation_GetMessages_UEBACodec .lazyInstance.value) {
            return Operation_GetMessages_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const offset = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        const view = (!BinTools.readBool(reader) ? undefined : ContentView_UEBACodec.instance.decode(ctx, reader));
        return new Operation_GetMessages(
            sessionId,
            offset,
            limit,
            view,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetMessages_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetMessages_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetMessages'
    public baboonTypeIdentifier() {
        return Operation_GetMessages_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetMessages_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetMessages_UEBACodec())
    public static get instance(): Operation_GetMessages_UEBACodec {
        return Operation_GetMessages_UEBACodec.lazyInstance.value
    }
}

export class Operation_SearchSessionMessages implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#SearchSessionMessages' as const;
    private readonly _sessionId: string;
    private readonly _view: ContentView;
    private readonly _literal: string;
    private readonly _cursor: string | undefined;
    private readonly _limit: number;

    constructor(sessionId: string, view: ContentView, literal: string, cursor: string | undefined, limit: number) {
        this._sessionId = sessionId
        this._view = view
        this._literal = literal
        this._cursor = cursor
        this._limit = limit
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get view(): ContentView {
        return this._view;
    }
    public get literal(): string {
        return this._literal;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            view: this._view,
            literal: this._literal,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            limit: this._limit
        };
    }

    public with(overrides: {sessionId?: string; view?: ContentView; literal?: string; cursor?: string | undefined; limit?: number}): Operation_SearchSessionMessages {
        return new Operation_SearchSessionMessages(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'view' in overrides ? overrides.view! : this._view,
            'literal' in overrides ? overrides.literal! : this._literal,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {sessionId: string; view: ContentView; literal: string; cursor: string | undefined; limit: number}): Operation_SearchSessionMessages {
        return new Operation_SearchSessionMessages(
            obj.sessionId,
            obj.view,
            obj.literal,
            obj.cursor,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_SearchSessionMessages.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_SearchSessionMessages.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#SearchSessionMessages'
    public baboonTypeIdentifier() {
        return Operation_SearchSessionMessages.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_SearchSessionMessages.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_SearchSessionMessages.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_SearchSessionMessages.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_SearchSessionMessages.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_SearchSessionMessages_JsonCodec {
        return Operation_SearchSessionMessages_JsonCodec.instance
    }
    public static binCodec(): Operation_SearchSessionMessages_UEBACodec {
        return Operation_SearchSessionMessages_UEBACodec.instance
    }
}

export class Operation_SearchSessionMessages_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_SearchSessionMessages): unknown {
        if (this !== Operation_SearchSessionMessages_JsonCodec.lazyInstance.value) {
          return Operation_SearchSessionMessages_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "literal": value.literal,
            "cursor": value.cursor === undefined ? null : value.cursor,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_SearchSessionMessages {
        if (this !== Operation_SearchSessionMessages_JsonCodec .lazyInstance.value) {
            return Operation_SearchSessionMessages_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_SearchSessionMessages (
            obj["sessionId"] as string,
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            obj["literal"] as string,
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_SearchSessionMessages_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_SearchSessionMessages_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#SearchSessionMessages'
    public baboonTypeIdentifier() {
        return Operation_SearchSessionMessages_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_SearchSessionMessages_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_SearchSessionMessages_JsonCodec())
    public static get instance(): Operation_SearchSessionMessages_JsonCodec {
        return Operation_SearchSessionMessages_JsonCodec.lazyInstance.value
    }
}

export class Operation_SearchSessionMessages_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_SearchSessionMessages, writer: BaboonBinWriter): void {
        if (this !== Operation_SearchSessionMessages_UEBACodec.lazyInstance.value) {
            Operation_SearchSessionMessages_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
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
                BinTools.writeString(buffer, value.literal);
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
                if (value.cursor === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.cursor);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeString(writer, value.literal);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_SearchSessionMessages {
        if (this !== Operation_SearchSessionMessages_UEBACodec .lazyInstance.value) {
            return Operation_SearchSessionMessages_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const literal = BinTools.readString(reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = BinTools.readI32(reader);
        return new Operation_SearchSessionMessages(
            sessionId,
            view,
            literal,
            cursor,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_SearchSessionMessages_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_SearchSessionMessages_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#SearchSessionMessages'
    public baboonTypeIdentifier() {
        return Operation_SearchSessionMessages_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_SearchSessionMessages_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_SearchSessionMessages_UEBACodec())
    public static get instance(): Operation_SearchSessionMessages_UEBACodec {
        return Operation_SearchSessionMessages_UEBACodec.lazyInstance.value
    }
}

export class Operation_ReadMessageContext implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ReadMessageContext' as const;
    private readonly _sessionId: string;
    private readonly _view: ContentView;
    private readonly _anchor: Span;
    private readonly _beforeBytes: number;
    private readonly _afterBytes: number;

    constructor(sessionId: string, view: ContentView, anchor: Span, beforeBytes: number, afterBytes: number) {
        this._sessionId = sessionId
        this._view = view
        this._anchor = anchor
        this._beforeBytes = beforeBytes
        this._afterBytes = afterBytes
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get view(): ContentView {
        return this._view;
    }
    public get anchor(): Span {
        return this._anchor;
    }
    public get beforeBytes(): number {
        return this._beforeBytes;
    }
    public get afterBytes(): number {
        return this._afterBytes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            view: this._view,
            anchor: this._anchor,
            beforeBytes: this._beforeBytes,
            afterBytes: this._afterBytes
        };
    }

    public with(overrides: {sessionId?: string; view?: ContentView; anchor?: Span; beforeBytes?: number; afterBytes?: number}): Operation_ReadMessageContext {
        return new Operation_ReadMessageContext(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'view' in overrides ? overrides.view! : this._view,
            'anchor' in overrides ? overrides.anchor! : this._anchor,
            'beforeBytes' in overrides ? overrides.beforeBytes! : this._beforeBytes,
            'afterBytes' in overrides ? overrides.afterBytes! : this._afterBytes
        );
    }

    public static fromPlain(obj: {sessionId: string; view: ContentView; anchor: Span; beforeBytes: number; afterBytes: number}): Operation_ReadMessageContext {
        return new Operation_ReadMessageContext(
            obj.sessionId,
            obj.view,
            obj.anchor,
            obj.beforeBytes,
            obj.afterBytes
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ReadMessageContext.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ReadMessageContext.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ReadMessageContext'
    public baboonTypeIdentifier() {
        return Operation_ReadMessageContext.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ReadMessageContext.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ReadMessageContext.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ReadMessageContext.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ReadMessageContext.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ReadMessageContext_JsonCodec {
        return Operation_ReadMessageContext_JsonCodec.instance
    }
    public static binCodec(): Operation_ReadMessageContext_UEBACodec {
        return Operation_ReadMessageContext_UEBACodec.instance
    }
}

export class Operation_ReadMessageContext_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ReadMessageContext): unknown {
        if (this !== Operation_ReadMessageContext_JsonCodec.lazyInstance.value) {
          return Operation_ReadMessageContext_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "anchor": Span_JsonCodec.instance.encode(BaboonCodecContext.Default, value.anchor),
            "beforeBytes": value.beforeBytes,
            "afterBytes": value.afterBytes,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ReadMessageContext {
        if (this !== Operation_ReadMessageContext_JsonCodec .lazyInstance.value) {
            return Operation_ReadMessageContext_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ReadMessageContext (
            obj["sessionId"] as string,
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            Span_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["anchor"]),
            BaboonJsonDecode.i32(obj["beforeBytes"]),
            BaboonJsonDecode.i32(obj["afterBytes"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ReadMessageContext_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ReadMessageContext_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ReadMessageContext'
    public baboonTypeIdentifier() {
        return Operation_ReadMessageContext_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ReadMessageContext_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ReadMessageContext_JsonCodec())
    public static get instance(): Operation_ReadMessageContext_JsonCodec {
        return Operation_ReadMessageContext_JsonCodec.lazyInstance.value
    }
}

export class Operation_ReadMessageContext_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ReadMessageContext, writer: BaboonBinWriter): void {
        if (this !== Operation_ReadMessageContext_UEBACodec.lazyInstance.value) {
            Operation_ReadMessageContext_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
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
                Span_UEBACodec.instance.encode(ctx, value.anchor, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.beforeBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.afterBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            Span_UEBACodec.instance.encode(ctx, value.anchor, writer);
            BinTools.writeI32(writer, value.beforeBytes);
            BinTools.writeI32(writer, value.afterBytes);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ReadMessageContext {
        if (this !== Operation_ReadMessageContext_UEBACodec .lazyInstance.value) {
            return Operation_ReadMessageContext_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const anchor = Span_UEBACodec.instance.decode(ctx, reader);
        const beforeBytes = BinTools.readI32(reader);
        const afterBytes = BinTools.readI32(reader);
        return new Operation_ReadMessageContext(
            sessionId,
            view,
            anchor,
            beforeBytes,
            afterBytes,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ReadMessageContext_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ReadMessageContext_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ReadMessageContext'
    public baboonTypeIdentifier() {
        return Operation_ReadMessageContext_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ReadMessageContext_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ReadMessageContext_UEBACodec())
    public static get instance(): Operation_ReadMessageContext_UEBACodec {
        return Operation_ReadMessageContext_UEBACodec.lazyInstance.value
    }
}

export class Operation_GetRaw implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#GetRaw' as const;
    private readonly _sessionId: string;
    private readonly _revision: number | undefined;

    constructor(sessionId: string, revision: number | undefined) {
        this._sessionId = sessionId
        this._revision = revision
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get revision(): number | undefined {
        return this._revision;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            revision: this._revision !== undefined ? this._revision : undefined
        };
    }

    public with(overrides: {sessionId?: string; revision?: number | undefined}): Operation_GetRaw {
        return new Operation_GetRaw(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'revision' in overrides ? overrides.revision! : this._revision
        );
    }

    public static fromPlain(obj: {sessionId: string; revision: number | undefined}): Operation_GetRaw {
        return new Operation_GetRaw(
            obj.sessionId,
            obj.revision
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetRaw.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetRaw.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetRaw'
    public baboonTypeIdentifier() {
        return Operation_GetRaw.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_GetRaw.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_GetRaw.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_GetRaw.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetRaw.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_GetRaw_JsonCodec {
        return Operation_GetRaw_JsonCodec.instance
    }
    public static binCodec(): Operation_GetRaw_UEBACodec {
        return Operation_GetRaw_UEBACodec.instance
    }
}

export class Operation_GetRaw_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetRaw): unknown {
        if (this !== Operation_GetRaw_JsonCodec.lazyInstance.value) {
          return Operation_GetRaw_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "revision": value.revision === undefined ? null : value.revision,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_GetRaw {
        if (this !== Operation_GetRaw_JsonCodec .lazyInstance.value) {
            return Operation_GetRaw_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_GetRaw (
            obj["sessionId"] as string,
            obj["revision"] === undefined || obj["revision"] === null ? undefined : obj["revision"] === undefined || obj["revision"] === null ? undefined : BaboonJsonDecode.i32(obj["revision"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetRaw_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetRaw_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetRaw'
    public baboonTypeIdentifier() {
        return Operation_GetRaw_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetRaw_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetRaw_JsonCodec())
    public static get instance(): Operation_GetRaw_JsonCodec {
        return Operation_GetRaw_JsonCodec.lazyInstance.value
    }
}

export class Operation_GetRaw_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetRaw, writer: BaboonBinWriter): void {
        if (this !== Operation_GetRaw_UEBACodec.lazyInstance.value) {
            Operation_GetRaw_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.revision === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.revision);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            if (value.revision === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.revision);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_GetRaw {
        if (this !== Operation_GetRaw_UEBACodec .lazyInstance.value) {
            return Operation_GetRaw_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const revision = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new Operation_GetRaw(
            sessionId,
            revision,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetRaw_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetRaw_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetRaw'
    public baboonTypeIdentifier() {
        return Operation_GetRaw_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetRaw_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetRaw_UEBACodec())
    public static get instance(): Operation_GetRaw_UEBACodec {
        return Operation_GetRaw_UEBACodec.lazyInstance.value
    }
}

export class Operation_Related implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Related' as const;
    private readonly _sessionId: string;
    private readonly _limit: number;

    constructor(sessionId: string, limit: number) {
        this._sessionId = sessionId
        this._limit = limit
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            limit: this._limit
        };
    }

    public with(overrides: {sessionId?: string; limit?: number}): Operation_Related {
        return new Operation_Related(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {sessionId: string; limit: number}): Operation_Related {
        return new Operation_Related(
            obj.sessionId,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Related.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Related.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Related'
    public baboonTypeIdentifier() {
        return Operation_Related.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Related.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Related.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Related.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Related.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Related_JsonCodec {
        return Operation_Related_JsonCodec.instance
    }
    public static binCodec(): Operation_Related_UEBACodec {
        return Operation_Related_UEBACodec.instance
    }
}

export class Operation_Related_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Related): unknown {
        if (this !== Operation_Related_JsonCodec.lazyInstance.value) {
          return Operation_Related_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Related {
        if (this !== Operation_Related_JsonCodec .lazyInstance.value) {
            return Operation_Related_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Related (
            obj["sessionId"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Related_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Related_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Related'
    public baboonTypeIdentifier() {
        return Operation_Related_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Related_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Related_JsonCodec())
    public static get instance(): Operation_Related_JsonCodec {
        return Operation_Related_JsonCodec.lazyInstance.value
    }
}

export class Operation_Related_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Related, writer: BaboonBinWriter): void {
        if (this !== Operation_Related_UEBACodec.lazyInstance.value) {
            Operation_Related_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Related {
        if (this !== Operation_Related_UEBACodec .lazyInstance.value) {
            return Operation_Related_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const limit = BinTools.readI32(reader);
        return new Operation_Related(
            sessionId,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Related_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Related_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Related'
    public baboonTypeIdentifier() {
        return Operation_Related_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Related_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Related_UEBACodec())
    public static get instance(): Operation_Related_UEBACodec {
        return Operation_Related_UEBACodec.lazyInstance.value
    }
}

export class Operation_Facets implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Facets' as const;
    private readonly _filter: SearchFilter;

    constructor(filter: SearchFilter) {
        this._filter = filter
    }

    public get filter(): SearchFilter {
        return this._filter;
    }

    public toJSON(): Record<string, unknown> {
        return {
            filter: this._filter
        };
    }

    public with(overrides: {filter?: SearchFilter}): Operation_Facets {
        return new Operation_Facets(
            'filter' in overrides ? overrides.filter! : this._filter
        );
    }

    public static fromPlain(obj: {filter: SearchFilter}): Operation_Facets {
        return new Operation_Facets(
            obj.filter
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Facets.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Facets.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Facets'
    public baboonTypeIdentifier() {
        return Operation_Facets.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Facets.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Facets.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Facets.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Facets.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Facets_JsonCodec {
        return Operation_Facets_JsonCodec.instance
    }
    public static binCodec(): Operation_Facets_UEBACodec {
        return Operation_Facets_UEBACodec.instance
    }
}

export class Operation_Facets_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Facets): unknown {
        if (this !== Operation_Facets_JsonCodec.lazyInstance.value) {
          return Operation_Facets_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "filter": SearchFilter_JsonCodec.instance.encode(BaboonCodecContext.Default, value.filter),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Facets {
        if (this !== Operation_Facets_JsonCodec .lazyInstance.value) {
            return Operation_Facets_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Facets (
            SearchFilter_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["filter"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Facets_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Facets_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Facets'
    public baboonTypeIdentifier() {
        return Operation_Facets_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Facets_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Facets_JsonCodec())
    public static get instance(): Operation_Facets_JsonCodec {
        return Operation_Facets_JsonCodec.lazyInstance.value
    }
}

export class Operation_Facets_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Facets, writer: BaboonBinWriter): void {
        if (this !== Operation_Facets_UEBACodec.lazyInstance.value) {
            Operation_Facets_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SearchFilter_UEBACodec.instance.encode(ctx, value.filter, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SearchFilter_UEBACodec.instance.encode(ctx, value.filter, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Facets {
        if (this !== Operation_Facets_UEBACodec .lazyInstance.value) {
            return Operation_Facets_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const filter = SearchFilter_UEBACodec.instance.decode(ctx, reader);
        return new Operation_Facets(
            filter,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Facets_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Facets_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Facets'
    public baboonTypeIdentifier() {
        return Operation_Facets_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Facets_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Facets_UEBACodec())
    public static get instance(): Operation_Facets_UEBACodec {
        return Operation_Facets_UEBACodec.lazyInstance.value
    }
}

export class Operation_CollectionStatus implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#CollectionStatus' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_CollectionStatus {
        return new Operation_CollectionStatus(
            
        );
    }

    public static fromPlain(obj: {}): Operation_CollectionStatus {
        return new Operation_CollectionStatus(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CollectionStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CollectionStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CollectionStatus'
    public baboonTypeIdentifier() {
        return Operation_CollectionStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_CollectionStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_CollectionStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_CollectionStatus.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CollectionStatus.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_CollectionStatus_JsonCodec {
        return Operation_CollectionStatus_JsonCodec.instance
    }
    public static binCodec(): Operation_CollectionStatus_UEBACodec {
        return Operation_CollectionStatus_UEBACodec.instance
    }
}

export class Operation_CollectionStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_CollectionStatus): unknown {
        if (this !== Operation_CollectionStatus_JsonCodec.lazyInstance.value) {
          return Operation_CollectionStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_CollectionStatus {
        if (this !== Operation_CollectionStatus_JsonCodec .lazyInstance.value) {
            return Operation_CollectionStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_CollectionStatus (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CollectionStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CollectionStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CollectionStatus'
    public baboonTypeIdentifier() {
        return Operation_CollectionStatus_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CollectionStatus_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_CollectionStatus_JsonCodec())
    public static get instance(): Operation_CollectionStatus_JsonCodec {
        return Operation_CollectionStatus_JsonCodec.lazyInstance.value
    }
}

export class Operation_CollectionStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_CollectionStatus, writer: BaboonBinWriter): void {
        if (this !== Operation_CollectionStatus_UEBACodec.lazyInstance.value) {
            Operation_CollectionStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_CollectionStatus {
        if (this !== Operation_CollectionStatus_UEBACodec .lazyInstance.value) {
            return Operation_CollectionStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_CollectionStatus(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CollectionStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CollectionStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CollectionStatus'
    public baboonTypeIdentifier() {
        return Operation_CollectionStatus_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CollectionStatus_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_CollectionStatus_UEBACodec())
    public static get instance(): Operation_CollectionStatus_UEBACodec {
        return Operation_CollectionStatus_UEBACodec.lazyInstance.value
    }
}

export class Operation_IngestStatus implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#IngestStatus' as const;
    private readonly _offset: number;
    private readonly _limit: number;

    constructor(offset: number, limit: number) {
        this._offset = offset
        this._limit = limit
    }

    public get offset(): number {
        return this._offset;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            offset: this._offset,
            limit: this._limit
        };
    }

    public with(overrides: {offset?: number; limit?: number}): Operation_IngestStatus {
        return new Operation_IngestStatus(
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {offset: number; limit: number}): Operation_IngestStatus {
        return new Operation_IngestStatus(
            obj.offset,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_IngestStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_IngestStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#IngestStatus'
    public baboonTypeIdentifier() {
        return Operation_IngestStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_IngestStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_IngestStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_IngestStatus.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_IngestStatus.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_IngestStatus_JsonCodec {
        return Operation_IngestStatus_JsonCodec.instance
    }
    public static binCodec(): Operation_IngestStatus_UEBACodec {
        return Operation_IngestStatus_UEBACodec.instance
    }
}

export class Operation_IngestStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_IngestStatus): unknown {
        if (this !== Operation_IngestStatus_JsonCodec.lazyInstance.value) {
          return Operation_IngestStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "offset": value.offset,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_IngestStatus {
        if (this !== Operation_IngestStatus_JsonCodec .lazyInstance.value) {
            return Operation_IngestStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_IngestStatus (
            BaboonJsonDecode.i32(obj["offset"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_IngestStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_IngestStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#IngestStatus'
    public baboonTypeIdentifier() {
        return Operation_IngestStatus_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_IngestStatus_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_IngestStatus_JsonCodec())
    public static get instance(): Operation_IngestStatus_JsonCodec {
        return Operation_IngestStatus_JsonCodec.lazyInstance.value
    }
}

export class Operation_IngestStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_IngestStatus, writer: BaboonBinWriter): void {
        if (this !== Operation_IngestStatus_UEBACodec.lazyInstance.value) {
            Operation_IngestStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.offset);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_IngestStatus {
        if (this !== Operation_IngestStatus_UEBACodec .lazyInstance.value) {
            return Operation_IngestStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const offset = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        return new Operation_IngestStatus(
            offset,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_IngestStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_IngestStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#IngestStatus'
    public baboonTypeIdentifier() {
        return Operation_IngestStatus_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_IngestStatus_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_IngestStatus_UEBACodec())
    public static get instance(): Operation_IngestStatus_UEBACodec {
        return Operation_IngestStatus_UEBACodec.lazyInstance.value
    }
}

export class Operation_RetryJob implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#RetryJob' as const;
    private readonly _jobId: string;

    constructor(jobId: string) {
        this._jobId = jobId
    }

    public get jobId(): string {
        return this._jobId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            jobId: this._jobId
        };
    }

    public with(overrides: {jobId?: string}): Operation_RetryJob {
        return new Operation_RetryJob(
            'jobId' in overrides ? overrides.jobId! : this._jobId
        );
    }

    public static fromPlain(obj: {jobId: string}): Operation_RetryJob {
        return new Operation_RetryJob(
            obj.jobId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RetryJob.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RetryJob.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RetryJob'
    public baboonTypeIdentifier() {
        return Operation_RetryJob.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_RetryJob.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_RetryJob.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_RetryJob.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RetryJob.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_RetryJob_JsonCodec {
        return Operation_RetryJob_JsonCodec.instance
    }
    public static binCodec(): Operation_RetryJob_UEBACodec {
        return Operation_RetryJob_UEBACodec.instance
    }
}

export class Operation_RetryJob_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_RetryJob): unknown {
        if (this !== Operation_RetryJob_JsonCodec.lazyInstance.value) {
          return Operation_RetryJob_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "jobId": value.jobId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_RetryJob {
        if (this !== Operation_RetryJob_JsonCodec .lazyInstance.value) {
            return Operation_RetryJob_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_RetryJob (
            obj["jobId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RetryJob_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RetryJob_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RetryJob'
    public baboonTypeIdentifier() {
        return Operation_RetryJob_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RetryJob_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_RetryJob_JsonCodec())
    public static get instance(): Operation_RetryJob_JsonCodec {
        return Operation_RetryJob_JsonCodec.lazyInstance.value
    }
}

export class Operation_RetryJob_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_RetryJob, writer: BaboonBinWriter): void {
        if (this !== Operation_RetryJob_UEBACodec.lazyInstance.value) {
            Operation_RetryJob_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.jobId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.jobId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_RetryJob {
        if (this !== Operation_RetryJob_UEBACodec .lazyInstance.value) {
            return Operation_RetryJob_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const jobId = BinTools.readUuid(reader);
        return new Operation_RetryJob(
            jobId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RetryJob_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RetryJob_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RetryJob'
    public baboonTypeIdentifier() {
        return Operation_RetryJob_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RetryJob_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_RetryJob_UEBACodec())
    public static get instance(): Operation_RetryJob_UEBACodec {
        return Operation_RetryJob_UEBACodec.lazyInstance.value
    }
}

export class Operation_ListTokens implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ListTokens' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_ListTokens {
        return new Operation_ListTokens(
            
        );
    }

    public static fromPlain(obj: {}): Operation_ListTokens {
        return new Operation_ListTokens(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ListTokens.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ListTokens.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ListTokens'
    public baboonTypeIdentifier() {
        return Operation_ListTokens.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ListTokens.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ListTokens.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ListTokens.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ListTokens.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ListTokens_JsonCodec {
        return Operation_ListTokens_JsonCodec.instance
    }
    public static binCodec(): Operation_ListTokens_UEBACodec {
        return Operation_ListTokens_UEBACodec.instance
    }
}

export class Operation_ListTokens_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ListTokens): unknown {
        if (this !== Operation_ListTokens_JsonCodec.lazyInstance.value) {
          return Operation_ListTokens_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ListTokens {
        if (this !== Operation_ListTokens_JsonCodec .lazyInstance.value) {
            return Operation_ListTokens_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ListTokens (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ListTokens_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ListTokens_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ListTokens'
    public baboonTypeIdentifier() {
        return Operation_ListTokens_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ListTokens_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ListTokens_JsonCodec())
    public static get instance(): Operation_ListTokens_JsonCodec {
        return Operation_ListTokens_JsonCodec.lazyInstance.value
    }
}

export class Operation_ListTokens_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ListTokens, writer: BaboonBinWriter): void {
        if (this !== Operation_ListTokens_UEBACodec.lazyInstance.value) {
            Operation_ListTokens_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ListTokens {
        if (this !== Operation_ListTokens_UEBACodec .lazyInstance.value) {
            return Operation_ListTokens_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_ListTokens(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ListTokens_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ListTokens_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ListTokens'
    public baboonTypeIdentifier() {
        return Operation_ListTokens_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ListTokens_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ListTokens_UEBACodec())
    public static get instance(): Operation_ListTokens_UEBACodec {
        return Operation_ListTokens_UEBACodec.lazyInstance.value
    }
}

export class Operation_MintToken implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#MintToken' as const;
    private readonly _name: string;
    private readonly _scopes: Array<Scope>;

    constructor(name: string, scopes: Array<Scope>) {
        this._name = name
        this._scopes = scopes
    }

    public get name(): string {
        return this._name;
    }
    public get scopes(): Array<Scope> {
        return this._scopes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            scopes: this._scopes
        };
    }

    public with(overrides: {name?: string; scopes?: Array<Scope>}): Operation_MintToken {
        return new Operation_MintToken(
            'name' in overrides ? overrides.name! : this._name,
            'scopes' in overrides ? overrides.scopes! : this._scopes
        );
    }

    public static fromPlain(obj: {name: string; scopes: Array<Scope>}): Operation_MintToken {
        return new Operation_MintToken(
            obj.name,
            obj.scopes
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_MintToken.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_MintToken.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#MintToken'
    public baboonTypeIdentifier() {
        return Operation_MintToken.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_MintToken.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_MintToken.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_MintToken.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_MintToken.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_MintToken_JsonCodec {
        return Operation_MintToken_JsonCodec.instance
    }
    public static binCodec(): Operation_MintToken_UEBACodec {
        return Operation_MintToken_UEBACodec.instance
    }
}

export class Operation_MintToken_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_MintToken): unknown {
        if (this !== Operation_MintToken_JsonCodec.lazyInstance.value) {
          return Operation_MintToken_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "scopes": Array.from(value.scopes).map(item => Scope_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_MintToken {
        if (this !== Operation_MintToken_JsonCodec .lazyInstance.value) {
            return Operation_MintToken_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_MintToken (
            obj["name"] as string,
            (obj["scopes"] as unknown[]).map(item => Scope_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_MintToken_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_MintToken_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#MintToken'
    public baboonTypeIdentifier() {
        return Operation_MintToken_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_MintToken_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_MintToken_JsonCodec())
    public static get instance(): Operation_MintToken_JsonCodec {
        return Operation_MintToken_JsonCodec.lazyInstance.value
    }
}

export class Operation_MintToken_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_MintToken, writer: BaboonBinWriter): void {
        if (this !== Operation_MintToken_UEBACodec.lazyInstance.value) {
            Operation_MintToken_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeI32(buffer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                Scope_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.name);
            BinTools.writeI32(writer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                Scope_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_MintToken {
        if (this !== Operation_MintToken_UEBACodec .lazyInstance.value) {
            return Operation_MintToken_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const scopes = Array.from({ length: BinTools.readCount(reader) }, () => Scope_UEBACodec.instance.decode(ctx, reader));
        return new Operation_MintToken(
            name,
            scopes,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_MintToken_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_MintToken_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#MintToken'
    public baboonTypeIdentifier() {
        return Operation_MintToken_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_MintToken_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_MintToken_UEBACodec())
    public static get instance(): Operation_MintToken_UEBACodec {
        return Operation_MintToken_UEBACodec.lazyInstance.value
    }
}

export class Operation_RevokeToken implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#RevokeToken' as const;
    private readonly _tokenId: string;

    constructor(tokenId: string) {
        this._tokenId = tokenId
    }

    public get tokenId(): string {
        return this._tokenId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            tokenId: this._tokenId
        };
    }

    public with(overrides: {tokenId?: string}): Operation_RevokeToken {
        return new Operation_RevokeToken(
            'tokenId' in overrides ? overrides.tokenId! : this._tokenId
        );
    }

    public static fromPlain(obj: {tokenId: string}): Operation_RevokeToken {
        return new Operation_RevokeToken(
            obj.tokenId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RevokeToken.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RevokeToken.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RevokeToken'
    public baboonTypeIdentifier() {
        return Operation_RevokeToken.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_RevokeToken.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_RevokeToken.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_RevokeToken.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RevokeToken.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_RevokeToken_JsonCodec {
        return Operation_RevokeToken_JsonCodec.instance
    }
    public static binCodec(): Operation_RevokeToken_UEBACodec {
        return Operation_RevokeToken_UEBACodec.instance
    }
}

export class Operation_RevokeToken_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_RevokeToken): unknown {
        if (this !== Operation_RevokeToken_JsonCodec.lazyInstance.value) {
          return Operation_RevokeToken_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "tokenId": value.tokenId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_RevokeToken {
        if (this !== Operation_RevokeToken_JsonCodec .lazyInstance.value) {
            return Operation_RevokeToken_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_RevokeToken (
            obj["tokenId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RevokeToken_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RevokeToken_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RevokeToken'
    public baboonTypeIdentifier() {
        return Operation_RevokeToken_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RevokeToken_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_RevokeToken_JsonCodec())
    public static get instance(): Operation_RevokeToken_JsonCodec {
        return Operation_RevokeToken_JsonCodec.lazyInstance.value
    }
}

export class Operation_RevokeToken_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_RevokeToken, writer: BaboonBinWriter): void {
        if (this !== Operation_RevokeToken_UEBACodec.lazyInstance.value) {
            Operation_RevokeToken_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.tokenId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.tokenId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_RevokeToken {
        if (this !== Operation_RevokeToken_UEBACodec .lazyInstance.value) {
            return Operation_RevokeToken_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const tokenId = BinTools.readUuid(reader);
        return new Operation_RevokeToken(
            tokenId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RevokeToken_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RevokeToken_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RevokeToken'
    public baboonTypeIdentifier() {
        return Operation_RevokeToken_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RevokeToken_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_RevokeToken_UEBACodec())
    public static get instance(): Operation_RevokeToken_UEBACodec {
        return Operation_RevokeToken_UEBACodec.lazyInstance.value
    }
}

export class Operation_ListGroups implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ListGroups' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_ListGroups {
        return new Operation_ListGroups(
            
        );
    }

    public static fromPlain(obj: {}): Operation_ListGroups {
        return new Operation_ListGroups(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ListGroups.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ListGroups.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ListGroups'
    public baboonTypeIdentifier() {
        return Operation_ListGroups.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ListGroups.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ListGroups.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ListGroups.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ListGroups.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ListGroups_JsonCodec {
        return Operation_ListGroups_JsonCodec.instance
    }
    public static binCodec(): Operation_ListGroups_UEBACodec {
        return Operation_ListGroups_UEBACodec.instance
    }
}

export class Operation_ListGroups_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ListGroups): unknown {
        if (this !== Operation_ListGroups_JsonCodec.lazyInstance.value) {
          return Operation_ListGroups_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ListGroups {
        if (this !== Operation_ListGroups_JsonCodec .lazyInstance.value) {
            return Operation_ListGroups_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ListGroups (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ListGroups_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ListGroups_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ListGroups'
    public baboonTypeIdentifier() {
        return Operation_ListGroups_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ListGroups_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ListGroups_JsonCodec())
    public static get instance(): Operation_ListGroups_JsonCodec {
        return Operation_ListGroups_JsonCodec.lazyInstance.value
    }
}

export class Operation_ListGroups_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ListGroups, writer: BaboonBinWriter): void {
        if (this !== Operation_ListGroups_UEBACodec.lazyInstance.value) {
            Operation_ListGroups_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ListGroups {
        if (this !== Operation_ListGroups_UEBACodec .lazyInstance.value) {
            return Operation_ListGroups_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_ListGroups(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ListGroups_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ListGroups_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ListGroups'
    public baboonTypeIdentifier() {
        return Operation_ListGroups_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ListGroups_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ListGroups_UEBACodec())
    public static get instance(): Operation_ListGroups_UEBACodec {
        return Operation_ListGroups_UEBACodec.lazyInstance.value
    }
}

export class Operation_CreateGroup implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#CreateGroup' as const;
    private readonly _name: string;

    constructor(name: string) {
        this._name = name
    }

    public get name(): string {
        return this._name;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name
        };
    }

    public with(overrides: {name?: string}): Operation_CreateGroup {
        return new Operation_CreateGroup(
            'name' in overrides ? overrides.name! : this._name
        );
    }

    public static fromPlain(obj: {name: string}): Operation_CreateGroup {
        return new Operation_CreateGroup(
            obj.name
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CreateGroup.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CreateGroup.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CreateGroup'
    public baboonTypeIdentifier() {
        return Operation_CreateGroup.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_CreateGroup.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_CreateGroup.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_CreateGroup.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CreateGroup.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_CreateGroup_JsonCodec {
        return Operation_CreateGroup_JsonCodec.instance
    }
    public static binCodec(): Operation_CreateGroup_UEBACodec {
        return Operation_CreateGroup_UEBACodec.instance
    }
}

export class Operation_CreateGroup_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_CreateGroup): unknown {
        if (this !== Operation_CreateGroup_JsonCodec.lazyInstance.value) {
          return Operation_CreateGroup_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_CreateGroup {
        if (this !== Operation_CreateGroup_JsonCodec .lazyInstance.value) {
            return Operation_CreateGroup_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_CreateGroup (
            obj["name"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CreateGroup_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CreateGroup_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CreateGroup'
    public baboonTypeIdentifier() {
        return Operation_CreateGroup_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CreateGroup_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_CreateGroup_JsonCodec())
    public static get instance(): Operation_CreateGroup_JsonCodec {
        return Operation_CreateGroup_JsonCodec.lazyInstance.value
    }
}

export class Operation_CreateGroup_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_CreateGroup, writer: BaboonBinWriter): void {
        if (this !== Operation_CreateGroup_UEBACodec.lazyInstance.value) {
            Operation_CreateGroup_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.name);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_CreateGroup {
        if (this !== Operation_CreateGroup_UEBACodec .lazyInstance.value) {
            return Operation_CreateGroup_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        return new Operation_CreateGroup(
            name,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CreateGroup_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CreateGroup_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CreateGroup'
    public baboonTypeIdentifier() {
        return Operation_CreateGroup_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CreateGroup_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_CreateGroup_UEBACodec())
    public static get instance(): Operation_CreateGroup_UEBACodec {
        return Operation_CreateGroup_UEBACodec.lazyInstance.value
    }
}

export class Operation_Invite implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Invite' as const;
    private readonly _groupId: string;
    private readonly _targetId: string;

    constructor(groupId: string, targetId: string) {
        this._groupId = groupId
        this._targetId = targetId
    }

    public get groupId(): string {
        return this._groupId;
    }
    public get targetId(): string {
        return this._targetId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            groupId: this._groupId,
            targetId: this._targetId
        };
    }

    public with(overrides: {groupId?: string; targetId?: string}): Operation_Invite {
        return new Operation_Invite(
            'groupId' in overrides ? overrides.groupId! : this._groupId,
            'targetId' in overrides ? overrides.targetId! : this._targetId
        );
    }

    public static fromPlain(obj: {groupId: string; targetId: string}): Operation_Invite {
        return new Operation_Invite(
            obj.groupId,
            obj.targetId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Invite.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Invite.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Invite'
    public baboonTypeIdentifier() {
        return Operation_Invite.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Invite.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Invite.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Invite.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Invite.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Invite_JsonCodec {
        return Operation_Invite_JsonCodec.instance
    }
    public static binCodec(): Operation_Invite_UEBACodec {
        return Operation_Invite_UEBACodec.instance
    }
}

export class Operation_Invite_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Invite): unknown {
        if (this !== Operation_Invite_JsonCodec.lazyInstance.value) {
          return Operation_Invite_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "groupId": value.groupId,
            "targetId": value.targetId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Invite {
        if (this !== Operation_Invite_JsonCodec .lazyInstance.value) {
            return Operation_Invite_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Invite (
            obj["groupId"] as string,
            obj["targetId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Invite_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Invite_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Invite'
    public baboonTypeIdentifier() {
        return Operation_Invite_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Invite_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Invite_JsonCodec())
    public static get instance(): Operation_Invite_JsonCodec {
        return Operation_Invite_JsonCodec.lazyInstance.value
    }
}

export class Operation_Invite_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Invite, writer: BaboonBinWriter): void {
        if (this !== Operation_Invite_UEBACodec.lazyInstance.value) {
            Operation_Invite_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.groupId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.groupId);
            BinTools.writeString(writer, value.targetId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Invite {
        if (this !== Operation_Invite_UEBACodec .lazyInstance.value) {
            return Operation_Invite_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const groupId = BinTools.readUuid(reader);
        const targetId = BinTools.readString(reader);
        return new Operation_Invite(
            groupId,
            targetId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Invite_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Invite_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Invite'
    public baboonTypeIdentifier() {
        return Operation_Invite_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Invite_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Invite_UEBACodec())
    public static get instance(): Operation_Invite_UEBACodec {
        return Operation_Invite_UEBACodec.lazyInstance.value
    }
}

export class Operation_AcceptInvite implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#AcceptInvite' as const;
    private readonly _invitationId: string;
    private readonly _confirmSharing: boolean;

    constructor(invitationId: string, confirmSharing: boolean) {
        this._invitationId = invitationId
        this._confirmSharing = confirmSharing
    }

    public get invitationId(): string {
        return this._invitationId;
    }
    public get confirmSharing(): boolean {
        return this._confirmSharing;
    }

    public toJSON(): Record<string, unknown> {
        return {
            invitationId: this._invitationId,
            confirmSharing: this._confirmSharing
        };
    }

    public with(overrides: {invitationId?: string; confirmSharing?: boolean}): Operation_AcceptInvite {
        return new Operation_AcceptInvite(
            'invitationId' in overrides ? overrides.invitationId! : this._invitationId,
            'confirmSharing' in overrides ? overrides.confirmSharing! : this._confirmSharing
        );
    }

    public static fromPlain(obj: {invitationId: string; confirmSharing: boolean}): Operation_AcceptInvite {
        return new Operation_AcceptInvite(
            obj.invitationId,
            obj.confirmSharing
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_AcceptInvite.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_AcceptInvite.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#AcceptInvite'
    public baboonTypeIdentifier() {
        return Operation_AcceptInvite.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_AcceptInvite.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_AcceptInvite.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_AcceptInvite.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_AcceptInvite.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_AcceptInvite_JsonCodec {
        return Operation_AcceptInvite_JsonCodec.instance
    }
    public static binCodec(): Operation_AcceptInvite_UEBACodec {
        return Operation_AcceptInvite_UEBACodec.instance
    }
}

export class Operation_AcceptInvite_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_AcceptInvite): unknown {
        if (this !== Operation_AcceptInvite_JsonCodec.lazyInstance.value) {
          return Operation_AcceptInvite_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "invitationId": value.invitationId,
            "confirmSharing": value.confirmSharing,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_AcceptInvite {
        if (this !== Operation_AcceptInvite_JsonCodec .lazyInstance.value) {
            return Operation_AcceptInvite_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_AcceptInvite (
            obj["invitationId"] as string,
            obj["confirmSharing"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_AcceptInvite_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_AcceptInvite_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#AcceptInvite'
    public baboonTypeIdentifier() {
        return Operation_AcceptInvite_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_AcceptInvite_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_AcceptInvite_JsonCodec())
    public static get instance(): Operation_AcceptInvite_JsonCodec {
        return Operation_AcceptInvite_JsonCodec.lazyInstance.value
    }
}

export class Operation_AcceptInvite_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_AcceptInvite, writer: BaboonBinWriter): void {
        if (this !== Operation_AcceptInvite_UEBACodec.lazyInstance.value) {
            Operation_AcceptInvite_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.invitationId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.confirmSharing);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.invitationId);
            BinTools.writeBool(writer, value.confirmSharing);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_AcceptInvite {
        if (this !== Operation_AcceptInvite_UEBACodec .lazyInstance.value) {
            return Operation_AcceptInvite_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const invitationId = BinTools.readUuid(reader);
        const confirmSharing = BinTools.readBool(reader);
        return new Operation_AcceptInvite(
            invitationId,
            confirmSharing,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_AcceptInvite_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_AcceptInvite_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#AcceptInvite'
    public baboonTypeIdentifier() {
        return Operation_AcceptInvite_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_AcceptInvite_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_AcceptInvite_UEBACodec())
    public static get instance(): Operation_AcceptInvite_UEBACodec {
        return Operation_AcceptInvite_UEBACodec.lazyInstance.value
    }
}

export class Operation_RemoveMember implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#RemoveMember' as const;
    private readonly _groupId: string;
    private readonly _userId: string;

    constructor(groupId: string, userId: string) {
        this._groupId = groupId
        this._userId = userId
    }

    public get groupId(): string {
        return this._groupId;
    }
    public get userId(): string {
        return this._userId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            groupId: this._groupId,
            userId: this._userId
        };
    }

    public with(overrides: {groupId?: string; userId?: string}): Operation_RemoveMember {
        return new Operation_RemoveMember(
            'groupId' in overrides ? overrides.groupId! : this._groupId,
            'userId' in overrides ? overrides.userId! : this._userId
        );
    }

    public static fromPlain(obj: {groupId: string; userId: string}): Operation_RemoveMember {
        return new Operation_RemoveMember(
            obj.groupId,
            obj.userId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RemoveMember.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RemoveMember.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RemoveMember'
    public baboonTypeIdentifier() {
        return Operation_RemoveMember.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_RemoveMember.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_RemoveMember.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_RemoveMember.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RemoveMember.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_RemoveMember_JsonCodec {
        return Operation_RemoveMember_JsonCodec.instance
    }
    public static binCodec(): Operation_RemoveMember_UEBACodec {
        return Operation_RemoveMember_UEBACodec.instance
    }
}

export class Operation_RemoveMember_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_RemoveMember): unknown {
        if (this !== Operation_RemoveMember_JsonCodec.lazyInstance.value) {
          return Operation_RemoveMember_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "groupId": value.groupId,
            "userId": value.userId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_RemoveMember {
        if (this !== Operation_RemoveMember_JsonCodec .lazyInstance.value) {
            return Operation_RemoveMember_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_RemoveMember (
            obj["groupId"] as string,
            obj["userId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RemoveMember_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RemoveMember_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RemoveMember'
    public baboonTypeIdentifier() {
        return Operation_RemoveMember_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RemoveMember_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_RemoveMember_JsonCodec())
    public static get instance(): Operation_RemoveMember_JsonCodec {
        return Operation_RemoveMember_JsonCodec.lazyInstance.value
    }
}

export class Operation_RemoveMember_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_RemoveMember, writer: BaboonBinWriter): void {
        if (this !== Operation_RemoveMember_UEBACodec.lazyInstance.value) {
            Operation_RemoveMember_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.groupId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.userId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.groupId);
            BinTools.writeString(writer, value.userId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_RemoveMember {
        if (this !== Operation_RemoveMember_UEBACodec .lazyInstance.value) {
            return Operation_RemoveMember_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const groupId = BinTools.readUuid(reader);
        const userId = BinTools.readString(reader);
        return new Operation_RemoveMember(
            groupId,
            userId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_RemoveMember_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_RemoveMember_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#RemoveMember'
    public baboonTypeIdentifier() {
        return Operation_RemoveMember_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_RemoveMember_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_RemoveMember_UEBACodec())
    public static get instance(): Operation_RemoveMember_UEBACodec {
        return Operation_RemoveMember_UEBACodec.lazyInstance.value
    }
}

export class Operation_LeaveGroup implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#LeaveGroup' as const;
    private readonly _groupId: string;

    constructor(groupId: string) {
        this._groupId = groupId
    }

    public get groupId(): string {
        return this._groupId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            groupId: this._groupId
        };
    }

    public with(overrides: {groupId?: string}): Operation_LeaveGroup {
        return new Operation_LeaveGroup(
            'groupId' in overrides ? overrides.groupId! : this._groupId
        );
    }

    public static fromPlain(obj: {groupId: string}): Operation_LeaveGroup {
        return new Operation_LeaveGroup(
            obj.groupId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_LeaveGroup.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_LeaveGroup.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#LeaveGroup'
    public baboonTypeIdentifier() {
        return Operation_LeaveGroup.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_LeaveGroup.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_LeaveGroup.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_LeaveGroup.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_LeaveGroup.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_LeaveGroup_JsonCodec {
        return Operation_LeaveGroup_JsonCodec.instance
    }
    public static binCodec(): Operation_LeaveGroup_UEBACodec {
        return Operation_LeaveGroup_UEBACodec.instance
    }
}

export class Operation_LeaveGroup_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_LeaveGroup): unknown {
        if (this !== Operation_LeaveGroup_JsonCodec.lazyInstance.value) {
          return Operation_LeaveGroup_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "groupId": value.groupId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_LeaveGroup {
        if (this !== Operation_LeaveGroup_JsonCodec .lazyInstance.value) {
            return Operation_LeaveGroup_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_LeaveGroup (
            obj["groupId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_LeaveGroup_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_LeaveGroup_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#LeaveGroup'
    public baboonTypeIdentifier() {
        return Operation_LeaveGroup_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_LeaveGroup_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_LeaveGroup_JsonCodec())
    public static get instance(): Operation_LeaveGroup_JsonCodec {
        return Operation_LeaveGroup_JsonCodec.lazyInstance.value
    }
}

export class Operation_LeaveGroup_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_LeaveGroup, writer: BaboonBinWriter): void {
        if (this !== Operation_LeaveGroup_UEBACodec.lazyInstance.value) {
            Operation_LeaveGroup_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.groupId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.groupId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_LeaveGroup {
        if (this !== Operation_LeaveGroup_UEBACodec .lazyInstance.value) {
            return Operation_LeaveGroup_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const groupId = BinTools.readUuid(reader);
        return new Operation_LeaveGroup(
            groupId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_LeaveGroup_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_LeaveGroup_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#LeaveGroup'
    public baboonTypeIdentifier() {
        return Operation_LeaveGroup_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_LeaveGroup_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_LeaveGroup_UEBACodec())
    public static get instance(): Operation_LeaveGroup_UEBACodec {
        return Operation_LeaveGroup_UEBACodec.lazyInstance.value
    }
}

export class Operation_DeleteGroup implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#DeleteGroup' as const;
    private readonly _groupId: string;

    constructor(groupId: string) {
        this._groupId = groupId
    }

    public get groupId(): string {
        return this._groupId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            groupId: this._groupId
        };
    }

    public with(overrides: {groupId?: string}): Operation_DeleteGroup {
        return new Operation_DeleteGroup(
            'groupId' in overrides ? overrides.groupId! : this._groupId
        );
    }

    public static fromPlain(obj: {groupId: string}): Operation_DeleteGroup {
        return new Operation_DeleteGroup(
            obj.groupId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_DeleteGroup.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_DeleteGroup.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#DeleteGroup'
    public baboonTypeIdentifier() {
        return Operation_DeleteGroup.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_DeleteGroup.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_DeleteGroup.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_DeleteGroup.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_DeleteGroup.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_DeleteGroup_JsonCodec {
        return Operation_DeleteGroup_JsonCodec.instance
    }
    public static binCodec(): Operation_DeleteGroup_UEBACodec {
        return Operation_DeleteGroup_UEBACodec.instance
    }
}

export class Operation_DeleteGroup_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_DeleteGroup): unknown {
        if (this !== Operation_DeleteGroup_JsonCodec.lazyInstance.value) {
          return Operation_DeleteGroup_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "groupId": value.groupId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_DeleteGroup {
        if (this !== Operation_DeleteGroup_JsonCodec .lazyInstance.value) {
            return Operation_DeleteGroup_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_DeleteGroup (
            obj["groupId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_DeleteGroup_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_DeleteGroup_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#DeleteGroup'
    public baboonTypeIdentifier() {
        return Operation_DeleteGroup_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_DeleteGroup_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_DeleteGroup_JsonCodec())
    public static get instance(): Operation_DeleteGroup_JsonCodec {
        return Operation_DeleteGroup_JsonCodec.lazyInstance.value
    }
}

export class Operation_DeleteGroup_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_DeleteGroup, writer: BaboonBinWriter): void {
        if (this !== Operation_DeleteGroup_UEBACodec.lazyInstance.value) {
            Operation_DeleteGroup_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.groupId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.groupId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_DeleteGroup {
        if (this !== Operation_DeleteGroup_UEBACodec .lazyInstance.value) {
            return Operation_DeleteGroup_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const groupId = BinTools.readUuid(reader);
        return new Operation_DeleteGroup(
            groupId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_DeleteGroup_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_DeleteGroup_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#DeleteGroup'
    public baboonTypeIdentifier() {
        return Operation_DeleteGroup_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_DeleteGroup_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_DeleteGroup_UEBACodec())
    public static get instance(): Operation_DeleteGroup_UEBACodec {
        return Operation_DeleteGroup_UEBACodec.lazyInstance.value
    }
}

export class Operation_Receipt implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Receipt' as const;
    private readonly _mutationId: string;

    constructor(mutationId: string) {
        this._mutationId = mutationId
    }

    public get mutationId(): string {
        return this._mutationId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            mutationId: this._mutationId
        };
    }

    public with(overrides: {mutationId?: string}): Operation_Receipt {
        return new Operation_Receipt(
            'mutationId' in overrides ? overrides.mutationId! : this._mutationId
        );
    }

    public static fromPlain(obj: {mutationId: string}): Operation_Receipt {
        return new Operation_Receipt(
            obj.mutationId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Receipt.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Receipt.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Receipt'
    public baboonTypeIdentifier() {
        return Operation_Receipt.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Receipt.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Receipt.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Receipt.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Receipt.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Receipt_JsonCodec {
        return Operation_Receipt_JsonCodec.instance
    }
    public static binCodec(): Operation_Receipt_UEBACodec {
        return Operation_Receipt_UEBACodec.instance
    }
}

export class Operation_Receipt_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Receipt): unknown {
        if (this !== Operation_Receipt_JsonCodec.lazyInstance.value) {
          return Operation_Receipt_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "mutationId": value.mutationId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Receipt {
        if (this !== Operation_Receipt_JsonCodec .lazyInstance.value) {
            return Operation_Receipt_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Receipt (
            obj["mutationId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Receipt_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Receipt_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Receipt'
    public baboonTypeIdentifier() {
        return Operation_Receipt_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Receipt_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Receipt_JsonCodec())
    public static get instance(): Operation_Receipt_JsonCodec {
        return Operation_Receipt_JsonCodec.lazyInstance.value
    }
}

export class Operation_Receipt_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Receipt, writer: BaboonBinWriter): void {
        if (this !== Operation_Receipt_UEBACodec.lazyInstance.value) {
            Operation_Receipt_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.mutationId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.mutationId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Receipt {
        if (this !== Operation_Receipt_UEBACodec .lazyInstance.value) {
            return Operation_Receipt_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const mutationId = BinTools.readUuid(reader);
        return new Operation_Receipt(
            mutationId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Receipt_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Receipt_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Receipt'
    public baboonTypeIdentifier() {
        return Operation_Receipt_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Receipt_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Receipt_UEBACodec())
    public static get instance(): Operation_Receipt_UEBACodec {
        return Operation_Receipt_UEBACodec.lazyInstance.value
    }
}

export class Operation_Purge implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Purge' as const;
    private readonly _sessionId: string;

    constructor(sessionId: string) {
        this._sessionId = sessionId
    }

    public get sessionId(): string {
        return this._sessionId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId
        };
    }

    public with(overrides: {sessionId?: string}): Operation_Purge {
        return new Operation_Purge(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId
        );
    }

    public static fromPlain(obj: {sessionId: string}): Operation_Purge {
        return new Operation_Purge(
            obj.sessionId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Purge.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Purge.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Purge'
    public baboonTypeIdentifier() {
        return Operation_Purge.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Purge.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Purge.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Purge.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Purge.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Purge_JsonCodec {
        return Operation_Purge_JsonCodec.instance
    }
    public static binCodec(): Operation_Purge_UEBACodec {
        return Operation_Purge_UEBACodec.instance
    }
}

export class Operation_Purge_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Purge): unknown {
        if (this !== Operation_Purge_JsonCodec.lazyInstance.value) {
          return Operation_Purge_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Purge {
        if (this !== Operation_Purge_JsonCodec .lazyInstance.value) {
            return Operation_Purge_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Purge (
            obj["sessionId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Purge_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Purge_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Purge'
    public baboonTypeIdentifier() {
        return Operation_Purge_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Purge_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Purge_JsonCodec())
    public static get instance(): Operation_Purge_JsonCodec {
        return Operation_Purge_JsonCodec.lazyInstance.value
    }
}

export class Operation_Purge_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Purge, writer: BaboonBinWriter): void {
        if (this !== Operation_Purge_UEBACodec.lazyInstance.value) {
            Operation_Purge_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Purge {
        if (this !== Operation_Purge_UEBACodec .lazyInstance.value) {
            return Operation_Purge_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        return new Operation_Purge(
            sessionId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Purge_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Purge_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Purge'
    public baboonTypeIdentifier() {
        return Operation_Purge_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Purge_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Purge_UEBACodec())
    public static get instance(): Operation_Purge_UEBACodec {
        return Operation_Purge_UEBACodec.lazyInstance.value
    }
}

export class Operation_Logout implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Logout' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_Logout {
        return new Operation_Logout(
            
        );
    }

    public static fromPlain(obj: {}): Operation_Logout {
        return new Operation_Logout(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Logout.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Logout.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Logout'
    public baboonTypeIdentifier() {
        return Operation_Logout.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Logout.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Logout.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Logout.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Logout.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Logout_JsonCodec {
        return Operation_Logout_JsonCodec.instance
    }
    public static binCodec(): Operation_Logout_UEBACodec {
        return Operation_Logout_UEBACodec.instance
    }
}

export class Operation_Logout_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Logout): unknown {
        if (this !== Operation_Logout_JsonCodec.lazyInstance.value) {
          return Operation_Logout_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Logout {
        if (this !== Operation_Logout_JsonCodec .lazyInstance.value) {
            return Operation_Logout_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Logout (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Logout_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Logout_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Logout'
    public baboonTypeIdentifier() {
        return Operation_Logout_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Logout_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Logout_JsonCodec())
    public static get instance(): Operation_Logout_JsonCodec {
        return Operation_Logout_JsonCodec.lazyInstance.value
    }
}

export class Operation_Logout_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Logout, writer: BaboonBinWriter): void {
        if (this !== Operation_Logout_UEBACodec.lazyInstance.value) {
            Operation_Logout_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Logout {
        if (this !== Operation_Logout_UEBACodec .lazyInstance.value) {
            return Operation_Logout_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_Logout(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Logout_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Logout_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Logout'
    public baboonTypeIdentifier() {
        return Operation_Logout_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Logout_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Logout_UEBACodec())
    public static get instance(): Operation_Logout_UEBACodec {
        return Operation_Logout_UEBACodec.lazyInstance.value
    }
}

export class Operation_Archive implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Archive' as const;
    private readonly _query: ArchiveQuery;

    constructor(query: ArchiveQuery) {
        this._query = query
    }

    public get query(): ArchiveQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: ArchiveQuery}): Operation_Archive {
        return new Operation_Archive(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: ArchiveQuery}): Operation_Archive {
        return new Operation_Archive(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Archive.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Archive.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Archive'
    public baboonTypeIdentifier() {
        return Operation_Archive.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Archive.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Archive.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Archive.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Archive.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Archive_JsonCodec {
        return Operation_Archive_JsonCodec.instance
    }
    public static binCodec(): Operation_Archive_UEBACodec {
        return Operation_Archive_UEBACodec.instance
    }
}

export class Operation_Archive_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Archive): unknown {
        if (this !== Operation_Archive_JsonCodec.lazyInstance.value) {
          return Operation_Archive_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": ArchiveQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Archive {
        if (this !== Operation_Archive_JsonCodec .lazyInstance.value) {
            return Operation_Archive_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Archive (
            ArchiveQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Archive_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Archive_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Archive'
    public baboonTypeIdentifier() {
        return Operation_Archive_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Archive_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Archive_JsonCodec())
    public static get instance(): Operation_Archive_JsonCodec {
        return Operation_Archive_JsonCodec.lazyInstance.value
    }
}

export class Operation_Archive_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Archive, writer: BaboonBinWriter): void {
        if (this !== Operation_Archive_UEBACodec.lazyInstance.value) {
            Operation_Archive_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ArchiveQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ArchiveQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Archive {
        if (this !== Operation_Archive_UEBACodec .lazyInstance.value) {
            return Operation_Archive_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = ArchiveQuery_UEBACodec.instance.decode(ctx, reader);
        return new Operation_Archive(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Archive_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Archive_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Archive'
    public baboonTypeIdentifier() {
        return Operation_Archive_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Archive_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Archive_UEBACodec())
    public static get instance(): Operation_Archive_UEBACodec {
        return Operation_Archive_UEBACodec.lazyInstance.value
    }
}

export class Operation_ArchiveSearch implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ArchiveSearch' as const;
    private readonly _query: ArchiveQuery;

    constructor(query: ArchiveQuery) {
        this._query = query
    }

    public get query(): ArchiveQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: ArchiveQuery}): Operation_ArchiveSearch {
        return new Operation_ArchiveSearch(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: ArchiveQuery}): Operation_ArchiveSearch {
        return new Operation_ArchiveSearch(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ArchiveSearch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ArchiveSearch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ArchiveSearch'
    public baboonTypeIdentifier() {
        return Operation_ArchiveSearch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ArchiveSearch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ArchiveSearch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ArchiveSearch.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ArchiveSearch.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ArchiveSearch_JsonCodec {
        return Operation_ArchiveSearch_JsonCodec.instance
    }
    public static binCodec(): Operation_ArchiveSearch_UEBACodec {
        return Operation_ArchiveSearch_UEBACodec.instance
    }
}

export class Operation_ArchiveSearch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ArchiveSearch): unknown {
        if (this !== Operation_ArchiveSearch_JsonCodec.lazyInstance.value) {
          return Operation_ArchiveSearch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": ArchiveQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ArchiveSearch {
        if (this !== Operation_ArchiveSearch_JsonCodec .lazyInstance.value) {
            return Operation_ArchiveSearch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ArchiveSearch (
            ArchiveQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ArchiveSearch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ArchiveSearch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ArchiveSearch'
    public baboonTypeIdentifier() {
        return Operation_ArchiveSearch_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ArchiveSearch_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ArchiveSearch_JsonCodec())
    public static get instance(): Operation_ArchiveSearch_JsonCodec {
        return Operation_ArchiveSearch_JsonCodec.lazyInstance.value
    }
}

export class Operation_ArchiveSearch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ArchiveSearch, writer: BaboonBinWriter): void {
        if (this !== Operation_ArchiveSearch_UEBACodec.lazyInstance.value) {
            Operation_ArchiveSearch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ArchiveQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ArchiveQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ArchiveSearch {
        if (this !== Operation_ArchiveSearch_UEBACodec .lazyInstance.value) {
            return Operation_ArchiveSearch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = ArchiveQuery_UEBACodec.instance.decode(ctx, reader);
        return new Operation_ArchiveSearch(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ArchiveSearch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ArchiveSearch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ArchiveSearch'
    public baboonTypeIdentifier() {
        return Operation_ArchiveSearch_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ArchiveSearch_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ArchiveSearch_UEBACodec())
    public static get instance(): Operation_ArchiveSearch_UEBACodec {
        return Operation_ArchiveSearch_UEBACodec.lazyInstance.value
    }
}

export class Operation_Activity implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#Activity' as const;
    private readonly _query: ActivityQuery;

    constructor(query: ActivityQuery) {
        this._query = query
    }

    public get query(): ActivityQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: ActivityQuery}): Operation_Activity {
        return new Operation_Activity(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: ActivityQuery}): Operation_Activity {
        return new Operation_Activity(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Activity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Activity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Activity'
    public baboonTypeIdentifier() {
        return Operation_Activity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_Activity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_Activity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_Activity.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Activity.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_Activity_JsonCodec {
        return Operation_Activity_JsonCodec.instance
    }
    public static binCodec(): Operation_Activity_UEBACodec {
        return Operation_Activity_UEBACodec.instance
    }
}

export class Operation_Activity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Activity): unknown {
        if (this !== Operation_Activity_JsonCodec.lazyInstance.value) {
          return Operation_Activity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": ActivityQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_Activity {
        if (this !== Operation_Activity_JsonCodec .lazyInstance.value) {
            return Operation_Activity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_Activity (
            ActivityQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Activity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Activity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Activity'
    public baboonTypeIdentifier() {
        return Operation_Activity_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Activity_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Activity_JsonCodec())
    public static get instance(): Operation_Activity_JsonCodec {
        return Operation_Activity_JsonCodec.lazyInstance.value
    }
}

export class Operation_Activity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_Activity, writer: BaboonBinWriter): void {
        if (this !== Operation_Activity_UEBACodec.lazyInstance.value) {
            Operation_Activity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_Activity {
        if (this !== Operation_Activity_UEBACodec .lazyInstance.value) {
            return Operation_Activity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = ActivityQuery_UEBACodec.instance.decode(ctx, reader);
        return new Operation_Activity(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_Activity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_Activity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#Activity'
    public baboonTypeIdentifier() {
        return Operation_Activity_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_Activity_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_Activity_UEBACodec())
    public static get instance(): Operation_Activity_UEBACodec {
        return Operation_Activity_UEBACodec.lazyInstance.value
    }
}

export class Operation_ActivityJobs implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ActivityJobs' as const;
    private readonly _query: ActivityJobsQuery;

    constructor(query: ActivityJobsQuery) {
        this._query = query
    }

    public get query(): ActivityJobsQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: ActivityJobsQuery}): Operation_ActivityJobs {
        return new Operation_ActivityJobs(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: ActivityJobsQuery}): Operation_ActivityJobs {
        return new Operation_ActivityJobs(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityJobs.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityJobs.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityJobs'
    public baboonTypeIdentifier() {
        return Operation_ActivityJobs.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ActivityJobs.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ActivityJobs.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ActivityJobs.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityJobs.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ActivityJobs_JsonCodec {
        return Operation_ActivityJobs_JsonCodec.instance
    }
    public static binCodec(): Operation_ActivityJobs_UEBACodec {
        return Operation_ActivityJobs_UEBACodec.instance
    }
}

export class Operation_ActivityJobs_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ActivityJobs): unknown {
        if (this !== Operation_ActivityJobs_JsonCodec.lazyInstance.value) {
          return Operation_ActivityJobs_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": ActivityJobsQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ActivityJobs {
        if (this !== Operation_ActivityJobs_JsonCodec .lazyInstance.value) {
            return Operation_ActivityJobs_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ActivityJobs (
            ActivityJobsQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityJobs_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityJobs_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityJobs'
    public baboonTypeIdentifier() {
        return Operation_ActivityJobs_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityJobs_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ActivityJobs_JsonCodec())
    public static get instance(): Operation_ActivityJobs_JsonCodec {
        return Operation_ActivityJobs_JsonCodec.lazyInstance.value
    }
}

export class Operation_ActivityJobs_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ActivityJobs, writer: BaboonBinWriter): void {
        if (this !== Operation_ActivityJobs_UEBACodec.lazyInstance.value) {
            Operation_ActivityJobs_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityJobsQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityJobsQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ActivityJobs {
        if (this !== Operation_ActivityJobs_UEBACodec .lazyInstance.value) {
            return Operation_ActivityJobs_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = ActivityJobsQuery_UEBACodec.instance.decode(ctx, reader);
        return new Operation_ActivityJobs(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityJobs_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityJobs_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityJobs'
    public baboonTypeIdentifier() {
        return Operation_ActivityJobs_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityJobs_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ActivityJobs_UEBACodec())
    public static get instance(): Operation_ActivityJobs_UEBACodec {
        return Operation_ActivityJobs_UEBACodec.lazyInstance.value
    }
}

export class Operation_LocateMessage implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#LocateMessage' as const;
    private readonly _sessionId: string;
    private readonly _view: ContentView;
    private readonly _messageId: string;

    constructor(sessionId: string, view: ContentView, messageId: string) {
        this._sessionId = sessionId
        this._view = view
        this._messageId = messageId
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get view(): ContentView {
        return this._view;
    }
    public get messageId(): string {
        return this._messageId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            view: this._view,
            messageId: this._messageId
        };
    }

    public with(overrides: {sessionId?: string; view?: ContentView; messageId?: string}): Operation_LocateMessage {
        return new Operation_LocateMessage(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'view' in overrides ? overrides.view! : this._view,
            'messageId' in overrides ? overrides.messageId! : this._messageId
        );
    }

    public static fromPlain(obj: {sessionId: string; view: ContentView; messageId: string}): Operation_LocateMessage {
        return new Operation_LocateMessage(
            obj.sessionId,
            obj.view,
            obj.messageId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_LocateMessage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_LocateMessage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#LocateMessage'
    public baboonTypeIdentifier() {
        return Operation_LocateMessage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_LocateMessage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_LocateMessage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_LocateMessage.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_LocateMessage.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_LocateMessage_JsonCodec {
        return Operation_LocateMessage_JsonCodec.instance
    }
    public static binCodec(): Operation_LocateMessage_UEBACodec {
        return Operation_LocateMessage_UEBACodec.instance
    }
}

export class Operation_LocateMessage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_LocateMessage): unknown {
        if (this !== Operation_LocateMessage_JsonCodec.lazyInstance.value) {
          return Operation_LocateMessage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "messageId": value.messageId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_LocateMessage {
        if (this !== Operation_LocateMessage_JsonCodec .lazyInstance.value) {
            return Operation_LocateMessage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_LocateMessage (
            obj["sessionId"] as string,
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            obj["messageId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_LocateMessage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_LocateMessage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#LocateMessage'
    public baboonTypeIdentifier() {
        return Operation_LocateMessage_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_LocateMessage_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_LocateMessage_JsonCodec())
    public static get instance(): Operation_LocateMessage_JsonCodec {
        return Operation_LocateMessage_JsonCodec.lazyInstance.value
    }
}

export class Operation_LocateMessage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_LocateMessage, writer: BaboonBinWriter): void {
        if (this !== Operation_LocateMessage_UEBACodec.lazyInstance.value) {
            Operation_LocateMessage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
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
                BinTools.writeString(buffer, value.messageId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeString(writer, value.messageId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_LocateMessage {
        if (this !== Operation_LocateMessage_UEBACodec .lazyInstance.value) {
            return Operation_LocateMessage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const messageId = BinTools.readString(reader);
        return new Operation_LocateMessage(
            sessionId,
            view,
            messageId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_LocateMessage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_LocateMessage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#LocateMessage'
    public baboonTypeIdentifier() {
        return Operation_LocateMessage_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_LocateMessage_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_LocateMessage_UEBACodec())
    public static get instance(): Operation_LocateMessage_UEBACodec {
        return Operation_LocateMessage_UEBACodec.lazyInstance.value
    }
}

export class Operation_PreviewRetryFailed implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#PreviewRetryFailed' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_PreviewRetryFailed {
        return new Operation_PreviewRetryFailed(
            
        );
    }

    public static fromPlain(obj: {}): Operation_PreviewRetryFailed {
        return new Operation_PreviewRetryFailed(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewRetryFailed.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewRetryFailed.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewRetryFailed'
    public baboonTypeIdentifier() {
        return Operation_PreviewRetryFailed.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_PreviewRetryFailed.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_PreviewRetryFailed.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_PreviewRetryFailed.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewRetryFailed.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_PreviewRetryFailed_JsonCodec {
        return Operation_PreviewRetryFailed_JsonCodec.instance
    }
    public static binCodec(): Operation_PreviewRetryFailed_UEBACodec {
        return Operation_PreviewRetryFailed_UEBACodec.instance
    }
}

export class Operation_PreviewRetryFailed_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_PreviewRetryFailed): unknown {
        if (this !== Operation_PreviewRetryFailed_JsonCodec.lazyInstance.value) {
          return Operation_PreviewRetryFailed_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_PreviewRetryFailed {
        if (this !== Operation_PreviewRetryFailed_JsonCodec .lazyInstance.value) {
            return Operation_PreviewRetryFailed_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_PreviewRetryFailed (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewRetryFailed_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewRetryFailed_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewRetryFailed'
    public baboonTypeIdentifier() {
        return Operation_PreviewRetryFailed_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewRetryFailed_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_PreviewRetryFailed_JsonCodec())
    public static get instance(): Operation_PreviewRetryFailed_JsonCodec {
        return Operation_PreviewRetryFailed_JsonCodec.lazyInstance.value
    }
}

export class Operation_PreviewRetryFailed_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_PreviewRetryFailed, writer: BaboonBinWriter): void {
        if (this !== Operation_PreviewRetryFailed_UEBACodec.lazyInstance.value) {
            Operation_PreviewRetryFailed_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_PreviewRetryFailed {
        if (this !== Operation_PreviewRetryFailed_UEBACodec .lazyInstance.value) {
            return Operation_PreviewRetryFailed_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_PreviewRetryFailed(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewRetryFailed_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewRetryFailed_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewRetryFailed'
    public baboonTypeIdentifier() {
        return Operation_PreviewRetryFailed_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewRetryFailed_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_PreviewRetryFailed_UEBACodec())
    public static get instance(): Operation_PreviewRetryFailed_UEBACodec {
        return Operation_PreviewRetryFailed_UEBACodec.lazyInstance.value
    }
}

export class Operation_ApplyRetryFailed implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ApplyRetryFailed' as const;
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _confirm: boolean;

    constructor(targetProfile: string, selectionHash: string, confirm: boolean) {
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._confirm = confirm
    }

    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get confirm(): boolean {
        return this._confirm;
    }

    public toJSON(): Record<string, unknown> {
        return {
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            confirm: this._confirm
        };
    }

    public with(overrides: {targetProfile?: string; selectionHash?: string; confirm?: boolean}): Operation_ApplyRetryFailed {
        return new Operation_ApplyRetryFailed(
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'confirm' in overrides ? overrides.confirm! : this._confirm
        );
    }

    public static fromPlain(obj: {targetProfile: string; selectionHash: string; confirm: boolean}): Operation_ApplyRetryFailed {
        return new Operation_ApplyRetryFailed(
            obj.targetProfile,
            obj.selectionHash,
            obj.confirm
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyRetryFailed.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyRetryFailed.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyRetryFailed'
    public baboonTypeIdentifier() {
        return Operation_ApplyRetryFailed.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ApplyRetryFailed.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ApplyRetryFailed.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ApplyRetryFailed.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyRetryFailed.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ApplyRetryFailed_JsonCodec {
        return Operation_ApplyRetryFailed_JsonCodec.instance
    }
    public static binCodec(): Operation_ApplyRetryFailed_UEBACodec {
        return Operation_ApplyRetryFailed_UEBACodec.instance
    }
}

export class Operation_ApplyRetryFailed_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ApplyRetryFailed): unknown {
        if (this !== Operation_ApplyRetryFailed_JsonCodec.lazyInstance.value) {
          return Operation_ApplyRetryFailed_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "confirm": value.confirm,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ApplyRetryFailed {
        if (this !== Operation_ApplyRetryFailed_JsonCodec .lazyInstance.value) {
            return Operation_ApplyRetryFailed_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ApplyRetryFailed (
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            obj["confirm"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyRetryFailed_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyRetryFailed_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyRetryFailed'
    public baboonTypeIdentifier() {
        return Operation_ApplyRetryFailed_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyRetryFailed_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ApplyRetryFailed_JsonCodec())
    public static get instance(): Operation_ApplyRetryFailed_JsonCodec {
        return Operation_ApplyRetryFailed_JsonCodec.lazyInstance.value
    }
}

export class Operation_ApplyRetryFailed_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ApplyRetryFailed, writer: BaboonBinWriter): void {
        if (this !== Operation_ApplyRetryFailed_UEBACodec.lazyInstance.value) {
            Operation_ApplyRetryFailed_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetProfile);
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
                BinTools.writeString(buffer, value.selectionHash);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.confirm);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeString(writer, value.selectionHash);
            BinTools.writeBool(writer, value.confirm);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ApplyRetryFailed {
        if (this !== Operation_ApplyRetryFailed_UEBACodec .lazyInstance.value) {
            return Operation_ApplyRetryFailed_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const targetProfile = BinTools.readString(reader);
        const selectionHash = BinTools.readString(reader);
        const confirm = BinTools.readBool(reader);
        return new Operation_ApplyRetryFailed(
            targetProfile,
            selectionHash,
            confirm,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyRetryFailed_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyRetryFailed_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyRetryFailed'
    public baboonTypeIdentifier() {
        return Operation_ApplyRetryFailed_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyRetryFailed_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ApplyRetryFailed_UEBACodec())
    public static get instance(): Operation_ApplyRetryFailed_UEBACodec {
        return Operation_ApplyRetryFailed_UEBACodec.lazyInstance.value
    }
}

export class Operation_ExpressionHints implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ExpressionHints' as const;
    private readonly _query: ExpressionHintQuery;

    constructor(query: ExpressionHintQuery) {
        this._query = query
    }

    public get query(): ExpressionHintQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: ExpressionHintQuery}): Operation_ExpressionHints {
        return new Operation_ExpressionHints(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: ExpressionHintQuery}): Operation_ExpressionHints {
        return new Operation_ExpressionHints(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ExpressionHints.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ExpressionHints.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ExpressionHints'
    public baboonTypeIdentifier() {
        return Operation_ExpressionHints.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ExpressionHints.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ExpressionHints.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ExpressionHints.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ExpressionHints.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ExpressionHints_JsonCodec {
        return Operation_ExpressionHints_JsonCodec.instance
    }
    public static binCodec(): Operation_ExpressionHints_UEBACodec {
        return Operation_ExpressionHints_UEBACodec.instance
    }
}

export class Operation_ExpressionHints_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ExpressionHints): unknown {
        if (this !== Operation_ExpressionHints_JsonCodec.lazyInstance.value) {
          return Operation_ExpressionHints_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": ExpressionHintQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ExpressionHints {
        if (this !== Operation_ExpressionHints_JsonCodec .lazyInstance.value) {
            return Operation_ExpressionHints_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ExpressionHints (
            ExpressionHintQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ExpressionHints_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ExpressionHints_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ExpressionHints'
    public baboonTypeIdentifier() {
        return Operation_ExpressionHints_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ExpressionHints_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ExpressionHints_JsonCodec())
    public static get instance(): Operation_ExpressionHints_JsonCodec {
        return Operation_ExpressionHints_JsonCodec.lazyInstance.value
    }
}

export class Operation_ExpressionHints_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ExpressionHints, writer: BaboonBinWriter): void {
        if (this !== Operation_ExpressionHints_UEBACodec.lazyInstance.value) {
            Operation_ExpressionHints_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ExpressionHintQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ExpressionHintQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ExpressionHints {
        if (this !== Operation_ExpressionHints_UEBACodec .lazyInstance.value) {
            return Operation_ExpressionHints_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = ExpressionHintQuery_UEBACodec.instance.decode(ctx, reader);
        return new Operation_ExpressionHints(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ExpressionHints_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ExpressionHints_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ExpressionHints'
    public baboonTypeIdentifier() {
        return Operation_ExpressionHints_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ExpressionHints_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ExpressionHints_UEBACodec())
    public static get instance(): Operation_ExpressionHints_UEBACodec {
        return Operation_ExpressionHints_UEBACodec.lazyInstance.value
    }
}

export class Operation_ModelUsage implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ModelUsage' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_ModelUsage {
        return new Operation_ModelUsage(
            
        );
    }

    public static fromPlain(obj: {}): Operation_ModelUsage {
        return new Operation_ModelUsage(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ModelUsage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ModelUsage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ModelUsage'
    public baboonTypeIdentifier() {
        return Operation_ModelUsage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ModelUsage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ModelUsage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ModelUsage.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ModelUsage.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ModelUsage_JsonCodec {
        return Operation_ModelUsage_JsonCodec.instance
    }
    public static binCodec(): Operation_ModelUsage_UEBACodec {
        return Operation_ModelUsage_UEBACodec.instance
    }
}

export class Operation_ModelUsage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ModelUsage): unknown {
        if (this !== Operation_ModelUsage_JsonCodec.lazyInstance.value) {
          return Operation_ModelUsage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ModelUsage {
        if (this !== Operation_ModelUsage_JsonCodec .lazyInstance.value) {
            return Operation_ModelUsage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ModelUsage (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ModelUsage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ModelUsage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ModelUsage'
    public baboonTypeIdentifier() {
        return Operation_ModelUsage_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ModelUsage_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ModelUsage_JsonCodec())
    public static get instance(): Operation_ModelUsage_JsonCodec {
        return Operation_ModelUsage_JsonCodec.lazyInstance.value
    }
}

export class Operation_ModelUsage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ModelUsage, writer: BaboonBinWriter): void {
        if (this !== Operation_ModelUsage_UEBACodec.lazyInstance.value) {
            Operation_ModelUsage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ModelUsage {
        if (this !== Operation_ModelUsage_UEBACodec .lazyInstance.value) {
            return Operation_ModelUsage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_ModelUsage(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ModelUsage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ModelUsage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ModelUsage'
    public baboonTypeIdentifier() {
        return Operation_ModelUsage_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ModelUsage_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ModelUsage_UEBACodec())
    public static get instance(): Operation_ModelUsage_UEBACodec {
        return Operation_ModelUsage_UEBACodec.lazyInstance.value
    }
}

export class Operation_GetPassages implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#GetPassages' as const;
    private readonly _sessionId: string;
    private readonly _view: ContentView;
    private readonly _offset: number;
    private readonly _limit: number;

    constructor(sessionId: string, view: ContentView, offset: number, limit: number) {
        this._sessionId = sessionId
        this._view = view
        this._offset = offset
        this._limit = limit
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get view(): ContentView {
        return this._view;
    }
    public get offset(): number {
        return this._offset;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            view: this._view,
            offset: this._offset,
            limit: this._limit
        };
    }

    public with(overrides: {sessionId?: string; view?: ContentView; offset?: number; limit?: number}): Operation_GetPassages {
        return new Operation_GetPassages(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'view' in overrides ? overrides.view! : this._view,
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {sessionId: string; view: ContentView; offset: number; limit: number}): Operation_GetPassages {
        return new Operation_GetPassages(
            obj.sessionId,
            obj.view,
            obj.offset,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetPassages.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetPassages.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetPassages'
    public baboonTypeIdentifier() {
        return Operation_GetPassages.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_GetPassages.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_GetPassages.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_GetPassages.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetPassages.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_GetPassages_JsonCodec {
        return Operation_GetPassages_JsonCodec.instance
    }
    public static binCodec(): Operation_GetPassages_UEBACodec {
        return Operation_GetPassages_UEBACodec.instance
    }
}

export class Operation_GetPassages_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetPassages): unknown {
        if (this !== Operation_GetPassages_JsonCodec.lazyInstance.value) {
          return Operation_GetPassages_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "offset": value.offset,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_GetPassages {
        if (this !== Operation_GetPassages_JsonCodec .lazyInstance.value) {
            return Operation_GetPassages_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_GetPassages (
            obj["sessionId"] as string,
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            BaboonJsonDecode.i32(obj["offset"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetPassages_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetPassages_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetPassages'
    public baboonTypeIdentifier() {
        return Operation_GetPassages_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetPassages_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetPassages_JsonCodec())
    public static get instance(): Operation_GetPassages_JsonCodec {
        return Operation_GetPassages_JsonCodec.lazyInstance.value
    }
}

export class Operation_GetPassages_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetPassages, writer: BaboonBinWriter): void {
        if (this !== Operation_GetPassages_UEBACodec.lazyInstance.value) {
            Operation_GetPassages_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeI32(writer, value.offset);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_GetPassages {
        if (this !== Operation_GetPassages_UEBACodec .lazyInstance.value) {
            return Operation_GetPassages_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const offset = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        return new Operation_GetPassages(
            sessionId,
            view,
            offset,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetPassages_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetPassages_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetPassages'
    public baboonTypeIdentifier() {
        return Operation_GetPassages_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetPassages_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetPassages_UEBACodec())
    public static get instance(): Operation_GetPassages_UEBACodec {
        return Operation_GetPassages_UEBACodec.lazyInstance.value
    }
}

export class Operation_GetPassageSpans implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#GetPassageSpans' as const;
    private readonly _sessionId: string;
    private readonly _view: ContentView;
    private readonly _passageId: string;
    private readonly _offset: number;
    private readonly _limit: number;

    constructor(sessionId: string, view: ContentView, passageId: string, offset: number, limit: number) {
        this._sessionId = sessionId
        this._view = view
        this._passageId = passageId
        this._offset = offset
        this._limit = limit
    }

    public get sessionId(): string {
        return this._sessionId;
    }
    public get view(): ContentView {
        return this._view;
    }
    public get passageId(): string {
        return this._passageId;
    }
    public get offset(): number {
        return this._offset;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionId: this._sessionId,
            view: this._view,
            passageId: this._passageId,
            offset: this._offset,
            limit: this._limit
        };
    }

    public with(overrides: {sessionId?: string; view?: ContentView; passageId?: string; offset?: number; limit?: number}): Operation_GetPassageSpans {
        return new Operation_GetPassageSpans(
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'view' in overrides ? overrides.view! : this._view,
            'passageId' in overrides ? overrides.passageId! : this._passageId,
            'offset' in overrides ? overrides.offset! : this._offset,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {sessionId: string; view: ContentView; passageId: string; offset: number; limit: number}): Operation_GetPassageSpans {
        return new Operation_GetPassageSpans(
            obj.sessionId,
            obj.view,
            obj.passageId,
            obj.offset,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetPassageSpans.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetPassageSpans.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetPassageSpans'
    public baboonTypeIdentifier() {
        return Operation_GetPassageSpans.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_GetPassageSpans.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_GetPassageSpans.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_GetPassageSpans.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetPassageSpans.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_GetPassageSpans_JsonCodec {
        return Operation_GetPassageSpans_JsonCodec.instance
    }
    public static binCodec(): Operation_GetPassageSpans_UEBACodec {
        return Operation_GetPassageSpans_UEBACodec.instance
    }
}

export class Operation_GetPassageSpans_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetPassageSpans): unknown {
        if (this !== Operation_GetPassageSpans_JsonCodec.lazyInstance.value) {
          return Operation_GetPassageSpans_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionId": value.sessionId,
            "view": ContentView_JsonCodec.instance.encode(BaboonCodecContext.Default, value.view),
            "passageId": value.passageId,
            "offset": value.offset,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_GetPassageSpans {
        if (this !== Operation_GetPassageSpans_JsonCodec .lazyInstance.value) {
            return Operation_GetPassageSpans_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_GetPassageSpans (
            obj["sessionId"] as string,
            ContentView_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["view"]),
            obj["passageId"] as string,
            BaboonJsonDecode.i32(obj["offset"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetPassageSpans_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetPassageSpans_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetPassageSpans'
    public baboonTypeIdentifier() {
        return Operation_GetPassageSpans_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetPassageSpans_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetPassageSpans_JsonCodec())
    public static get instance(): Operation_GetPassageSpans_JsonCodec {
        return Operation_GetPassageSpans_JsonCodec.lazyInstance.value
    }
}

export class Operation_GetPassageSpans_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetPassageSpans, writer: BaboonBinWriter): void {
        if (this !== Operation_GetPassageSpans_UEBACodec.lazyInstance.value) {
            Operation_GetPassageSpans_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ContentView_UEBACodec.instance.encode(ctx, value.view, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.passageId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.offset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.sessionId);
            ContentView_UEBACodec.instance.encode(ctx, value.view, writer);
            BinTools.writeUuid(writer, value.passageId);
            BinTools.writeI32(writer, value.offset);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_GetPassageSpans {
        if (this !== Operation_GetPassageSpans_UEBACodec .lazyInstance.value) {
            return Operation_GetPassageSpans_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sessionId = BinTools.readUuid(reader);
        const view = ContentView_UEBACodec.instance.decode(ctx, reader);
        const passageId = BinTools.readUuid(reader);
        const offset = BinTools.readI32(reader);
        const limit = BinTools.readI32(reader);
        return new Operation_GetPassageSpans(
            sessionId,
            view,
            passageId,
            offset,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetPassageSpans_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetPassageSpans_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetPassageSpans'
    public baboonTypeIdentifier() {
        return Operation_GetPassageSpans_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetPassageSpans_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetPassageSpans_UEBACodec())
    public static get instance(): Operation_GetPassageSpans_UEBACodec {
        return Operation_GetPassageSpans_UEBACodec.lazyInstance.value
    }
}

export class Operation_PreviewOwnerReindex implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#PreviewOwnerReindex' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_PreviewOwnerReindex {
        return new Operation_PreviewOwnerReindex(
            
        );
    }

    public static fromPlain(obj: {}): Operation_PreviewOwnerReindex {
        return new Operation_PreviewOwnerReindex(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewOwnerReindex.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewOwnerReindex.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewOwnerReindex'
    public baboonTypeIdentifier() {
        return Operation_PreviewOwnerReindex.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_PreviewOwnerReindex.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_PreviewOwnerReindex.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_PreviewOwnerReindex.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewOwnerReindex.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_PreviewOwnerReindex_JsonCodec {
        return Operation_PreviewOwnerReindex_JsonCodec.instance
    }
    public static binCodec(): Operation_PreviewOwnerReindex_UEBACodec {
        return Operation_PreviewOwnerReindex_UEBACodec.instance
    }
}

export class Operation_PreviewOwnerReindex_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_PreviewOwnerReindex): unknown {
        if (this !== Operation_PreviewOwnerReindex_JsonCodec.lazyInstance.value) {
          return Operation_PreviewOwnerReindex_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_PreviewOwnerReindex {
        if (this !== Operation_PreviewOwnerReindex_JsonCodec .lazyInstance.value) {
            return Operation_PreviewOwnerReindex_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_PreviewOwnerReindex (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewOwnerReindex_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewOwnerReindex_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewOwnerReindex'
    public baboonTypeIdentifier() {
        return Operation_PreviewOwnerReindex_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewOwnerReindex_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_PreviewOwnerReindex_JsonCodec())
    public static get instance(): Operation_PreviewOwnerReindex_JsonCodec {
        return Operation_PreviewOwnerReindex_JsonCodec.lazyInstance.value
    }
}

export class Operation_PreviewOwnerReindex_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_PreviewOwnerReindex, writer: BaboonBinWriter): void {
        if (this !== Operation_PreviewOwnerReindex_UEBACodec.lazyInstance.value) {
            Operation_PreviewOwnerReindex_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_PreviewOwnerReindex {
        if (this !== Operation_PreviewOwnerReindex_UEBACodec .lazyInstance.value) {
            return Operation_PreviewOwnerReindex_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_PreviewOwnerReindex(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewOwnerReindex_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewOwnerReindex_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewOwnerReindex'
    public baboonTypeIdentifier() {
        return Operation_PreviewOwnerReindex_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewOwnerReindex_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_PreviewOwnerReindex_UEBACodec())
    public static get instance(): Operation_PreviewOwnerReindex_UEBACodec {
        return Operation_PreviewOwnerReindex_UEBACodec.lazyInstance.value
    }
}

export class Operation_ApplyOwnerReindex implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ApplyOwnerReindex' as const;
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _confirm: boolean;

    constructor(targetProfile: string, selectionHash: string, confirm: boolean) {
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._confirm = confirm
    }

    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get confirm(): boolean {
        return this._confirm;
    }

    public toJSON(): Record<string, unknown> {
        return {
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            confirm: this._confirm
        };
    }

    public with(overrides: {targetProfile?: string; selectionHash?: string; confirm?: boolean}): Operation_ApplyOwnerReindex {
        return new Operation_ApplyOwnerReindex(
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'confirm' in overrides ? overrides.confirm! : this._confirm
        );
    }

    public static fromPlain(obj: {targetProfile: string; selectionHash: string; confirm: boolean}): Operation_ApplyOwnerReindex {
        return new Operation_ApplyOwnerReindex(
            obj.targetProfile,
            obj.selectionHash,
            obj.confirm
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyOwnerReindex.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyOwnerReindex.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyOwnerReindex'
    public baboonTypeIdentifier() {
        return Operation_ApplyOwnerReindex.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ApplyOwnerReindex.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ApplyOwnerReindex.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ApplyOwnerReindex.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyOwnerReindex.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ApplyOwnerReindex_JsonCodec {
        return Operation_ApplyOwnerReindex_JsonCodec.instance
    }
    public static binCodec(): Operation_ApplyOwnerReindex_UEBACodec {
        return Operation_ApplyOwnerReindex_UEBACodec.instance
    }
}

export class Operation_ApplyOwnerReindex_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ApplyOwnerReindex): unknown {
        if (this !== Operation_ApplyOwnerReindex_JsonCodec.lazyInstance.value) {
          return Operation_ApplyOwnerReindex_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "confirm": value.confirm,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ApplyOwnerReindex {
        if (this !== Operation_ApplyOwnerReindex_JsonCodec .lazyInstance.value) {
            return Operation_ApplyOwnerReindex_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ApplyOwnerReindex (
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            obj["confirm"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyOwnerReindex_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyOwnerReindex_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyOwnerReindex'
    public baboonTypeIdentifier() {
        return Operation_ApplyOwnerReindex_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyOwnerReindex_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ApplyOwnerReindex_JsonCodec())
    public static get instance(): Operation_ApplyOwnerReindex_JsonCodec {
        return Operation_ApplyOwnerReindex_JsonCodec.lazyInstance.value
    }
}

export class Operation_ApplyOwnerReindex_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ApplyOwnerReindex, writer: BaboonBinWriter): void {
        if (this !== Operation_ApplyOwnerReindex_UEBACodec.lazyInstance.value) {
            Operation_ApplyOwnerReindex_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetProfile);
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
                BinTools.writeString(buffer, value.selectionHash);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.confirm);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeString(writer, value.selectionHash);
            BinTools.writeBool(writer, value.confirm);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ApplyOwnerReindex {
        if (this !== Operation_ApplyOwnerReindex_UEBACodec .lazyInstance.value) {
            return Operation_ApplyOwnerReindex_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const targetProfile = BinTools.readString(reader);
        const selectionHash = BinTools.readString(reader);
        const confirm = BinTools.readBool(reader);
        return new Operation_ApplyOwnerReindex(
            targetProfile,
            selectionHash,
            confirm,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyOwnerReindex_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyOwnerReindex_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyOwnerReindex'
    public baboonTypeIdentifier() {
        return Operation_ApplyOwnerReindex_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyOwnerReindex_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ApplyOwnerReindex_UEBACodec())
    public static get instance(): Operation_ApplyOwnerReindex_UEBACodec {
        return Operation_ApplyOwnerReindex_UEBACodec.lazyInstance.value
    }
}

export class Operation_GetReindexStatus implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#GetReindexStatus' as const;
    private readonly _requestId: string;

    constructor(requestId: string) {
        this._requestId = requestId
    }

    public get requestId(): string {
        return this._requestId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            requestId: this._requestId
        };
    }

    public with(overrides: {requestId?: string}): Operation_GetReindexStatus {
        return new Operation_GetReindexStatus(
            'requestId' in overrides ? overrides.requestId! : this._requestId
        );
    }

    public static fromPlain(obj: {requestId: string}): Operation_GetReindexStatus {
        return new Operation_GetReindexStatus(
            obj.requestId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetReindexStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetReindexStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetReindexStatus'
    public baboonTypeIdentifier() {
        return Operation_GetReindexStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_GetReindexStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_GetReindexStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_GetReindexStatus.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetReindexStatus.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_GetReindexStatus_JsonCodec {
        return Operation_GetReindexStatus_JsonCodec.instance
    }
    public static binCodec(): Operation_GetReindexStatus_UEBACodec {
        return Operation_GetReindexStatus_UEBACodec.instance
    }
}

export class Operation_GetReindexStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetReindexStatus): unknown {
        if (this !== Operation_GetReindexStatus_JsonCodec.lazyInstance.value) {
          return Operation_GetReindexStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "requestId": value.requestId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_GetReindexStatus {
        if (this !== Operation_GetReindexStatus_JsonCodec .lazyInstance.value) {
            return Operation_GetReindexStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_GetReindexStatus (
            obj["requestId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetReindexStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetReindexStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetReindexStatus'
    public baboonTypeIdentifier() {
        return Operation_GetReindexStatus_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetReindexStatus_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetReindexStatus_JsonCodec())
    public static get instance(): Operation_GetReindexStatus_JsonCodec {
        return Operation_GetReindexStatus_JsonCodec.lazyInstance.value
    }
}

export class Operation_GetReindexStatus_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_GetReindexStatus, writer: BaboonBinWriter): void {
        if (this !== Operation_GetReindexStatus_UEBACodec.lazyInstance.value) {
            Operation_GetReindexStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.requestId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.requestId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_GetReindexStatus {
        if (this !== Operation_GetReindexStatus_UEBACodec .lazyInstance.value) {
            return Operation_GetReindexStatus_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const requestId = BinTools.readUuid(reader);
        return new Operation_GetReindexStatus(
            requestId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_GetReindexStatus_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_GetReindexStatus_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#GetReindexStatus'
    public baboonTypeIdentifier() {
        return Operation_GetReindexStatus_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_GetReindexStatus_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_GetReindexStatus_UEBACodec())
    public static get instance(): Operation_GetReindexStatus_UEBACodec {
        return Operation_GetReindexStatus_UEBACodec.lazyInstance.value
    }
}

export class Operation_McpTestTools implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#McpTestTools' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_McpTestTools {
        return new Operation_McpTestTools(
            
        );
    }

    public static fromPlain(obj: {}): Operation_McpTestTools {
        return new Operation_McpTestTools(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_McpTestTools.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_McpTestTools.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#McpTestTools'
    public baboonTypeIdentifier() {
        return Operation_McpTestTools.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_McpTestTools.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_McpTestTools.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_McpTestTools.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_McpTestTools.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_McpTestTools_JsonCodec {
        return Operation_McpTestTools_JsonCodec.instance
    }
    public static binCodec(): Operation_McpTestTools_UEBACodec {
        return Operation_McpTestTools_UEBACodec.instance
    }
}

export class Operation_McpTestTools_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_McpTestTools): unknown {
        if (this !== Operation_McpTestTools_JsonCodec.lazyInstance.value) {
          return Operation_McpTestTools_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_McpTestTools {
        if (this !== Operation_McpTestTools_JsonCodec .lazyInstance.value) {
            return Operation_McpTestTools_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_McpTestTools (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_McpTestTools_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_McpTestTools_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#McpTestTools'
    public baboonTypeIdentifier() {
        return Operation_McpTestTools_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_McpTestTools_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_McpTestTools_JsonCodec())
    public static get instance(): Operation_McpTestTools_JsonCodec {
        return Operation_McpTestTools_JsonCodec.lazyInstance.value
    }
}

export class Operation_McpTestTools_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_McpTestTools, writer: BaboonBinWriter): void {
        if (this !== Operation_McpTestTools_UEBACodec.lazyInstance.value) {
            Operation_McpTestTools_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_McpTestTools {
        if (this !== Operation_McpTestTools_UEBACodec .lazyInstance.value) {
            return Operation_McpTestTools_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_McpTestTools(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_McpTestTools_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_McpTestTools_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#McpTestTools'
    public baboonTypeIdentifier() {
        return Operation_McpTestTools_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_McpTestTools_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_McpTestTools_UEBACodec())
    public static get instance(): Operation_McpTestTools_UEBACodec {
        return Operation_McpTestTools_UEBACodec.lazyInstance.value
    }
}

export class Operation_StartMcpTest implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#StartMcpTest' as const;
    private readonly _instanceId: string;
    private readonly _runId: string;
    private readonly _prompt: string;

    constructor(instanceId: string, runId: string, prompt: string) {
        this._instanceId = instanceId
        this._runId = runId
        this._prompt = prompt
    }

    public get instanceId(): string {
        return this._instanceId;
    }
    public get runId(): string {
        return this._runId;
    }
    public get prompt(): string {
        return this._prompt;
    }

    public toJSON(): Record<string, unknown> {
        return {
            instanceId: this._instanceId,
            runId: this._runId,
            prompt: this._prompt
        };
    }

    public with(overrides: {instanceId?: string; runId?: string; prompt?: string}): Operation_StartMcpTest {
        return new Operation_StartMcpTest(
            'instanceId' in overrides ? overrides.instanceId! : this._instanceId,
            'runId' in overrides ? overrides.runId! : this._runId,
            'prompt' in overrides ? overrides.prompt! : this._prompt
        );
    }

    public static fromPlain(obj: {instanceId: string; runId: string; prompt: string}): Operation_StartMcpTest {
        return new Operation_StartMcpTest(
            obj.instanceId,
            obj.runId,
            obj.prompt
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_StartMcpTest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_StartMcpTest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#StartMcpTest'
    public baboonTypeIdentifier() {
        return Operation_StartMcpTest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_StartMcpTest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_StartMcpTest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_StartMcpTest.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_StartMcpTest.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_StartMcpTest_JsonCodec {
        return Operation_StartMcpTest_JsonCodec.instance
    }
    public static binCodec(): Operation_StartMcpTest_UEBACodec {
        return Operation_StartMcpTest_UEBACodec.instance
    }
}

export class Operation_StartMcpTest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_StartMcpTest): unknown {
        if (this !== Operation_StartMcpTest_JsonCodec.lazyInstance.value) {
          return Operation_StartMcpTest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "instanceId": value.instanceId,
            "runId": value.runId,
            "prompt": value.prompt,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_StartMcpTest {
        if (this !== Operation_StartMcpTest_JsonCodec .lazyInstance.value) {
            return Operation_StartMcpTest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_StartMcpTest (
            obj["instanceId"] as string,
            obj["runId"] as string,
            obj["prompt"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_StartMcpTest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_StartMcpTest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#StartMcpTest'
    public baboonTypeIdentifier() {
        return Operation_StartMcpTest_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_StartMcpTest_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_StartMcpTest_JsonCodec())
    public static get instance(): Operation_StartMcpTest_JsonCodec {
        return Operation_StartMcpTest_JsonCodec.lazyInstance.value
    }
}

export class Operation_StartMcpTest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_StartMcpTest, writer: BaboonBinWriter): void {
        if (this !== Operation_StartMcpTest_UEBACodec.lazyInstance.value) {
            Operation_StartMcpTest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.instanceId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.runId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.prompt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.instanceId);
            BinTools.writeUuid(writer, value.runId);
            BinTools.writeString(writer, value.prompt);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_StartMcpTest {
        if (this !== Operation_StartMcpTest_UEBACodec .lazyInstance.value) {
            return Operation_StartMcpTest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const instanceId = BinTools.readUuid(reader);
        const runId = BinTools.readUuid(reader);
        const prompt = BinTools.readString(reader);
        return new Operation_StartMcpTest(
            instanceId,
            runId,
            prompt,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_StartMcpTest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_StartMcpTest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#StartMcpTest'
    public baboonTypeIdentifier() {
        return Operation_StartMcpTest_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_StartMcpTest_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_StartMcpTest_UEBACodec())
    public static get instance(): Operation_StartMcpTest_UEBACodec {
        return Operation_StartMcpTest_UEBACodec.lazyInstance.value
    }
}

export class Operation_ReadMcpTest implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ReadMcpTest' as const;
    private readonly _instanceId: string;
    private readonly _runId: string;
    private readonly _afterSequence: bigint;
    private readonly _limit: number;

    constructor(instanceId: string, runId: string, afterSequence: bigint, limit: number) {
        this._instanceId = instanceId
        this._runId = runId
        this._afterSequence = afterSequence
        this._limit = limit
    }

    public get instanceId(): string {
        return this._instanceId;
    }
    public get runId(): string {
        return this._runId;
    }
    public get afterSequence(): bigint {
        return this._afterSequence;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            instanceId: this._instanceId,
            runId: this._runId,
            afterSequence: this._afterSequence,
            limit: this._limit
        };
    }

    public with(overrides: {instanceId?: string; runId?: string; afterSequence?: bigint; limit?: number}): Operation_ReadMcpTest {
        return new Operation_ReadMcpTest(
            'instanceId' in overrides ? overrides.instanceId! : this._instanceId,
            'runId' in overrides ? overrides.runId! : this._runId,
            'afterSequence' in overrides ? overrides.afterSequence! : this._afterSequence,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {instanceId: string; runId: string; afterSequence: bigint; limit: number}): Operation_ReadMcpTest {
        return new Operation_ReadMcpTest(
            obj.instanceId,
            obj.runId,
            obj.afterSequence,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ReadMcpTest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ReadMcpTest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ReadMcpTest'
    public baboonTypeIdentifier() {
        return Operation_ReadMcpTest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ReadMcpTest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ReadMcpTest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ReadMcpTest.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ReadMcpTest.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ReadMcpTest_JsonCodec {
        return Operation_ReadMcpTest_JsonCodec.instance
    }
    public static binCodec(): Operation_ReadMcpTest_UEBACodec {
        return Operation_ReadMcpTest_UEBACodec.instance
    }
}

export class Operation_ReadMcpTest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ReadMcpTest): unknown {
        if (this !== Operation_ReadMcpTest_JsonCodec.lazyInstance.value) {
          return Operation_ReadMcpTest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "instanceId": value.instanceId,
            "runId": value.runId,
            "afterSequence": value.afterSequence.toString(),
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ReadMcpTest {
        if (this !== Operation_ReadMcpTest_JsonCodec .lazyInstance.value) {
            return Operation_ReadMcpTest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ReadMcpTest (
            obj["instanceId"] as string,
            obj["runId"] as string,
            BaboonJsonDecode.i64(obj["afterSequence"]),
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ReadMcpTest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ReadMcpTest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ReadMcpTest'
    public baboonTypeIdentifier() {
        return Operation_ReadMcpTest_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ReadMcpTest_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ReadMcpTest_JsonCodec())
    public static get instance(): Operation_ReadMcpTest_JsonCodec {
        return Operation_ReadMcpTest_JsonCodec.lazyInstance.value
    }
}

export class Operation_ReadMcpTest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ReadMcpTest, writer: BaboonBinWriter): void {
        if (this !== Operation_ReadMcpTest_UEBACodec.lazyInstance.value) {
            Operation_ReadMcpTest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.instanceId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.runId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.afterSequence);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.instanceId);
            BinTools.writeUuid(writer, value.runId);
            BinTools.writeI64(writer, value.afterSequence);
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ReadMcpTest {
        if (this !== Operation_ReadMcpTest_UEBACodec .lazyInstance.value) {
            return Operation_ReadMcpTest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const instanceId = BinTools.readUuid(reader);
        const runId = BinTools.readUuid(reader);
        const afterSequence = BinTools.readI64(reader);
        const limit = BinTools.readI32(reader);
        return new Operation_ReadMcpTest(
            instanceId,
            runId,
            afterSequence,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ReadMcpTest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ReadMcpTest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ReadMcpTest'
    public baboonTypeIdentifier() {
        return Operation_ReadMcpTest_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ReadMcpTest_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ReadMcpTest_UEBACodec())
    public static get instance(): Operation_ReadMcpTest_UEBACodec {
        return Operation_ReadMcpTest_UEBACodec.lazyInstance.value
    }
}

export class Operation_CancelMcpTest implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#CancelMcpTest' as const;
    private readonly _instanceId: string;
    private readonly _runId: string;

    constructor(instanceId: string, runId: string) {
        this._instanceId = instanceId
        this._runId = runId
    }

    public get instanceId(): string {
        return this._instanceId;
    }
    public get runId(): string {
        return this._runId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            instanceId: this._instanceId,
            runId: this._runId
        };
    }

    public with(overrides: {instanceId?: string; runId?: string}): Operation_CancelMcpTest {
        return new Operation_CancelMcpTest(
            'instanceId' in overrides ? overrides.instanceId! : this._instanceId,
            'runId' in overrides ? overrides.runId! : this._runId
        );
    }

    public static fromPlain(obj: {instanceId: string; runId: string}): Operation_CancelMcpTest {
        return new Operation_CancelMcpTest(
            obj.instanceId,
            obj.runId
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CancelMcpTest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CancelMcpTest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CancelMcpTest'
    public baboonTypeIdentifier() {
        return Operation_CancelMcpTest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_CancelMcpTest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_CancelMcpTest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_CancelMcpTest.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CancelMcpTest.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_CancelMcpTest_JsonCodec {
        return Operation_CancelMcpTest_JsonCodec.instance
    }
    public static binCodec(): Operation_CancelMcpTest_UEBACodec {
        return Operation_CancelMcpTest_UEBACodec.instance
    }
}

export class Operation_CancelMcpTest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_CancelMcpTest): unknown {
        if (this !== Operation_CancelMcpTest_JsonCodec.lazyInstance.value) {
          return Operation_CancelMcpTest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "instanceId": value.instanceId,
            "runId": value.runId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_CancelMcpTest {
        if (this !== Operation_CancelMcpTest_JsonCodec .lazyInstance.value) {
            return Operation_CancelMcpTest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_CancelMcpTest (
            obj["instanceId"] as string,
            obj["runId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CancelMcpTest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CancelMcpTest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CancelMcpTest'
    public baboonTypeIdentifier() {
        return Operation_CancelMcpTest_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CancelMcpTest_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_CancelMcpTest_JsonCodec())
    public static get instance(): Operation_CancelMcpTest_JsonCodec {
        return Operation_CancelMcpTest_JsonCodec.lazyInstance.value
    }
}

export class Operation_CancelMcpTest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_CancelMcpTest, writer: BaboonBinWriter): void {
        if (this !== Operation_CancelMcpTest_UEBACodec.lazyInstance.value) {
            Operation_CancelMcpTest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.instanceId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.runId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.instanceId);
            BinTools.writeUuid(writer, value.runId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_CancelMcpTest {
        if (this !== Operation_CancelMcpTest_UEBACodec .lazyInstance.value) {
            return Operation_CancelMcpTest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const instanceId = BinTools.readUuid(reader);
        const runId = BinTools.readUuid(reader);
        return new Operation_CancelMcpTest(
            instanceId,
            runId,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_CancelMcpTest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_CancelMcpTest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#CancelMcpTest'
    public baboonTypeIdentifier() {
        return Operation_CancelMcpTest_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_CancelMcpTest_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_CancelMcpTest_UEBACodec())
    public static get instance(): Operation_CancelMcpTest_UEBACodec {
        return Operation_CancelMcpTest_UEBACodec.lazyInstance.value
    }
}

export class Operation_ActivityClaimOrderSummary implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderSummary' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_ActivityClaimOrderSummary {
        return new Operation_ActivityClaimOrderSummary(
            
        );
    }

    public static fromPlain(obj: {}): Operation_ActivityClaimOrderSummary {
        return new Operation_ActivityClaimOrderSummary(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityClaimOrderSummary.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityClaimOrderSummary.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderSummary'
    public baboonTypeIdentifier() {
        return Operation_ActivityClaimOrderSummary.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ActivityClaimOrderSummary.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ActivityClaimOrderSummary.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ActivityClaimOrderSummary.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityClaimOrderSummary.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ActivityClaimOrderSummary_JsonCodec {
        return Operation_ActivityClaimOrderSummary_JsonCodec.instance
    }
    public static binCodec(): Operation_ActivityClaimOrderSummary_UEBACodec {
        return Operation_ActivityClaimOrderSummary_UEBACodec.instance
    }
}

export class Operation_ActivityClaimOrderSummary_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ActivityClaimOrderSummary): unknown {
        if (this !== Operation_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value) {
          return Operation_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ActivityClaimOrderSummary {
        if (this !== Operation_ActivityClaimOrderSummary_JsonCodec .lazyInstance.value) {
            return Operation_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ActivityClaimOrderSummary (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityClaimOrderSummary_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityClaimOrderSummary_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderSummary'
    public baboonTypeIdentifier() {
        return Operation_ActivityClaimOrderSummary_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityClaimOrderSummary_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ActivityClaimOrderSummary_JsonCodec())
    public static get instance(): Operation_ActivityClaimOrderSummary_JsonCodec {
        return Operation_ActivityClaimOrderSummary_JsonCodec.lazyInstance.value
    }
}

export class Operation_ActivityClaimOrderSummary_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ActivityClaimOrderSummary, writer: BaboonBinWriter): void {
        if (this !== Operation_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value) {
            Operation_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ActivityClaimOrderSummary {
        if (this !== Operation_ActivityClaimOrderSummary_UEBACodec .lazyInstance.value) {
            return Operation_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_ActivityClaimOrderSummary(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityClaimOrderSummary_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityClaimOrderSummary_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderSummary'
    public baboonTypeIdentifier() {
        return Operation_ActivityClaimOrderSummary_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityClaimOrderSummary_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ActivityClaimOrderSummary_UEBACodec())
    public static get instance(): Operation_ActivityClaimOrderSummary_UEBACodec {
        return Operation_ActivityClaimOrderSummary_UEBACodec.lazyInstance.value
    }
}

export class Operation_ActivityClaimOrderJobs implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderJobs' as const;
    private readonly _query: ActivityClaimOrderJobsQuery;

    constructor(query: ActivityClaimOrderJobsQuery) {
        this._query = query
    }

    public get query(): ActivityClaimOrderJobsQuery {
        return this._query;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query
        };
    }

    public with(overrides: {query?: ActivityClaimOrderJobsQuery}): Operation_ActivityClaimOrderJobs {
        return new Operation_ActivityClaimOrderJobs(
            'query' in overrides ? overrides.query! : this._query
        );
    }

    public static fromPlain(obj: {query: ActivityClaimOrderJobsQuery}): Operation_ActivityClaimOrderJobs {
        return new Operation_ActivityClaimOrderJobs(
            obj.query
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityClaimOrderJobs.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityClaimOrderJobs.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderJobs'
    public baboonTypeIdentifier() {
        return Operation_ActivityClaimOrderJobs.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ActivityClaimOrderJobs.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ActivityClaimOrderJobs.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ActivityClaimOrderJobs.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityClaimOrderJobs.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ActivityClaimOrderJobs_JsonCodec {
        return Operation_ActivityClaimOrderJobs_JsonCodec.instance
    }
    public static binCodec(): Operation_ActivityClaimOrderJobs_UEBACodec {
        return Operation_ActivityClaimOrderJobs_UEBACodec.instance
    }
}

export class Operation_ActivityClaimOrderJobs_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ActivityClaimOrderJobs): unknown {
        if (this !== Operation_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value) {
          return Operation_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": ActivityClaimOrderJobsQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ActivityClaimOrderJobs {
        if (this !== Operation_ActivityClaimOrderJobs_JsonCodec .lazyInstance.value) {
            return Operation_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ActivityClaimOrderJobs (
            ActivityClaimOrderJobsQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityClaimOrderJobs_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityClaimOrderJobs_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderJobs'
    public baboonTypeIdentifier() {
        return Operation_ActivityClaimOrderJobs_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityClaimOrderJobs_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ActivityClaimOrderJobs_JsonCodec())
    public static get instance(): Operation_ActivityClaimOrderJobs_JsonCodec {
        return Operation_ActivityClaimOrderJobs_JsonCodec.lazyInstance.value
    }
}

export class Operation_ActivityClaimOrderJobs_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ActivityClaimOrderJobs, writer: BaboonBinWriter): void {
        if (this !== Operation_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value) {
            Operation_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ActivityClaimOrderJobsQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            ActivityClaimOrderJobsQuery_UEBACodec.instance.encode(ctx, value.query, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ActivityClaimOrderJobs {
        if (this !== Operation_ActivityClaimOrderJobs_UEBACodec .lazyInstance.value) {
            return Operation_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = ActivityClaimOrderJobsQuery_UEBACodec.instance.decode(ctx, reader);
        return new Operation_ActivityClaimOrderJobs(
            query,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ActivityClaimOrderJobs_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ActivityClaimOrderJobs_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ActivityClaimOrderJobs'
    public baboonTypeIdentifier() {
        return Operation_ActivityClaimOrderJobs_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ActivityClaimOrderJobs_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ActivityClaimOrderJobs_UEBACodec())
    public static get instance(): Operation_ActivityClaimOrderJobs_UEBACodec {
        return Operation_ActivityClaimOrderJobs_UEBACodec.lazyInstance.value
    }
}

export class Operation_ScopedSearch implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ScopedSearch' as const;
    private readonly _query: SearchQuery;
    private readonly _scope: SearchScope;

    constructor(query: SearchQuery, scope: SearchScope) {
        this._query = query
        this._scope = scope
    }

    public get query(): SearchQuery {
        return this._query;
    }
    public get scope(): SearchScope {
        return this._scope;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query,
            scope: this._scope
        };
    }

    public with(overrides: {query?: SearchQuery; scope?: SearchScope}): Operation_ScopedSearch {
        return new Operation_ScopedSearch(
            'query' in overrides ? overrides.query! : this._query,
            'scope' in overrides ? overrides.scope! : this._scope
        );
    }

    public static fromPlain(obj: {query: SearchQuery; scope: SearchScope}): Operation_ScopedSearch {
        return new Operation_ScopedSearch(
            obj.query,
            obj.scope
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ScopedSearch.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ScopedSearch.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ScopedSearch'
    public baboonTypeIdentifier() {
        return Operation_ScopedSearch.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ScopedSearch.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ScopedSearch.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ScopedSearch.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ScopedSearch.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ScopedSearch_JsonCodec {
        return Operation_ScopedSearch_JsonCodec.instance
    }
    public static binCodec(): Operation_ScopedSearch_UEBACodec {
        return Operation_ScopedSearch_UEBACodec.instance
    }
}

export class Operation_ScopedSearch_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ScopedSearch): unknown {
        if (this !== Operation_ScopedSearch_JsonCodec.lazyInstance.value) {
          return Operation_ScopedSearch_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": SearchQuery_JsonCodec.instance.encode(BaboonCodecContext.Default, value.query),
            "scope": SearchScope_JsonCodec.instance.encode(BaboonCodecContext.Default, value.scope),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ScopedSearch {
        if (this !== Operation_ScopedSearch_JsonCodec .lazyInstance.value) {
            return Operation_ScopedSearch_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ScopedSearch (
            SearchQuery_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["query"]),
            SearchScope_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["scope"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ScopedSearch_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ScopedSearch_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ScopedSearch'
    public baboonTypeIdentifier() {
        return Operation_ScopedSearch_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ScopedSearch_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ScopedSearch_JsonCodec())
    public static get instance(): Operation_ScopedSearch_JsonCodec {
        return Operation_ScopedSearch_JsonCodec.lazyInstance.value
    }
}

export class Operation_ScopedSearch_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ScopedSearch, writer: BaboonBinWriter): void {
        if (this !== Operation_ScopedSearch_UEBACodec.lazyInstance.value) {
            Operation_ScopedSearch_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SearchQuery_UEBACodec.instance.encode(ctx, value.query, buffer);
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
                SearchScope_UEBACodec.instance.encode(ctx, value.scope, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SearchQuery_UEBACodec.instance.encode(ctx, value.query, writer);
            SearchScope_UEBACodec.instance.encode(ctx, value.scope, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ScopedSearch {
        if (this !== Operation_ScopedSearch_UEBACodec .lazyInstance.value) {
            return Operation_ScopedSearch_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = SearchQuery_UEBACodec.instance.decode(ctx, reader);
        const scope = SearchScope_UEBACodec.instance.decode(ctx, reader);
        return new Operation_ScopedSearch(
            query,
            scope,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ScopedSearch_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ScopedSearch_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ScopedSearch'
    public baboonTypeIdentifier() {
        return Operation_ScopedSearch_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ScopedSearch_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ScopedSearch_UEBACodec())
    public static get instance(): Operation_ScopedSearch_UEBACodec {
        return Operation_ScopedSearch_UEBACodec.lazyInstance.value
    }
}

export class Operation_ScopedFacets implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ScopedFacets' as const;
    private readonly _filter: SearchFilter;
    private readonly _scope: SearchScope;

    constructor(filter: SearchFilter, scope: SearchScope) {
        this._filter = filter
        this._scope = scope
    }

    public get filter(): SearchFilter {
        return this._filter;
    }
    public get scope(): SearchScope {
        return this._scope;
    }

    public toJSON(): Record<string, unknown> {
        return {
            filter: this._filter,
            scope: this._scope
        };
    }

    public with(overrides: {filter?: SearchFilter; scope?: SearchScope}): Operation_ScopedFacets {
        return new Operation_ScopedFacets(
            'filter' in overrides ? overrides.filter! : this._filter,
            'scope' in overrides ? overrides.scope! : this._scope
        );
    }

    public static fromPlain(obj: {filter: SearchFilter; scope: SearchScope}): Operation_ScopedFacets {
        return new Operation_ScopedFacets(
            obj.filter,
            obj.scope
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ScopedFacets.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ScopedFacets.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ScopedFacets'
    public baboonTypeIdentifier() {
        return Operation_ScopedFacets.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ScopedFacets.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ScopedFacets.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ScopedFacets.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ScopedFacets.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ScopedFacets_JsonCodec {
        return Operation_ScopedFacets_JsonCodec.instance
    }
    public static binCodec(): Operation_ScopedFacets_UEBACodec {
        return Operation_ScopedFacets_UEBACodec.instance
    }
}

export class Operation_ScopedFacets_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ScopedFacets): unknown {
        if (this !== Operation_ScopedFacets_JsonCodec.lazyInstance.value) {
          return Operation_ScopedFacets_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "filter": SearchFilter_JsonCodec.instance.encode(BaboonCodecContext.Default, value.filter),
            "scope": SearchScope_JsonCodec.instance.encode(BaboonCodecContext.Default, value.scope),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ScopedFacets {
        if (this !== Operation_ScopedFacets_JsonCodec .lazyInstance.value) {
            return Operation_ScopedFacets_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ScopedFacets (
            SearchFilter_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["filter"]),
            SearchScope_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["scope"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ScopedFacets_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ScopedFacets_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ScopedFacets'
    public baboonTypeIdentifier() {
        return Operation_ScopedFacets_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ScopedFacets_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ScopedFacets_JsonCodec())
    public static get instance(): Operation_ScopedFacets_JsonCodec {
        return Operation_ScopedFacets_JsonCodec.lazyInstance.value
    }
}

export class Operation_ScopedFacets_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ScopedFacets, writer: BaboonBinWriter): void {
        if (this !== Operation_ScopedFacets_UEBACodec.lazyInstance.value) {
            Operation_ScopedFacets_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SearchFilter_UEBACodec.instance.encode(ctx, value.filter, buffer);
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
                SearchScope_UEBACodec.instance.encode(ctx, value.scope, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            SearchFilter_UEBACodec.instance.encode(ctx, value.filter, writer);
            SearchScope_UEBACodec.instance.encode(ctx, value.scope, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ScopedFacets {
        if (this !== Operation_ScopedFacets_UEBACodec .lazyInstance.value) {
            return Operation_ScopedFacets_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const filter = SearchFilter_UEBACodec.instance.decode(ctx, reader);
        const scope = SearchScope_UEBACodec.instance.decode(ctx, reader);
        return new Operation_ScopedFacets(
            filter,
            scope,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ScopedFacets_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ScopedFacets_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ScopedFacets'
    public baboonTypeIdentifier() {
        return Operation_ScopedFacets_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ScopedFacets_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ScopedFacets_UEBACodec())
    public static get instance(): Operation_ScopedFacets_UEBACodec {
        return Operation_ScopedFacets_UEBACodec.lazyInstance.value
    }
}

export class Operation_PreviewMassRetry implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#PreviewMassRetry' as const;

    constructor() {
        
    }

    

    public toJSON(): Record<string, unknown> {
        return {
            
        };
    }

    public with(overrides: {}): Operation_PreviewMassRetry {
        return new Operation_PreviewMassRetry(
            
        );
    }

    public static fromPlain(obj: {}): Operation_PreviewMassRetry {
        return new Operation_PreviewMassRetry(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewMassRetry.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewMassRetry.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewMassRetry'
    public baboonTypeIdentifier() {
        return Operation_PreviewMassRetry.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_PreviewMassRetry.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_PreviewMassRetry.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_PreviewMassRetry.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewMassRetry.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_PreviewMassRetry_JsonCodec {
        return Operation_PreviewMassRetry_JsonCodec.instance
    }
    public static binCodec(): Operation_PreviewMassRetry_UEBACodec {
        return Operation_PreviewMassRetry_UEBACodec.instance
    }
}

export class Operation_PreviewMassRetry_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_PreviewMassRetry): unknown {
        if (this !== Operation_PreviewMassRetry_JsonCodec.lazyInstance.value) {
          return Operation_PreviewMassRetry_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_PreviewMassRetry {
        if (this !== Operation_PreviewMassRetry_JsonCodec .lazyInstance.value) {
            return Operation_PreviewMassRetry_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_PreviewMassRetry (
            
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewMassRetry_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewMassRetry_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewMassRetry'
    public baboonTypeIdentifier() {
        return Operation_PreviewMassRetry_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewMassRetry_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_PreviewMassRetry_JsonCodec())
    public static get instance(): Operation_PreviewMassRetry_JsonCodec {
        return Operation_PreviewMassRetry_JsonCodec.lazyInstance.value
    }
}

export class Operation_PreviewMassRetry_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_PreviewMassRetry, writer: BaboonBinWriter): void {
        if (this !== Operation_PreviewMassRetry_UEBACodec.lazyInstance.value) {
            Operation_PreviewMassRetry_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_PreviewMassRetry {
        if (this !== Operation_PreviewMassRetry_UEBACodec .lazyInstance.value) {
            return Operation_PreviewMassRetry_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        
        return new Operation_PreviewMassRetry(
            
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_PreviewMassRetry_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_PreviewMassRetry_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#PreviewMassRetry'
    public baboonTypeIdentifier() {
        return Operation_PreviewMassRetry_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_PreviewMassRetry_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_PreviewMassRetry_UEBACodec())
    public static get instance(): Operation_PreviewMassRetry_UEBACodec {
        return Operation_PreviewMassRetry_UEBACodec.lazyInstance.value
    }
}

export class Operation_ApplyMassRetry implements BaboonAdtMemberMeta, BaboonGeneratedLatest {
    public readonly $type = 'chronicle.api/[chronicle.api/:#Operation]#ApplyMassRetry' as const;
    private readonly _targetProfile: string;
    private readonly _selectionHash: string;
    private readonly _confirm: boolean;

    constructor(targetProfile: string, selectionHash: string, confirm: boolean) {
        this._targetProfile = targetProfile
        this._selectionHash = selectionHash
        this._confirm = confirm
    }

    public get targetProfile(): string {
        return this._targetProfile;
    }
    public get selectionHash(): string {
        return this._selectionHash;
    }
    public get confirm(): boolean {
        return this._confirm;
    }

    public toJSON(): Record<string, unknown> {
        return {
            targetProfile: this._targetProfile,
            selectionHash: this._selectionHash,
            confirm: this._confirm
        };
    }

    public with(overrides: {targetProfile?: string; selectionHash?: string; confirm?: boolean}): Operation_ApplyMassRetry {
        return new Operation_ApplyMassRetry(
            'targetProfile' in overrides ? overrides.targetProfile! : this._targetProfile,
            'selectionHash' in overrides ? overrides.selectionHash! : this._selectionHash,
            'confirm' in overrides ? overrides.confirm! : this._confirm
        );
    }

    public static fromPlain(obj: {targetProfile: string; selectionHash: string; confirm: boolean}): Operation_ApplyMassRetry {
        return new Operation_ApplyMassRetry(
            obj.targetProfile,
            obj.selectionHash,
            obj.confirm
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyMassRetry.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyMassRetry.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyMassRetry'
    public baboonTypeIdentifier() {
        return Operation_ApplyMassRetry.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Operation_ApplyMassRetry.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Operation_ApplyMassRetry.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Operation_ApplyMassRetry.BaboonMinReaderVersions
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyMassRetry.BaboonAdtTypeIdentifier
    }
    
    public static jsonCodec(): Operation_ApplyMassRetry_JsonCodec {
        return Operation_ApplyMassRetry_JsonCodec.instance
    }
    public static binCodec(): Operation_ApplyMassRetry_UEBACodec {
        return Operation_ApplyMassRetry_UEBACodec.instance
    }
}

export class Operation_ApplyMassRetry_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ApplyMassRetry): unknown {
        if (this !== Operation_ApplyMassRetry_JsonCodec.lazyInstance.value) {
          return Operation_ApplyMassRetry_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "targetProfile": value.targetProfile,
            "selectionHash": value.selectionHash,
            "confirm": value.confirm,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation_ApplyMassRetry {
        if (this !== Operation_ApplyMassRetry_JsonCodec .lazyInstance.value) {
            return Operation_ApplyMassRetry_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Operation_ApplyMassRetry (
            obj["targetProfile"] as string,
            obj["selectionHash"] as string,
            obj["confirm"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyMassRetry_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyMassRetry_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyMassRetry'
    public baboonTypeIdentifier() {
        return Operation_ApplyMassRetry_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyMassRetry_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ApplyMassRetry_JsonCodec())
    public static get instance(): Operation_ApplyMassRetry_JsonCodec {
        return Operation_ApplyMassRetry_JsonCodec.lazyInstance.value
    }
}

export class Operation_ApplyMassRetry_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation_ApplyMassRetry, writer: BaboonBinWriter): void {
        if (this !== Operation_ApplyMassRetry_UEBACodec.lazyInstance.value) {
            Operation_ApplyMassRetry_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.targetProfile);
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
                BinTools.writeString(buffer, value.selectionHash);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.confirm);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.targetProfile);
            BinTools.writeString(writer, value.selectionHash);
            BinTools.writeBool(writer, value.confirm);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation_ApplyMassRetry {
        if (this !== Operation_ApplyMassRetry_UEBACodec .lazyInstance.value) {
            return Operation_ApplyMassRetry_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const targetProfile = BinTools.readString(reader);
        const selectionHash = BinTools.readString(reader);
        const confirm = BinTools.readBool(reader);
        return new Operation_ApplyMassRetry(
            targetProfile,
            selectionHash,
            confirm,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_ApplyMassRetry_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_ApplyMassRetry_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/[chronicle.api/:#Operation]#ApplyMassRetry'
    public baboonTypeIdentifier() {
        return Operation_ApplyMassRetry_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_ApplyMassRetry_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_ApplyMassRetry_UEBACodec())
    public static get instance(): Operation_ApplyMassRetry_UEBACodec {
        return Operation_ApplyMassRetry_UEBACodec.lazyInstance.value
    }
}


export class Operation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Operation): unknown {
        if (this !== Operation_JsonCodec.lazyInstance.value) {
          return Operation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        if (value instanceof Operation_Hello) {
                return { "Hello": Operation_Hello_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Ping) {
                return { "Ping": Operation_Ping_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Pong) {
                return { "Pong": Operation_Pong_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Whoami) {
                return { "Whoami": Operation_Whoami_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Search) {
                return { "Search": Operation_Search_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_GetSession) {
                return { "GetSession": Operation_GetSession_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_GetChunks) {
                return { "GetChunks": Operation_GetChunks_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_GetMessages) {
                return { "GetMessages": Operation_GetMessages_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_SearchSessionMessages) {
                return { "SearchSessionMessages": Operation_SearchSessionMessages_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ReadMessageContext) {
                return { "ReadMessageContext": Operation_ReadMessageContext_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_GetRaw) {
                return { "GetRaw": Operation_GetRaw_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Related) {
                return { "Related": Operation_Related_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Facets) {
                return { "Facets": Operation_Facets_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_CollectionStatus) {
                return { "CollectionStatus": Operation_CollectionStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_IngestStatus) {
                return { "IngestStatus": Operation_IngestStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_RetryJob) {
                return { "RetryJob": Operation_RetryJob_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ListTokens) {
                return { "ListTokens": Operation_ListTokens_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_MintToken) {
                return { "MintToken": Operation_MintToken_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_RevokeToken) {
                return { "RevokeToken": Operation_RevokeToken_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ListGroups) {
                return { "ListGroups": Operation_ListGroups_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_CreateGroup) {
                return { "CreateGroup": Operation_CreateGroup_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Invite) {
                return { "Invite": Operation_Invite_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_AcceptInvite) {
                return { "AcceptInvite": Operation_AcceptInvite_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_RemoveMember) {
                return { "RemoveMember": Operation_RemoveMember_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_LeaveGroup) {
                return { "LeaveGroup": Operation_LeaveGroup_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_DeleteGroup) {
                return { "DeleteGroup": Operation_DeleteGroup_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Receipt) {
                return { "Receipt": Operation_Receipt_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Purge) {
                return { "Purge": Operation_Purge_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Logout) {
                return { "Logout": Operation_Logout_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Archive) {
                return { "Archive": Operation_Archive_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ArchiveSearch) {
                return { "ArchiveSearch": Operation_ArchiveSearch_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_Activity) {
                return { "Activity": Operation_Activity_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ActivityJobs) {
                return { "ActivityJobs": Operation_ActivityJobs_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_LocateMessage) {
                return { "LocateMessage": Operation_LocateMessage_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_PreviewRetryFailed) {
                return { "PreviewRetryFailed": Operation_PreviewRetryFailed_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ApplyRetryFailed) {
                return { "ApplyRetryFailed": Operation_ApplyRetryFailed_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ExpressionHints) {
                return { "ExpressionHints": Operation_ExpressionHints_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ModelUsage) {
                return { "ModelUsage": Operation_ModelUsage_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_GetPassages) {
                return { "GetPassages": Operation_GetPassages_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_GetPassageSpans) {
                return { "GetPassageSpans": Operation_GetPassageSpans_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_PreviewOwnerReindex) {
                return { "PreviewOwnerReindex": Operation_PreviewOwnerReindex_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ApplyOwnerReindex) {
                return { "ApplyOwnerReindex": Operation_ApplyOwnerReindex_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_GetReindexStatus) {
                return { "GetReindexStatus": Operation_GetReindexStatus_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_McpTestTools) {
                return { "McpTestTools": Operation_McpTestTools_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_StartMcpTest) {
                return { "StartMcpTest": Operation_StartMcpTest_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ReadMcpTest) {
                return { "ReadMcpTest": Operation_ReadMcpTest_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_CancelMcpTest) {
                return { "CancelMcpTest": Operation_CancelMcpTest_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ActivityClaimOrderSummary) {
                return { "ActivityClaimOrderSummary": Operation_ActivityClaimOrderSummary_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ActivityClaimOrderJobs) {
                return { "ActivityClaimOrderJobs": Operation_ActivityClaimOrderJobs_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ScopedSearch) {
                return { "ScopedSearch": Operation_ScopedSearch_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ScopedFacets) {
                return { "ScopedFacets": Operation_ScopedFacets_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_PreviewMassRetry) {
                return { "PreviewMassRetry": Operation_PreviewMassRetry_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
            if (value instanceof Operation_ApplyMassRetry) {
                return { "ApplyMassRetry": Operation_ApplyMassRetry_JsonCodec.instance.encode(BaboonCodecContext.Default, value) }
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Operation {
        if (this !== Operation_JsonCodec .lazyInstance.value) {
            return Operation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        const key = Object.keys(obj)[0];
        switch (key) {
            case "Hello": return Operation_Hello_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Ping": return Operation_Ping_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Pong": return Operation_Pong_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Whoami": return Operation_Whoami_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Search": return Operation_Search_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetSession": return Operation_GetSession_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetChunks": return Operation_GetChunks_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetMessages": return Operation_GetMessages_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "SearchSessionMessages": return Operation_SearchSessionMessages_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ReadMessageContext": return Operation_ReadMessageContext_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetRaw": return Operation_GetRaw_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Related": return Operation_Related_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Facets": return Operation_Facets_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "CollectionStatus": return Operation_CollectionStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "IngestStatus": return Operation_IngestStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "RetryJob": return Operation_RetryJob_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ListTokens": return Operation_ListTokens_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "MintToken": return Operation_MintToken_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "RevokeToken": return Operation_RevokeToken_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ListGroups": return Operation_ListGroups_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "CreateGroup": return Operation_CreateGroup_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Invite": return Operation_Invite_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "AcceptInvite": return Operation_AcceptInvite_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "RemoveMember": return Operation_RemoveMember_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "LeaveGroup": return Operation_LeaveGroup_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "DeleteGroup": return Operation_DeleteGroup_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Receipt": return Operation_Receipt_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Purge": return Operation_Purge_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Logout": return Operation_Logout_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Archive": return Operation_Archive_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ArchiveSearch": return Operation_ArchiveSearch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "Activity": return Operation_Activity_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityJobs": return Operation_ActivityJobs_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "LocateMessage": return Operation_LocateMessage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "PreviewRetryFailed": return Operation_PreviewRetryFailed_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ApplyRetryFailed": return Operation_ApplyRetryFailed_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ExpressionHints": return Operation_ExpressionHints_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ModelUsage": return Operation_ModelUsage_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetPassages": return Operation_GetPassages_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetPassageSpans": return Operation_GetPassageSpans_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "PreviewOwnerReindex": return Operation_PreviewOwnerReindex_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ApplyOwnerReindex": return Operation_ApplyOwnerReindex_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "GetReindexStatus": return Operation_GetReindexStatus_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "McpTestTools": return Operation_McpTestTools_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "StartMcpTest": return Operation_StartMcpTest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ReadMcpTest": return Operation_ReadMcpTest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "CancelMcpTest": return Operation_CancelMcpTest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityClaimOrderSummary": return Operation_ActivityClaimOrderSummary_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ActivityClaimOrderJobs": return Operation_ActivityClaimOrderJobs_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ScopedSearch": return Operation_ScopedSearch_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ScopedFacets": return Operation_ScopedFacets_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "PreviewMassRetry": return Operation_PreviewMassRetry_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
                case "ApplyMassRetry": return Operation_ApplyMassRetry_JsonCodec.instance.decode(BaboonCodecContext.Default, obj[key])
            default: throw new Error("Unknown ADT branch: " + key);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonTypeIdentifier() {
        return Operation_JsonCodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_JsonCodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_JsonCodec())
    public static get instance(): Operation_JsonCodec {
        return Operation_JsonCodec.lazyInstance.value
    }
}

export class Operation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Operation, writer: BaboonBinWriter): void {
        if (this !== Operation_UEBACodec.lazyInstance.value) {
            Operation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (value instanceof Operation_Hello) {
                BinTools.writeByte(writer, 0);
                Operation_Hello_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Ping) {
                BinTools.writeByte(writer, 1);
                Operation_Ping_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Pong) {
                BinTools.writeByte(writer, 2);
                Operation_Pong_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Whoami) {
                BinTools.writeByte(writer, 3);
                Operation_Whoami_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Search) {
                BinTools.writeByte(writer, 4);
                Operation_Search_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_GetSession) {
                BinTools.writeByte(writer, 5);
                Operation_GetSession_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_GetChunks) {
                BinTools.writeByte(writer, 6);
                Operation_GetChunks_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_GetMessages) {
                BinTools.writeByte(writer, 7);
                Operation_GetMessages_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_SearchSessionMessages) {
                BinTools.writeByte(writer, 8);
                Operation_SearchSessionMessages_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ReadMessageContext) {
                BinTools.writeByte(writer, 9);
                Operation_ReadMessageContext_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_GetRaw) {
                BinTools.writeByte(writer, 10);
                Operation_GetRaw_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Related) {
                BinTools.writeByte(writer, 11);
                Operation_Related_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Facets) {
                BinTools.writeByte(writer, 12);
                Operation_Facets_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_CollectionStatus) {
                BinTools.writeByte(writer, 13);
                Operation_CollectionStatus_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_IngestStatus) {
                BinTools.writeByte(writer, 14);
                Operation_IngestStatus_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_RetryJob) {
                BinTools.writeByte(writer, 15);
                Operation_RetryJob_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ListTokens) {
                BinTools.writeByte(writer, 16);
                Operation_ListTokens_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_MintToken) {
                BinTools.writeByte(writer, 17);
                Operation_MintToken_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_RevokeToken) {
                BinTools.writeByte(writer, 18);
                Operation_RevokeToken_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ListGroups) {
                BinTools.writeByte(writer, 19);
                Operation_ListGroups_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_CreateGroup) {
                BinTools.writeByte(writer, 20);
                Operation_CreateGroup_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Invite) {
                BinTools.writeByte(writer, 21);
                Operation_Invite_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_AcceptInvite) {
                BinTools.writeByte(writer, 22);
                Operation_AcceptInvite_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_RemoveMember) {
                BinTools.writeByte(writer, 23);
                Operation_RemoveMember_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_LeaveGroup) {
                BinTools.writeByte(writer, 24);
                Operation_LeaveGroup_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_DeleteGroup) {
                BinTools.writeByte(writer, 25);
                Operation_DeleteGroup_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Receipt) {
                BinTools.writeByte(writer, 26);
                Operation_Receipt_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Purge) {
                BinTools.writeByte(writer, 27);
                Operation_Purge_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Logout) {
                BinTools.writeByte(writer, 28);
                Operation_Logout_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Archive) {
                BinTools.writeByte(writer, 29);
                Operation_Archive_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ArchiveSearch) {
                BinTools.writeByte(writer, 30);
                Operation_ArchiveSearch_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_Activity) {
                BinTools.writeByte(writer, 31);
                Operation_Activity_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ActivityJobs) {
                BinTools.writeByte(writer, 32);
                Operation_ActivityJobs_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_LocateMessage) {
                BinTools.writeByte(writer, 33);
                Operation_LocateMessage_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_PreviewRetryFailed) {
                BinTools.writeByte(writer, 34);
                Operation_PreviewRetryFailed_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ApplyRetryFailed) {
                BinTools.writeByte(writer, 35);
                Operation_ApplyRetryFailed_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ExpressionHints) {
                BinTools.writeByte(writer, 36);
                Operation_ExpressionHints_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ModelUsage) {
                BinTools.writeByte(writer, 37);
                Operation_ModelUsage_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_GetPassages) {
                BinTools.writeByte(writer, 38);
                Operation_GetPassages_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_GetPassageSpans) {
                BinTools.writeByte(writer, 39);
                Operation_GetPassageSpans_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_PreviewOwnerReindex) {
                BinTools.writeByte(writer, 40);
                Operation_PreviewOwnerReindex_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ApplyOwnerReindex) {
                BinTools.writeByte(writer, 41);
                Operation_ApplyOwnerReindex_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_GetReindexStatus) {
                BinTools.writeByte(writer, 42);
                Operation_GetReindexStatus_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_McpTestTools) {
                BinTools.writeByte(writer, 43);
                Operation_McpTestTools_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_StartMcpTest) {
                BinTools.writeByte(writer, 44);
                Operation_StartMcpTest_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ReadMcpTest) {
                BinTools.writeByte(writer, 45);
                Operation_ReadMcpTest_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_CancelMcpTest) {
                BinTools.writeByte(writer, 46);
                Operation_CancelMcpTest_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ActivityClaimOrderSummary) {
                BinTools.writeByte(writer, 47);
                Operation_ActivityClaimOrderSummary_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ActivityClaimOrderJobs) {
                BinTools.writeByte(writer, 48);
                Operation_ActivityClaimOrderJobs_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ScopedSearch) {
                BinTools.writeByte(writer, 49);
                Operation_ScopedSearch_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ScopedFacets) {
                BinTools.writeByte(writer, 50);
                Operation_ScopedFacets_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_PreviewMassRetry) {
                BinTools.writeByte(writer, 51);
                Operation_PreviewMassRetry_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
            if (value instanceof Operation_ApplyMassRetry) {
                BinTools.writeByte(writer, 52);
                Operation_ApplyMassRetry_UEBACodec.instance.encode(ctx, value, writer);
                return;
            }
        throw new Error("Unhandled ADT branch: " + (value as {constructor?: {name?: string}}).constructor?.name);
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Operation {
        if (this !== Operation_UEBACodec .lazyInstance.value) {
            return Operation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return Operation_Hello_UEBACodec.instance.decode(ctx, reader)
                case 1: return Operation_Ping_UEBACodec.instance.decode(ctx, reader)
                case 2: return Operation_Pong_UEBACodec.instance.decode(ctx, reader)
                case 3: return Operation_Whoami_UEBACodec.instance.decode(ctx, reader)
                case 4: return Operation_Search_UEBACodec.instance.decode(ctx, reader)
                case 5: return Operation_GetSession_UEBACodec.instance.decode(ctx, reader)
                case 6: return Operation_GetChunks_UEBACodec.instance.decode(ctx, reader)
                case 7: return Operation_GetMessages_UEBACodec.instance.decode(ctx, reader)
                case 8: return Operation_SearchSessionMessages_UEBACodec.instance.decode(ctx, reader)
                case 9: return Operation_ReadMessageContext_UEBACodec.instance.decode(ctx, reader)
                case 10: return Operation_GetRaw_UEBACodec.instance.decode(ctx, reader)
                case 11: return Operation_Related_UEBACodec.instance.decode(ctx, reader)
                case 12: return Operation_Facets_UEBACodec.instance.decode(ctx, reader)
                case 13: return Operation_CollectionStatus_UEBACodec.instance.decode(ctx, reader)
                case 14: return Operation_IngestStatus_UEBACodec.instance.decode(ctx, reader)
                case 15: return Operation_RetryJob_UEBACodec.instance.decode(ctx, reader)
                case 16: return Operation_ListTokens_UEBACodec.instance.decode(ctx, reader)
                case 17: return Operation_MintToken_UEBACodec.instance.decode(ctx, reader)
                case 18: return Operation_RevokeToken_UEBACodec.instance.decode(ctx, reader)
                case 19: return Operation_ListGroups_UEBACodec.instance.decode(ctx, reader)
                case 20: return Operation_CreateGroup_UEBACodec.instance.decode(ctx, reader)
                case 21: return Operation_Invite_UEBACodec.instance.decode(ctx, reader)
                case 22: return Operation_AcceptInvite_UEBACodec.instance.decode(ctx, reader)
                case 23: return Operation_RemoveMember_UEBACodec.instance.decode(ctx, reader)
                case 24: return Operation_LeaveGroup_UEBACodec.instance.decode(ctx, reader)
                case 25: return Operation_DeleteGroup_UEBACodec.instance.decode(ctx, reader)
                case 26: return Operation_Receipt_UEBACodec.instance.decode(ctx, reader)
                case 27: return Operation_Purge_UEBACodec.instance.decode(ctx, reader)
                case 28: return Operation_Logout_UEBACodec.instance.decode(ctx, reader)
                case 29: return Operation_Archive_UEBACodec.instance.decode(ctx, reader)
                case 30: return Operation_ArchiveSearch_UEBACodec.instance.decode(ctx, reader)
                case 31: return Operation_Activity_UEBACodec.instance.decode(ctx, reader)
                case 32: return Operation_ActivityJobs_UEBACodec.instance.decode(ctx, reader)
                case 33: return Operation_LocateMessage_UEBACodec.instance.decode(ctx, reader)
                case 34: return Operation_PreviewRetryFailed_UEBACodec.instance.decode(ctx, reader)
                case 35: return Operation_ApplyRetryFailed_UEBACodec.instance.decode(ctx, reader)
                case 36: return Operation_ExpressionHints_UEBACodec.instance.decode(ctx, reader)
                case 37: return Operation_ModelUsage_UEBACodec.instance.decode(ctx, reader)
                case 38: return Operation_GetPassages_UEBACodec.instance.decode(ctx, reader)
                case 39: return Operation_GetPassageSpans_UEBACodec.instance.decode(ctx, reader)
                case 40: return Operation_PreviewOwnerReindex_UEBACodec.instance.decode(ctx, reader)
                case 41: return Operation_ApplyOwnerReindex_UEBACodec.instance.decode(ctx, reader)
                case 42: return Operation_GetReindexStatus_UEBACodec.instance.decode(ctx, reader)
                case 43: return Operation_McpTestTools_UEBACodec.instance.decode(ctx, reader)
                case 44: return Operation_StartMcpTest_UEBACodec.instance.decode(ctx, reader)
                case 45: return Operation_ReadMcpTest_UEBACodec.instance.decode(ctx, reader)
                case 46: return Operation_CancelMcpTest_UEBACodec.instance.decode(ctx, reader)
                case 47: return Operation_ActivityClaimOrderSummary_UEBACodec.instance.decode(ctx, reader)
                case 48: return Operation_ActivityClaimOrderJobs_UEBACodec.instance.decode(ctx, reader)
                case 49: return Operation_ScopedSearch_UEBACodec.instance.decode(ctx, reader)
                case 50: return Operation_ScopedFacets_UEBACodec.instance.decode(ctx, reader)
                case 51: return Operation_PreviewMassRetry_UEBACodec.instance.decode(ctx, reader)
                case 52: return Operation_ApplyMassRetry_UEBACodec.instance.decode(ctx, reader)
            default: throw new Error("Unknown ADT branch tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Operation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Operation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonTypeIdentifier() {
        return Operation_UEBACodec.BaboonTypeIdentifier
    }
    public static readonly BaboonAdtTypeIdentifier = 'chronicle.api/:#Operation'
    public baboonAdtTypeIdentifier() {
        return Operation_UEBACodec.BaboonAdtTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Operation_UEBACodec())
    public static get instance(): Operation_UEBACodec {
        return Operation_UEBACodec.lazyInstance.value
    }
}