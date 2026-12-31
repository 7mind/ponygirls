import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class DurationStats implements BaboonGeneratedLatest {
    private readonly _count: bigint;
    private readonly _p50: bigint | undefined;
    private readonly _p95: bigint | undefined;
    private readonly _p99: bigint | undefined;

    constructor(count: bigint, p50: bigint | undefined, p95: bigint | undefined, p99: bigint | undefined) {
        this._count = count
        this._p50 = p50
        this._p95 = p95
        this._p99 = p99
    }

    public get count(): bigint {
        return this._count;
    }
    public get p50(): bigint | undefined {
        return this._p50;
    }
    public get p95(): bigint | undefined {
        return this._p95;
    }
    public get p99(): bigint | undefined {
        return this._p99;
    }

    public toJSON(): Record<string, unknown> {
        return {
            count: this._count,
            p50: this._p50 !== undefined ? this._p50 : undefined,
            p95: this._p95 !== undefined ? this._p95 : undefined,
            p99: this._p99 !== undefined ? this._p99 : undefined
        };
    }

    public with(overrides: {count?: bigint; p50?: bigint | undefined; p95?: bigint | undefined; p99?: bigint | undefined}): DurationStats {
        return new DurationStats(
            'count' in overrides ? overrides.count! : this._count,
            'p50' in overrides ? overrides.p50! : this._p50,
            'p95' in overrides ? overrides.p95! : this._p95,
            'p99' in overrides ? overrides.p99! : this._p99
        );
    }

    public static fromPlain(obj: {count: bigint; p50: bigint | undefined; p95: bigint | undefined; p99: bigint | undefined}): DurationStats {
        return new DurationStats(
            obj.count,
            obj.p50,
            obj.p95,
            obj.p99
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return DurationStats.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return DurationStats.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#DurationStats'
    public baboonTypeIdentifier() {
        return DurationStats.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return DurationStats.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return DurationStats.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return DurationStats.BaboonMinReaderVersions
    }
    public static jsonCodec(): DurationStats_JsonCodec {
        return DurationStats_JsonCodec.instance
    }
    public static binCodec(): DurationStats_UEBACodec {
        return DurationStats_UEBACodec.instance
    }
}

export class DurationStats_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DurationStats): unknown {
        if (this !== DurationStats_JsonCodec.lazyInstance.value) {
          return DurationStats_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "count": value.count.toString(),
            "p50": value.p50 === undefined ? null : value.p50.toString(),
            "p95": value.p95 === undefined ? null : value.p95.toString(),
            "p99": value.p99 === undefined ? null : value.p99.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DurationStats {
        if (this !== DurationStats_JsonCodec .lazyInstance.value) {
            return DurationStats_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new DurationStats (
            BaboonJsonDecode.i64(obj["count"]),
            obj["p50"] === undefined || obj["p50"] === null ? undefined : obj["p50"] === undefined || obj["p50"] === null ? undefined : BaboonJsonDecode.i64(obj["p50"]),
            obj["p95"] === undefined || obj["p95"] === null ? undefined : obj["p95"] === undefined || obj["p95"] === null ? undefined : BaboonJsonDecode.i64(obj["p95"]),
            obj["p99"] === undefined || obj["p99"] === null ? undefined : obj["p99"] === undefined || obj["p99"] === null ? undefined : BaboonJsonDecode.i64(obj["p99"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return DurationStats_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return DurationStats_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#DurationStats'
    public baboonTypeIdentifier() {
        return DurationStats_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DurationStats_JsonCodec())
    public static get instance(): DurationStats_JsonCodec {
        return DurationStats_JsonCodec.lazyInstance.value
    }
}

export class DurationStats_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DurationStats, writer: BaboonBinWriter): void {
        if (this !== DurationStats_UEBACodec.lazyInstance.value) {
            DurationStats_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.count);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.p50 === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.p50);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.p95 === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.p95);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.p99 === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.p99);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI64(writer, value.count);
            if (value.p50 === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.p50);
            }
            if (value.p95 === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.p95);
            }
            if (value.p99 === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.p99);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DurationStats {
        if (this !== DurationStats_UEBACodec .lazyInstance.value) {
            return DurationStats_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const count = BinTools.readI64(reader);
        const p50 = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const p95 = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const p99 = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        return new DurationStats(
            count,
            p50,
            p95,
            p99,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return DurationStats_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return DurationStats_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#DurationStats'
    public baboonTypeIdentifier() {
        return DurationStats_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DurationStats_UEBACodec())
    public static get instance(): DurationStats_UEBACodec {
        return DurationStats_UEBACodec.lazyInstance.value
    }
}