import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class DurationSeries implements BaboonGeneratedLatest {
    private readonly _count: Array<bigint | undefined>;
    private readonly _p50: Array<bigint | undefined>;
    private readonly _p95: Array<bigint | undefined>;
    private readonly _p99: Array<bigint | undefined>;

    constructor(count: Array<bigint | undefined>, p50: Array<bigint | undefined>, p95: Array<bigint | undefined>, p99: Array<bigint | undefined>) {
        this._count = count
        this._p50 = p50
        this._p95 = p95
        this._p99 = p99
    }

    public get count(): Array<bigint | undefined> {
        return this._count;
    }
    public get p50(): Array<bigint | undefined> {
        return this._p50;
    }
    public get p95(): Array<bigint | undefined> {
        return this._p95;
    }
    public get p99(): Array<bigint | undefined> {
        return this._p99;
    }

    public toJSON(): Record<string, unknown> {
        return {
            count: this._count,
            p50: this._p50,
            p95: this._p95,
            p99: this._p99
        };
    }

    public with(overrides: {count?: Array<bigint | undefined>; p50?: Array<bigint | undefined>; p95?: Array<bigint | undefined>; p99?: Array<bigint | undefined>}): DurationSeries {
        return new DurationSeries(
            'count' in overrides ? overrides.count! : this._count,
            'p50' in overrides ? overrides.p50! : this._p50,
            'p95' in overrides ? overrides.p95! : this._p95,
            'p99' in overrides ? overrides.p99! : this._p99
        );
    }

    public static fromPlain(obj: {count: Array<bigint | undefined>; p50: Array<bigint | undefined>; p95: Array<bigint | undefined>; p99: Array<bigint | undefined>}): DurationSeries {
        return new DurationSeries(
            obj.count,
            obj.p50,
            obj.p95,
            obj.p99
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return DurationSeries.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return DurationSeries.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#DurationSeries'
    public baboonTypeIdentifier() {
        return DurationSeries.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return DurationSeries.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return DurationSeries.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return DurationSeries.BaboonMinReaderVersions
    }
    public static jsonCodec(): DurationSeries_JsonCodec {
        return DurationSeries_JsonCodec.instance
    }
    public static binCodec(): DurationSeries_UEBACodec {
        return DurationSeries_UEBACodec.instance
    }
}

export class DurationSeries_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DurationSeries): unknown {
        if (this !== DurationSeries_JsonCodec.lazyInstance.value) {
          return DurationSeries_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "count": Array.from(value.count).map(item => item === undefined ? null : item.toString()),
            "p50": Array.from(value.p50).map(item => item === undefined ? null : item.toString()),
            "p95": Array.from(value.p95).map(item => item === undefined ? null : item.toString()),
            "p99": Array.from(value.p99).map(item => item === undefined ? null : item.toString()),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DurationSeries {
        if (this !== DurationSeries_JsonCodec .lazyInstance.value) {
            return DurationSeries_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new DurationSeries (
            (obj["count"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["p50"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["p95"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["p99"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return DurationSeries_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return DurationSeries_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#DurationSeries'
    public baboonTypeIdentifier() {
        return DurationSeries_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DurationSeries_JsonCodec())
    public static get instance(): DurationSeries_JsonCodec {
        return DurationSeries_JsonCodec.lazyInstance.value
    }
}

export class DurationSeries_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DurationSeries, writer: BaboonBinWriter): void {
        if (this !== DurationSeries_UEBACodec.lazyInstance.value) {
            DurationSeries_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.count).length);
            for (const item of value.count) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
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
                BinTools.writeI32(buffer, Array.from(value.p50).length);
            for (const item of value.p50) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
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
                BinTools.writeI32(buffer, Array.from(value.p95).length);
            for (const item of value.p95) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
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
                BinTools.writeI32(buffer, Array.from(value.p99).length);
            for (const item of value.p99) {
                if (item === undefined) {
                    BinTools.writeByte(buffer, 0);
                } else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI64(buffer, item);
                }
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
            BinTools.writeI32(writer, Array.from(value.count).length);
            for (const item of value.count) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.p50).length);
            for (const item of value.p50) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.p95).length);
            for (const item of value.p95) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.p99).length);
            for (const item of value.p99) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DurationSeries {
        if (this !== DurationSeries_UEBACodec .lazyInstance.value) {
            return DurationSeries_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const count = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const p50 = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const p95 = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const p99 = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        return new DurationSeries(
            count,
            p50,
            p95,
            p99,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return DurationSeries_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return DurationSeries_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#DurationSeries'
    public baboonTypeIdentifier() {
        return DurationSeries_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DurationSeries_UEBACodec())
    public static get instance(): DurationSeries_UEBACodec {
        return DurationSeries_UEBACodec.lazyInstance.value
    }
}