import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchSort, SearchSort_JsonCodec, SearchSort_UEBACodec} from './SearchSort.js'

export class SearchRequest implements BaboonGeneratedLatest {
    private readonly _query: string;
    private readonly _project: string | undefined;
    private readonly _limit: number;
    private readonly _cursor: string | undefined;
    private readonly _sort: SearchSort;

    constructor(query: string, project: string | undefined, limit: number, cursor: string | undefined, sort: SearchSort) {
        this._query = query
        this._project = project
        this._limit = limit
        this._cursor = cursor
        this._sort = sort
    }

    public get query(): string {
        return this._query;
    }
    public get project(): string | undefined {
        return this._project;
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

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query,
            project: this._project !== undefined ? this._project : undefined,
            limit: this._limit,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            sort: this._sort
        };
    }

    public with(overrides: {query?: string; project?: string | undefined; limit?: number; cursor?: string | undefined; sort?: SearchSort}): SearchRequest {
        return new SearchRequest(
            'query' in overrides ? overrides.query! : this._query,
            'project' in overrides ? overrides.project! : this._project,
            'limit' in overrides ? overrides.limit! : this._limit,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'sort' in overrides ? overrides.sort! : this._sort
        );
    }

    public static fromPlain(obj: {query: string; project: string | undefined; limit: number; cursor: string | undefined; sort: SearchSort}): SearchRequest {
        return new SearchRequest(
            obj.query,
            obj.project,
            obj.limit,
            obj.cursor,
            obj.sort
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return SearchRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#SearchRequest'
    public baboonTypeIdentifier() {
        return SearchRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SearchRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SearchRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SearchRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchRequest_JsonCodec {
        return SearchRequest_JsonCodec.instance
    }
    public static binCodec(): SearchRequest_UEBACodec {
        return SearchRequest_UEBACodec.instance
    }
}

export class SearchRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchRequest): unknown {
        if (this !== SearchRequest_JsonCodec.lazyInstance.value) {
          return SearchRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": value.query,
            "project": value.project === undefined ? null : value.project,
            "limit": value.limit,
            "cursor": value.cursor === undefined ? null : value.cursor,
            "sort": SearchSort_JsonCodec.instance.encode(BaboonCodecContext.Default, value.sort),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchRequest {
        if (this !== SearchRequest_JsonCodec .lazyInstance.value) {
            return SearchRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchRequest (
            obj["query"] as string,
            obj["project"] === undefined || obj["project"] === null ? undefined : obj["project"] === undefined || obj["project"] === null ? undefined : obj["project"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            SearchSort_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["sort"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return SearchRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#SearchRequest'
    public baboonTypeIdentifier() {
        return SearchRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchRequest_JsonCodec())
    public static get instance(): SearchRequest_JsonCodec {
        return SearchRequest_JsonCodec.lazyInstance.value
    }
}

export class SearchRequest_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchRequest, writer: BaboonBinWriter): void {
        if (this !== SearchRequest_UEBACodec.lazyInstance.value) {
            SearchRequest_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.project === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.project);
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.query);
            if (value.project === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.project);
            }
            BinTools.writeI32(writer, value.limit);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            SearchSort_UEBACodec.instance.encode(ctx, value.sort, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchRequest {
        if (this !== SearchRequest_UEBACodec .lazyInstance.value) {
            return SearchRequest_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = BinTools.readString(reader);
        const project = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = BinTools.readI32(reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const sort = SearchSort_UEBACodec.instance.decode(ctx, reader);
        return new SearchRequest(
            query,
            project,
            limit,
            cursor,
            sort,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchRequest_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return SearchRequest_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#SearchRequest'
    public baboonTypeIdentifier() {
        return SearchRequest_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchRequest_UEBACodec())
    public static get instance(): SearchRequest_UEBACodec {
        return SearchRequest_UEBACodec.lazyInstance.value
    }
}