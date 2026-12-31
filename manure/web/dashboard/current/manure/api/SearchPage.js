import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { SearchCountScope_JsonCodec, SearchCountScope_UEBACodec } from './SearchCountScope.js';
import { SearchHit_JsonCodec, SearchHit_UEBACodec } from './SearchHit.js';
export class SearchPage {
    _hits;
    _total;
    _countScope;
    _rankingLimit;
    _nextCursor;
    _pending;
    constructor(hits, total, countScope, rankingLimit, nextCursor, pending) {
        this._hits = hits;
        this._total = total;
        this._countScope = countScope;
        this._rankingLimit = rankingLimit;
        this._nextCursor = nextCursor;
        this._pending = pending;
    }
    get hits() {
        return this._hits;
    }
    get total() {
        return this._total;
    }
    get countScope() {
        return this._countScope;
    }
    get rankingLimit() {
        return this._rankingLimit;
    }
    get nextCursor() {
        return this._nextCursor;
    }
    get pending() {
        return this._pending;
    }
    toJSON() {
        return {
            hits: this._hits,
            total: this._total,
            countScope: this._countScope,
            rankingLimit: this._rankingLimit !== undefined ? this._rankingLimit : undefined,
            nextCursor: this._nextCursor !== undefined ? this._nextCursor : undefined,
            pending: this._pending
        };
    }
    with(overrides) {
        return new SearchPage('hits' in overrides ? overrides.hits : this._hits, 'total' in overrides ? overrides.total : this._total, 'countScope' in overrides ? overrides.countScope : this._countScope, 'rankingLimit' in overrides ? overrides.rankingLimit : this._rankingLimit, 'nextCursor' in overrides ? overrides.nextCursor : this._nextCursor, 'pending' in overrides ? overrides.pending : this._pending);
    }
    static fromPlain(obj) {
        return new SearchPage(obj.hits, obj.total, obj.countScope, obj.rankingLimit, obj.nextCursor, obj.pending);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchPage.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchPage.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchPage';
    baboonTypeIdentifier() {
        return SearchPage.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return SearchPage.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return SearchPage.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return SearchPage.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return SearchPage_JsonCodec.instance;
    }
    static binCodec() {
        return SearchPage_UEBACodec.instance;
    }
}
export class SearchPage_JsonCodec {
    encode(ctx, value) {
        if (this !== SearchPage_JsonCodec.lazyInstance.value) {
            return SearchPage_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "hits": Array.from(value.hits).map(item => SearchHit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total.toString(),
            "countScope": SearchCountScope_JsonCodec.instance.encode(BaboonCodecContext.Default, value.countScope),
            "rankingLimit": value.rankingLimit === undefined ? null : value.rankingLimit,
            "nextCursor": value.nextCursor === undefined ? null : value.nextCursor,
            "pending": value.pending.toString(),
        };
    }
    decode(ctx, json) {
        if (this !== SearchPage_JsonCodec.lazyInstance.value) {
            return SearchPage_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new SearchPage(obj["hits"].map(item => SearchHit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), BaboonJsonDecode.i64(obj["total"]), SearchCountScope_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["countScope"]), obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : BaboonJsonDecode.i32(obj["rankingLimit"]), obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"], BaboonJsonDecode.i64(obj["pending"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchPage_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchPage_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchPage';
    baboonTypeIdentifier() {
        return SearchPage_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchPage_JsonCodec());
    static get instance() {
        return SearchPage_JsonCodec.lazyInstance.value;
    }
}
export class SearchPage_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== SearchPage_UEBACodec.lazyInstance.value) {
            SearchPage_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeI32(buffer, Array.from(value.hits).length);
                for (const item of value.hits) {
                    SearchHit_UEBACodec.instance.encode(ctx, item, buffer);
                }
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
                BinTools.writeI64(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                SearchCountScope_UEBACodec.instance.encode(ctx, value.countScope, buffer);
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
                if (value.rankingLimit === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI32(buffer, value.rankingLimit);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.nextCursor === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.nextCursor);
                }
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
                BinTools.writeI64(buffer, value.pending);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeI32(writer, Array.from(value.hits).length);
            for (const item of value.hits) {
                SearchHit_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.total);
            SearchCountScope_UEBACodec.instance.encode(ctx, value.countScope, writer);
            if (value.rankingLimit === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.rankingLimit);
            }
            if (value.nextCursor === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.nextCursor);
            }
            BinTools.writeI64(writer, value.pending);
        }
    }
    decode(ctx, reader) {
        if (this !== SearchPage_UEBACodec.lazyInstance.value) {
            return SearchPage_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const hits = Array.from({ length: BinTools.readCount(reader) }, () => SearchHit_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI64(reader);
        const countScope = SearchCountScope_UEBACodec.instance.decode(ctx, reader);
        const rankingLimit = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const nextCursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const pending = BinTools.readI64(reader);
        return new SearchPage(hits, total, countScope, rankingLimit, nextCursor, pending);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SearchPage_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SearchPage_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SearchPage';
    baboonTypeIdentifier() {
        return SearchPage_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SearchPage_UEBACodec());
    static get instance() {
        return SearchPage_UEBACodec.lazyInstance.value;
    }
}
