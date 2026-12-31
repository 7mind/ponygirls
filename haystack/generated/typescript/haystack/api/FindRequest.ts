import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchSort, SearchSort_JsonCodec, SearchSort_UEBACodec} from './SearchSort.js'

export class FindRequest implements BaboonGeneratedLatest {
    private readonly _query: string;
    private readonly _limit: number;
    private readonly _cursor: string | undefined;
    private readonly _sort: SearchSort;
    private readonly _preferRelevance: boolean;
    private readonly _evidence: boolean;

    constructor(query: string, limit: number, cursor: string | undefined, sort: SearchSort, preferRelevance: boolean, evidence: boolean) {
        this._query = query
        this._limit = limit
        this._cursor = cursor
        this._sort = sort
        this._preferRelevance = preferRelevance
        this._evidence = evidence
    }

    public get query(): string {
        return this._query;
    }
    public get limit(): number {
        return this._limit;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }
    public get sort(): SearchSort {
        return this._sort;
    }
    public get preferRelevance(): boolean {
        return this._preferRelevance;
    }
    public get evidence(): boolean {
        return this._evidence;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query,
            limit: this._limit,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            sort: this._sort,
            preferRelevance: this._preferRelevance,
            evidence: this._evidence
        };
    }

    public with(overrides: {query?: string; limit?: number; cursor?: string | undefined; sort?: SearchSort; preferRelevance?: boolean; evidence?: boolean}): FindRequest {
        return new FindRequest(
            'query' in overrides ? overrides.query! : this._query,
            'limit' in overrides ? overrides.limit! : this._limit,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'sort' in overrides ? overrides.sort! : this._sort,
            'preferRelevance' in overrides ? overrides.preferRelevance! : this._preferRelevance,
            'evidence' in overrides ? overrides.evidence! : this._evidence
        );
    }

    public static fromPlain(obj: {query: string; limit: number; cursor: string | undefined; sort: SearchSort; preferRelevance: boolean; evidence: boolean}): FindRequest {
        return new FindRequest(
            obj.query,
            obj.limit,
            obj.cursor,
            obj.sort,
            obj.preferRelevance,
            obj.evidence
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindRequest'
    public baboonTypeIdentifier() {
        return FindRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return FindRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return FindRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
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
            "query": value.query,
            "limit": value.limit,
            "cursor": value.cursor === undefined ? null : value.cursor,
            "sort": SearchSort_JsonCodec.instance.encode(BaboonCodecContext.Default, value.sort),
            "preferRelevance": value.preferRelevance,
            "evidence": value.evidence,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindRequest {
        if (this !== FindRequest_JsonCodec .lazyInstance.value) {
            return FindRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindRequest (
            obj["query"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            SearchSort_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["sort"]),
            obj["preferRelevance"] as boolean,
            obj["evidence"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindRequest'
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
                BinTools.writeString(buffer, value.query);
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                SearchSort_UEBACodec.instance.encode(ctx, value.sort, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.preferRelevance);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.evidence);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.query);
            BinTools.writeI32(writer, value.limit);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            SearchSort_UEBACodec.instance.encode(ctx, value.sort, writer);
            BinTools.writeBool(writer, value.preferRelevance);
            BinTools.writeBool(writer, value.evidence);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): FindRequest {
        if (this !== FindRequest_UEBACodec .lazyInstance.value) {
            return FindRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = BinTools.readString(reader);
        const limit = BinTools.readI32(reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const sort = SearchSort_UEBACodec.instance.decode(ctx, reader);
        const preferRelevance = BinTools.readBool(reader);
        const evidence = BinTools.readBool(reader);
        return new FindRequest(
            query,
            limit,
            cursor,
            sort,
            preferRelevance,
            evidence,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindRequest'
    public baboonTypeIdentifier() {
        return FindRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindRequest_UEBACodec())
    public static get instance(): FindRequest_UEBACodec {
        return FindRequest_UEBACodec.lazyInstance.value
    }
}