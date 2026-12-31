import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {RetrievalMode, RetrievalMode_JsonCodec, RetrievalMode_UEBACodec} from './RetrievalMode.js'
import {RetrievedSource, RetrievedSource_JsonCodec, RetrievedSource_UEBACodec} from './RetrievedSource.js'

export class RetrieveResult implements BaboonGeneratedLatest {
    private readonly _sources: Array<RetrievedSource>;
    private readonly _mode: RetrievalMode;
    private readonly _countScope: string;
    private readonly _total: bigint;
    private readonly _rankingLimit: number | undefined;
    private readonly _pending: bigint;

    constructor(sources: Array<RetrievedSource>, mode: RetrievalMode, countScope: string, total: bigint, rankingLimit: number | undefined, pending: bigint) {
        this._sources = sources
        this._mode = mode
        this._countScope = countScope
        this._total = total
        this._rankingLimit = rankingLimit
        this._pending = pending
    }

    public get sources(): Array<RetrievedSource> {
        return this._sources;
    }
    public get mode(): RetrievalMode {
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
            sources: this._sources,
            mode: this._mode,
            countScope: this._countScope,
            total: this._total,
            rankingLimit: this._rankingLimit !== undefined ? this._rankingLimit : undefined,
            pending: this._pending
        };
    }

    public with(overrides: {sources?: Array<RetrievedSource>; mode?: RetrievalMode; countScope?: string; total?: bigint; rankingLimit?: number | undefined; pending?: bigint}): RetrieveResult {
        return new RetrieveResult(
            'sources' in overrides ? overrides.sources! : this._sources,
            'mode' in overrides ? overrides.mode! : this._mode,
            'countScope' in overrides ? overrides.countScope! : this._countScope,
            'total' in overrides ? overrides.total! : this._total,
            'rankingLimit' in overrides ? overrides.rankingLimit! : this._rankingLimit,
            'pending' in overrides ? overrides.pending! : this._pending
        );
    }

    public static fromPlain(obj: {sources: Array<RetrievedSource>; mode: RetrievalMode; countScope: string; total: bigint; rankingLimit: number | undefined; pending: bigint}): RetrieveResult {
        return new RetrieveResult(
            obj.sources,
            obj.mode,
            obj.countScope,
            obj.total,
            obj.rankingLimit,
            obj.pending
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrieveResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrieveResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrieveResult'
    public baboonTypeIdentifier() {
        return RetrieveResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return RetrieveResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return RetrieveResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return RetrieveResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): RetrieveResult_JsonCodec {
        return RetrieveResult_JsonCodec.instance
    }
    public static binCodec(): RetrieveResult_UEBACodec {
        return RetrieveResult_UEBACodec.instance
    }
}

export class RetrieveResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RetrieveResult): unknown {
        if (this !== RetrieveResult_JsonCodec.lazyInstance.value) {
          return RetrieveResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sources": Array.from(value.sources).map(item => RetrievedSource_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "mode": RetrievalMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "countScope": value.countScope,
            "total": value.total.toString(),
            "rankingLimit": value.rankingLimit === undefined ? null : value.rankingLimit,
            "pending": value.pending.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RetrieveResult {
        if (this !== RetrieveResult_JsonCodec .lazyInstance.value) {
            return RetrieveResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RetrieveResult (
            (obj["sources"] as unknown[]).map(item => RetrievedSource_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            RetrievalMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            obj["countScope"] as string,
            BaboonJsonDecode.i64(obj["total"]),
            obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : BaboonJsonDecode.i32(obj["rankingLimit"]),
            BaboonJsonDecode.i64(obj["pending"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrieveResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrieveResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrieveResult'
    public baboonTypeIdentifier() {
        return RetrieveResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrieveResult_JsonCodec())
    public static get instance(): RetrieveResult_JsonCodec {
        return RetrieveResult_JsonCodec.lazyInstance.value
    }
}

export class RetrieveResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RetrieveResult, writer: BaboonBinWriter): void {
        if (this !== RetrieveResult_UEBACodec.lazyInstance.value) {
            RetrieveResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.sources).length);
            for (const item of value.sources) {
                RetrievedSource_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                RetrievalMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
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
            BinTools.writeI32(writer, Array.from(value.sources).length);
            for (const item of value.sources) {
                RetrievedSource_UEBACodec.instance.encode(ctx, item, writer);
            }
            RetrievalMode_UEBACodec.instance.encode(ctx, value.mode, writer);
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
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RetrieveResult {
        if (this !== RetrieveResult_UEBACodec .lazyInstance.value) {
            return RetrieveResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const sources = Array.from({ length: BinTools.readCount(reader) }, () => RetrievedSource_UEBACodec.instance.decode(ctx, reader));
        const mode = RetrievalMode_UEBACodec.instance.decode(ctx, reader);
        const countScope = BinTools.readString(reader);
        const total = BinTools.readI64(reader);
        const rankingLimit = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const pending = BinTools.readI64(reader);
        return new RetrieveResult(
            sources,
            mode,
            countScope,
            total,
            rankingLimit,
            pending,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrieveResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrieveResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrieveResult'
    public baboonTypeIdentifier() {
        return RetrieveResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrieveResult_UEBACodec())
    public static get instance(): RetrieveResult_UEBACodec {
        return RetrieveResult_UEBACodec.lazyInstance.value
    }
}