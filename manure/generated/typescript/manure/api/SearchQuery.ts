import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchFilter, SearchFilter_JsonCodec, SearchFilter_UEBACodec} from './SearchFilter.js'
import {SearchMode, SearchMode_JsonCodec, SearchMode_UEBACodec} from './SearchMode.js'

export class SearchQuery implements BaboonGeneratedLatest {
    private readonly _query: string;
    private readonly _mode: SearchMode;
    private readonly _filter: SearchFilter;
    private readonly _limit: number;
    private readonly _cursor: string | undefined;

    constructor(query: string, mode: SearchMode, filter: SearchFilter, limit: number, cursor: string | undefined) {
        this._query = query
        this._mode = mode
        this._filter = filter
        this._limit = limit
        this._cursor = cursor
    }

    public get query(): string {
        return this._query;
    }
    public get mode(): SearchMode {
        return this._mode;
    }
    public get filter(): SearchFilter {
        return this._filter;
    }
    public get limit(): number {
        return this._limit;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }

    public toJSON(): Record<string, unknown> {
        return {
            query: this._query,
            mode: this._mode,
            filter: this._filter,
            limit: this._limit,
            cursor: this._cursor !== undefined ? this._cursor : undefined
        };
    }

    public with(overrides: {query?: string; mode?: SearchMode; filter?: SearchFilter; limit?: number; cursor?: string | undefined}): SearchQuery {
        return new SearchQuery(
            'query' in overrides ? overrides.query! : this._query,
            'mode' in overrides ? overrides.mode! : this._mode,
            'filter' in overrides ? overrides.filter! : this._filter,
            'limit' in overrides ? overrides.limit! : this._limit,
            'cursor' in overrides ? overrides.cursor! : this._cursor
        );
    }

    public static fromPlain(obj: {query: string; mode: SearchMode; filter: SearchFilter; limit: number; cursor: string | undefined}): SearchQuery {
        return new SearchQuery(
            obj.query,
            obj.mode,
            obj.filter,
            obj.limit,
            obj.cursor
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchQuery.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchQuery.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchQuery'
    public baboonTypeIdentifier() {
        return SearchQuery.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SearchQuery.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SearchQuery.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SearchQuery.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchQuery_JsonCodec {
        return SearchQuery_JsonCodec.instance
    }
    public static binCodec(): SearchQuery_UEBACodec {
        return SearchQuery_UEBACodec.instance
    }
}

export class SearchQuery_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchQuery): unknown {
        if (this !== SearchQuery_JsonCodec.lazyInstance.value) {
          return SearchQuery_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "query": value.query,
            "mode": SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "filter": SearchFilter_JsonCodec.instance.encode(BaboonCodecContext.Default, value.filter),
            "limit": value.limit,
            "cursor": value.cursor === undefined ? null : value.cursor,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchQuery {
        if (this !== SearchQuery_JsonCodec .lazyInstance.value) {
            return SearchQuery_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchQuery (
            obj["query"] as string,
            SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            SearchFilter_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["filter"]),
            BaboonJsonDecode.i32(obj["limit"]),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchQuery_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchQuery_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchQuery'
    public baboonTypeIdentifier() {
        return SearchQuery_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchQuery_JsonCodec())
    public static get instance(): SearchQuery_JsonCodec {
        return SearchQuery_JsonCodec.lazyInstance.value
    }
}

export class SearchQuery_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchQuery, writer: BaboonBinWriter): void {
        if (this !== SearchQuery_UEBACodec.lazyInstance.value) {
            SearchQuery_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                SearchMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.query);
            SearchMode_UEBACodec.instance.encode(ctx, value.mode, writer);
            SearchFilter_UEBACodec.instance.encode(ctx, value.filter, writer);
            BinTools.writeI32(writer, value.limit);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchQuery {
        if (this !== SearchQuery_UEBACodec .lazyInstance.value) {
            return SearchQuery_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = BinTools.readString(reader);
        const mode = SearchMode_UEBACodec.instance.decode(ctx, reader);
        const filter = SearchFilter_UEBACodec.instance.decode(ctx, reader);
        const limit = BinTools.readI32(reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new SearchQuery(
            query,
            mode,
            filter,
            limit,
            cursor,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchQuery_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchQuery_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchQuery'
    public baboonTypeIdentifier() {
        return SearchQuery_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchQuery_UEBACodec())
    public static get instance(): SearchQuery_UEBACodec {
        return SearchQuery_UEBACodec.lazyInstance.value
    }
}