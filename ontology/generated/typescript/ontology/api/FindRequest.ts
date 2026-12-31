import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {DefinitionKind, DefinitionKind_JsonCodec, DefinitionKind_UEBACodec} from './DefinitionKind.js'

export class FindRequest implements BaboonGeneratedLatest {
    private readonly _scope: string;
    private readonly _kind: DefinitionKind | undefined;
    private readonly _query: string;
    private readonly _cursor: string | undefined;
    private readonly _limit: number;

    constructor(scope: string, kind: DefinitionKind | undefined, query: string, cursor: string | undefined, limit: number) {
        this._scope = scope
        this._kind = kind
        this._query = query
        this._cursor = cursor
        this._limit = limit
    }

    public get scope(): string {
        return this._scope;
    }
    public get kind(): DefinitionKind | undefined {
        return this._kind;
    }
    public get query(): string {
        return this._query;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            scope: this._scope,
            kind: this._kind !== undefined ? this._kind : undefined,
            query: this._query,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            limit: this._limit
        };
    }

    public with(overrides: {scope?: string; kind?: DefinitionKind | undefined; query?: string; cursor?: string | undefined; limit?: number}): FindRequest {
        return new FindRequest(
            'scope' in overrides ? overrides.scope! : this._scope,
            'kind' in overrides ? overrides.kind! : this._kind,
            'query' in overrides ? overrides.query! : this._query,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {scope: string; kind: DefinitionKind | undefined; query: string; cursor: string | undefined; limit: number}): FindRequest {
        return new FindRequest(
            obj.scope,
            obj.kind,
            obj.query,
            obj.cursor,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return FindRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return FindRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#FindRequest'
    public baboonTypeIdentifier() {
        return FindRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return FindRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return FindRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return FindRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): FindRequest_JsonCodec {
        return FindRequest_JsonCodec.instance
    }
    public static binCodec(): FindRequest_UEBACodec {
        return FindRequest_UEBACodec.instance
    }
}

export class FindRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindRequest): unknown {
        if (this !== FindRequest_JsonCodec.lazyInstance.value) {
          return FindRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "scope": value.scope,
            "kind": value.kind === undefined ? null : DefinitionKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "query": value.query,
            "cursor": value.cursor === undefined ? null : value.cursor,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindRequest {
        if (this !== FindRequest_JsonCodec .lazyInstance.value) {
            return FindRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindRequest (
            obj["scope"] as string,
            obj["kind"] === undefined || obj["kind"] === null ? undefined : obj["kind"] === undefined || obj["kind"] === null ? undefined : DefinitionKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]),
            obj["query"] as string,
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return FindRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return FindRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#FindRequest'
    public baboonTypeIdentifier() {
        return FindRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindRequest_JsonCodec())
    public static get instance(): FindRequest_JsonCodec {
        return FindRequest_JsonCodec.lazyInstance.value
    }
}

export class FindRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: FindRequest, writer: BaboonBinWriter): void {
        if (this !== FindRequest_UEBACodec.lazyInstance.value) {
            FindRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.scope);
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
                if (value.kind === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                DefinitionKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.query);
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
            BinTools.writeString(writer, value.scope);
            if (value.kind === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                DefinitionKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            }
            BinTools.writeString(writer, value.query);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): FindRequest {
        if (this !== FindRequest_UEBACodec .lazyInstance.value) {
            return FindRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const scope = BinTools.readString(reader);
        const kind = (!BinTools.readBool(reader) ? undefined : DefinitionKind_UEBACodec.instance.decode(ctx, reader));
        const query = BinTools.readString(reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = BinTools.readI32(reader);
        return new FindRequest(
            scope,
            kind,
            query,
            cursor,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return FindRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return FindRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#FindRequest'
    public baboonTypeIdentifier() {
        return FindRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindRequest_UEBACodec())
    public static get instance(): FindRequest_UEBACodec {
        return FindRequest_UEBACodec.lazyInstance.value
    }
}