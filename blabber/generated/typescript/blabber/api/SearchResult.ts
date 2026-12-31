import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchHit, SearchHit_JsonCodec, SearchHit_UEBACodec} from './SearchHit.js'
import {SearchMode, SearchMode_JsonCodec, SearchMode_UEBACodec} from './SearchMode.js'

export class SearchResult implements BaboonGeneratedLatest {
    private readonly _hits: Array<SearchHit>;
    private readonly _mode: SearchMode;
    private readonly _countScope: string;
    private readonly _total: bigint;
    private readonly _rankingLimit: number | undefined;
    private readonly _pending: bigint;

    constructor(hits: Array<SearchHit>, mode: SearchMode, countScope: string, total: bigint, rankingLimit: number | undefined, pending: bigint) {
        this._hits = hits
        this._mode = mode
        this._countScope = countScope
        this._total = total
        this._rankingLimit = rankingLimit
        this._pending = pending
    }

    public get hits(): Array<SearchHit> {
        return this._hits;
    }
    public get mode(): SearchMode {
        return this._mode;
    }
    public get countScope(): string {
        return this._countScope;
    }
    public get total(): bigint {
        return this._total;
    }
    public get rankingLimit(): number | undefined {
        return this._rankingLimit;
    }
    public get pending(): bigint {
        return this._pending;
    }

    public toJSON(): Record<string, unknown> {
        return {
            hits: this._hits,
            mode: this._mode,
            countScope: this._countScope,
            total: this._total,
            rankingLimit: this._rankingLimit !== undefined ? this._rankingLimit : undefined,
            pending: this._pending
        };
    }

    public with(overrides: {hits?: Array<SearchHit>; mode?: SearchMode; countScope?: string; total?: bigint; rankingLimit?: number | undefined; pending?: bigint}): SearchResult {
        return new SearchResult(
            'hits' in overrides ? overrides.hits! : this._hits,
            'mode' in overrides ? overrides.mode! : this._mode,
            'countScope' in overrides ? overrides.countScope! : this._countScope,
            'total' in overrides ? overrides.total! : this._total,
            'rankingLimit' in overrides ? overrides.rankingLimit! : this._rankingLimit,
            'pending' in overrides ? overrides.pending! : this._pending
        );
    }

    public static fromPlain(obj: {hits: Array<SearchHit>; mode: SearchMode; countScope: string; total: bigint; rankingLimit: number | undefined; pending: bigint}): SearchResult {
        return new SearchResult(
            obj.hits,
            obj.mode,
            obj.countScope,
            obj.total,
            obj.rankingLimit,
            obj.pending
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchResult'
    public baboonTypeIdentifier() {
        return SearchResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SearchResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SearchResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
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
            "mode": SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "countScope": value.countScope,
            "total": value.total.toString(),
            "rankingLimit": value.rankingLimit === undefined ? null : value.rankingLimit,
            "pending": value.pending.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchResult {
        if (this !== SearchResult_JsonCodec .lazyInstance.value) {
            return SearchResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchResult (
            (obj["hits"] as unknown[]).map(item => SearchHit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            obj["countScope"] as string,
            BaboonJsonDecode.i64(obj["total"]),
            obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : BaboonJsonDecode.i32(obj["rankingLimit"]),
            BaboonJsonDecode.i64(obj["pending"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchResult'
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
                
                SearchMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.countScope);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.pending);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.hits).length);
            for (const item of value.hits) {
                SearchHit_UEBACodec.instance.encode(ctx, item, writer);
            }
            SearchMode_UEBACodec.instance.encode(ctx, value.mode, writer);
            BinTools.writeString(writer, value.countScope);
            BinTools.writeI64(writer, value.total);
            if (value.rankingLimit === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.rankingLimit);
            }
            BinTools.writeI64(writer, value.pending);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchResult {
        if (this !== SearchResult_UEBACodec .lazyInstance.value) {
            return SearchResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const hits = Array.from({ length: BinTools.readCount(reader) }, () => SearchHit_UEBACodec.instance.decode(ctx, reader));
        const mode = SearchMode_UEBACodec.instance.decode(ctx, reader);
        const countScope = BinTools.readString(reader);
        const total = BinTools.readI64(reader);
        const rankingLimit = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const pending = BinTools.readI64(reader);
        return new SearchResult(
            hits,
            mode,
            countScope,
            total,
            rankingLimit,
            pending,
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchResult'
    public baboonTypeIdentifier() {
        return SearchResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchResult_UEBACodec())
    public static get instance(): SearchResult_UEBACodec {
        return SearchResult_UEBACodec.lazyInstance.value
    }
}