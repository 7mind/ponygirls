import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { SearchFilter_JsonCodec, SearchFilter_UEBACodec } from './SearchFilter.js';
import { SearchMode_JsonCodec, SearchMode_UEBACodec } from './SearchMode.js';
export class SearchQuery {
    _query;
    _mode;
    _filter;
    _limit;
    _cursor;
    constructor(query, mode, filter, limit, cursor) {
        this._query = query;
        this._mode = mode;
        this._filter = filter;
        this._limit = limit;
        this._cursor = cursor;
    }
    get query() {
        return this._query;
    }
    get mode() {
        return this._mode;
    }
    get filter() {
        return this._filter;
    }
    get limit() {
        return this._limit;
    }
    get cursor() {
        return this._cursor;
    }
    toJSON() {
        return {
            query: this._query,
            mode: this._mode,
            filter: this._filter,
            limit: this._limit,
            cursor: this._cursor !== undefined ? this._cursor : undefined
        };
    }
    with(overrides) {
        return new SearchQuery('query' in overrides ? overrides.query : this._query, 'mode' in overrides ? overrides.mode : this._mode, 'filter' in overrides ? overrides.filter : this._filter, 'limit' in overrides ? overrides.limit : this._limit, 'cursor' in overrides ? overrides.cursor : this._cursor);
    }
    static fromPlain(obj) {
        return new SearchQuery(obj.query, obj.mode, obj.filter, obj.limit, obj.cursor);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchQuery.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchQuery.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchQuery';
    baboonTypeIdentifier() {
        return SearchQuery.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return SearchQuery.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return SearchQuery.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return SearchQuery.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return SearchQuery_JsonCodec.instance;
    }
    static binCodec() {
        return SearchQuery_UEBACodec.instance;
    }
}
export class SearchQuery_JsonCodec {
    encode(ctx, value) {
        if (this !== SearchQuery_JsonCodec.lazyInstance.value) {
            return SearchQuery_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "query": value.query,
            "mode": SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "filter": SearchFilter_JsonCodec.instance.encode(BaboonCodecContext.Default, value.filter),
            "limit": value.limit,
            "cursor": value.cursor === undefined ? null : value.cursor,
        };
    }
    decode(ctx, json) {
        if (this !== SearchQuery_JsonCodec.lazyInstance.value) {
            return SearchQuery_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new SearchQuery(obj["query"], SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]), SearchFilter_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["filter"]), BaboonJsonDecode.i32(obj["limit"]), obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchQuery_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchQuery_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchQuery';
    baboonTypeIdentifier() {
        return SearchQuery_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchQuery_JsonCodec());
    static get instance() {
        return SearchQuery_JsonCodec.lazyInstance.value;
    }
}
export class SearchQuery_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== SearchQuery_UEBACodec.lazyInstance.value) {
            SearchQuery_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.query);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                SearchMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                SearchFilter_UEBACodec.instance.encode(ctx, value.filter, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.cursor === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.cursor);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.query);
            SearchMode_UEBACodec.instance.encode(ctx, value.mode, writer);
            SearchFilter_UEBACodec.instance.encode(ctx, value.filter, writer);
            BinTools.writeI32(writer, value.limit);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== SearchQuery_UEBACodec.lazyInstance.value) {
            return SearchQuery_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const query = BinTools.readString(reader);
        const mode = SearchMode_UEBACodec.instance.decode(ctx, reader);
        const filter = SearchFilter_UEBACodec.instance.decode(ctx, reader);
        const limit = BinTools.readI32(reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new SearchQuery(query, mode, filter, limit, cursor);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchQuery_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchQuery_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchQuery';
    baboonTypeIdentifier() {
        return SearchQuery_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchQuery_UEBACodec());
    static get instance() {
        return SearchQuery_UEBACodec.lazyInstance.value;
    }
}
