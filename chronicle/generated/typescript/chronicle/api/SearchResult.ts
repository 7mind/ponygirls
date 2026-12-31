import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchCountScope, SearchCountScope_JsonCodec, SearchCountScope_UEBACodec} from './SearchCountScope.js'
import {SearchHit, SearchHit_JsonCodec, SearchHit_UEBACodec} from './SearchHit.js'

export class SearchResult implements BaboonGeneratedLatest {
    private readonly _hits: Array<SearchHit>;
    private readonly _total: number;
    private readonly _countScope: SearchCountScope;
    private readonly _rankingLimit: number | undefined;

    constructor(hits: Array<SearchHit>, total: number, countScope: SearchCountScope, rankingLimit: number | undefined) {
        this._hits = hits
        this._total = total
        this._countScope = countScope
        this._rankingLimit = rankingLimit
    }

    public get hits(): Array<SearchHit> {
        return this._hits;
    }
    public get total(): number {
        return this._total;
    }
    public get countScope(): SearchCountScope {
        return this._countScope;
    }
    public get rankingLimit(): number | undefined {
        return this._rankingLimit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            hits: this._hits,
            total: this._total,
            countScope: this._countScope,
            rankingLimit: this._rankingLimit !== undefined ? this._rankingLimit : undefined
        };
    }

    public with(overrides: {hits?: Array<SearchHit>; total?: number; countScope?: SearchCountScope; rankingLimit?: number | undefined}): SearchResult {
        return new SearchResult(
            'hits' in overrides ? overrides.hits! : this._hits,
            'total' in overrides ? overrides.total! : this._total,
            'countScope' in overrides ? overrides.countScope! : this._countScope,
            'rankingLimit' in overrides ? overrides.rankingLimit! : this._rankingLimit
        );
    }

    public static fromPlain(obj: {hits: Array<SearchHit>; total: number; countScope: SearchCountScope; rankingLimit: number | undefined}): SearchResult {
        return new SearchResult(
            obj.hits,
            obj.total,
            obj.countScope,
            obj.rankingLimit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchResult'
    public baboonTypeIdentifier() {
        return SearchResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return SearchResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return SearchResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return SearchResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchResult_JsonCodec {
        return SearchResult_JsonCodec.instance
    }
    public static binCodec(): SearchResult_UEBACodec {
        return SearchResult_UEBACodec.instance
    }
}

export class SearchResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchResult): unknown {
        if (this !== SearchResult_JsonCodec.lazyInstance.value) {
          return SearchResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "hits": Array.from(value.hits).map(item => SearchHit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total,
            "countScope": SearchCountScope_JsonCodec.instance.encode(BaboonCodecContext.Default, value.countScope),
            "rankingLimit": value.rankingLimit === undefined ? null : value.rankingLimit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchResult {
        if (this !== SearchResult_JsonCodec .lazyInstance.value) {
            return SearchResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchResult (
            (obj["hits"] as unknown[]).map(item => SearchHit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i32(obj["total"]),
            SearchCountScope_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["countScope"]),
            obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : BaboonJsonDecode.i32(obj["rankingLimit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchResult'
    public baboonTypeIdentifier() {
        return SearchResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchResult_JsonCodec())
    public static get instance(): SearchResult_JsonCodec {
        return SearchResult_JsonCodec.lazyInstance.value
    }
}

export class SearchResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchResult, writer: BaboonBinWriter): void {
        if (this !== SearchResult_UEBACodec.lazyInstance.value) {
            SearchResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.hits).length);
            for (const item of value.hits) {
                SearchHit_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                SearchCountScope_UEBACodec.instance.encode(ctx, value.countScope, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.rankingLimit === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.rankingLimit);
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
            BinTools.writeI32(writer, Array.from(value.hits).length);
            for (const item of value.hits) {
                SearchHit_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, value.total);
            SearchCountScope_UEBACodec.instance.encode(ctx, value.countScope, writer);
            if (value.rankingLimit === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.rankingLimit);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchResult {
        if (this !== SearchResult_UEBACodec .lazyInstance.value) {
            return SearchResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const hits = Array.from({ length: BinTools.readCount(reader) }, () => SearchHit_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI32(reader);
        const countScope = SearchCountScope_UEBACodec.instance.decode(ctx, reader);
        const rankingLimit = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new SearchResult(
            hits,
            total,
            countScope,
            rankingLimit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchResult'
    public baboonTypeIdentifier() {
        return SearchResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchResult_UEBACodec())
    public static get instance(): SearchResult_UEBACodec {
        return SearchResult_UEBACodec.lazyInstance.value
    }
}