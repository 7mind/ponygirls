import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Busiest, Busiest_JsonCodec, Busiest_UEBACodec} from './Busiest.js'
import {DurationStats, DurationStats_JsonCodec, DurationStats_UEBACodec} from './DurationStats.js'

export class Totals implements BaboonGeneratedLatest {
    private readonly _completed: bigint;
    private readonly _cancelled: bigint;
    private readonly _failed: Map<string, bigint>;
    private readonly _texts: bigint | undefined;
    private readonly _bytes: bigint | undefined;
    private readonly _inputTokens: bigint | undefined;
    private readonly _outputTokens: bigint | undefined;
    private readonly _usageCalls: bigint | undefined;
    private readonly _inFlightMax: bigint | undefined;
    private readonly _waitTime: DurationStats;
    private readonly _request: DurationStats;
    private readonly _total: DurationStats;
    private readonly _busiest: Busiest | undefined;

    constructor(completed: bigint, cancelled: bigint, failed: Map<string, bigint>, texts: bigint | undefined, bytes: bigint | undefined, inputTokens: bigint | undefined, outputTokens: bigint | undefined, usageCalls: bigint | undefined, inFlightMax: bigint | undefined, waitTime: DurationStats, request: DurationStats, total: DurationStats, busiest: Busiest | undefined) {
        this._completed = completed
        this._cancelled = cancelled
        this._failed = failed
        this._texts = texts
        this._bytes = bytes
        this._inputTokens = inputTokens
        this._outputTokens = outputTokens
        this._usageCalls = usageCalls
        this._inFlightMax = inFlightMax
        this._waitTime = waitTime
        this._request = request
        this._total = total
        this._busiest = busiest
    }

    public get completed(): bigint {
        return this._completed;
    }
    public get cancelled(): bigint {
        return this._cancelled;
    }
    public get failed(): Map<string, bigint> {
        return this._failed;
    }
    public get texts(): bigint | undefined {
        return this._texts;
    }
    public get bytes(): bigint | undefined {
        return this._bytes;
    }
    public get inputTokens(): bigint | undefined {
        return this._inputTokens;
    }
    public get outputTokens(): bigint | undefined {
        return this._outputTokens;
    }
    public get usageCalls(): bigint | undefined {
        return this._usageCalls;
    }
    public get inFlightMax(): bigint | undefined {
        return this._inFlightMax;
    }
    public get waitTime(): DurationStats {
        return this._waitTime;
    }
    public get request(): DurationStats {
        return this._request;
    }
    public get total(): DurationStats {
        return this._total;
    }
    public get busiest(): Busiest | undefined {
        return this._busiest;
    }

    public toJSON(): Record<string, unknown> {
        return {
            completed: this._completed,
            cancelled: this._cancelled,
            failed: Object.fromEntries(this._failed),
            texts: this._texts !== undefined ? this._texts : undefined,
            bytes: this._bytes !== undefined ? this._bytes : undefined,
            inputTokens: this._inputTokens !== undefined ? this._inputTokens : undefined,
            outputTokens: this._outputTokens !== undefined ? this._outputTokens : undefined,
            usageCalls: this._usageCalls !== undefined ? this._usageCalls : undefined,
            inFlightMax: this._inFlightMax !== undefined ? this._inFlightMax : undefined,
            waitTime: this._waitTime,
            request: this._request,
            total: this._total,
            busiest: this._busiest !== undefined ? this._busiest : undefined
        };
    }

    public with(overrides: {completed?: bigint; cancelled?: bigint; failed?: Map<string, bigint>; texts?: bigint | undefined; bytes?: bigint | undefined; inputTokens?: bigint | undefined; outputTokens?: bigint | undefined; usageCalls?: bigint | undefined; inFlightMax?: bigint | undefined; waitTime?: DurationStats; request?: DurationStats; total?: DurationStats; busiest?: Busiest | undefined}): Totals {
        return new Totals(
            'completed' in overrides ? overrides.completed! : this._completed,
            'cancelled' in overrides ? overrides.cancelled! : this._cancelled,
            'failed' in overrides ? overrides.failed! : this._failed,
            'texts' in overrides ? overrides.texts! : this._texts,
            'bytes' in overrides ? overrides.bytes! : this._bytes,
            'inputTokens' in overrides ? overrides.inputTokens! : this._inputTokens,
            'outputTokens' in overrides ? overrides.outputTokens! : this._outputTokens,
            'usageCalls' in overrides ? overrides.usageCalls! : this._usageCalls,
            'inFlightMax' in overrides ? overrides.inFlightMax! : this._inFlightMax,
            'waitTime' in overrides ? overrides.waitTime! : this._waitTime,
            'request' in overrides ? overrides.request! : this._request,
            'total' in overrides ? overrides.total! : this._total,
            'busiest' in overrides ? overrides.busiest! : this._busiest
        );
    }

    public static fromPlain(obj: {completed: bigint; cancelled: bigint; failed: Map<string, bigint>; texts: bigint | undefined; bytes: bigint | undefined; inputTokens: bigint | undefined; outputTokens: bigint | undefined; usageCalls: bigint | undefined; inFlightMax: bigint | undefined; waitTime: DurationStats; request: DurationStats; total: DurationStats; busiest: Busiest | undefined}): Totals {
        return new Totals(
            obj.completed,
            obj.cancelled,
            obj.failed,
            obj.texts,
            obj.bytes,
            obj.inputTokens,
            obj.outputTokens,
            obj.usageCalls,
            obj.inFlightMax,
            obj.waitTime,
            obj.request,
            obj.total,
            obj.busiest
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Totals.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Totals.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Totals'
    public baboonTypeIdentifier() {
        return Totals.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Totals.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Totals.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Totals.BaboonMinReaderVersions
    }
    public static jsonCodec(): Totals_JsonCodec {
        return Totals_JsonCodec.instance
    }
    public static binCodec(): Totals_UEBACodec {
        return Totals_UEBACodec.instance
    }
}

export class Totals_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Totals): unknown {
        if (this !== Totals_JsonCodec.lazyInstance.value) {
          return Totals_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "completed": value.completed.toString(),
            "cancelled": value.cancelled.toString(),
            "failed": Object.fromEntries(Array.from(value.failed.entries()).map(([k, v]) => [k, v.toString()])),
            "texts": value.texts === undefined ? null : value.texts.toString(),
            "bytes": value.bytes === undefined ? null : value.bytes.toString(),
            "inputTokens": value.inputTokens === undefined ? null : value.inputTokens.toString(),
            "outputTokens": value.outputTokens === undefined ? null : value.outputTokens.toString(),
            "usageCalls": value.usageCalls === undefined ? null : value.usageCalls.toString(),
            "inFlightMax": value.inFlightMax === undefined ? null : value.inFlightMax.toString(),
            "waitTime": DurationStats_JsonCodec.instance.encode(BaboonCodecContext.Default, value.waitTime),
            "request": DurationStats_JsonCodec.instance.encode(BaboonCodecContext.Default, value.request),
            "total": DurationStats_JsonCodec.instance.encode(BaboonCodecContext.Default, value.total),
            "busiest": value.busiest === undefined ? null : Busiest_JsonCodec.instance.encode(BaboonCodecContext.Default, value.busiest),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Totals {
        if (this !== Totals_JsonCodec .lazyInstance.value) {
            return Totals_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Totals (
            BaboonJsonDecode.i64(obj["completed"]),
            BaboonJsonDecode.i64(obj["cancelled"]),
            new Map(Object.entries(obj["failed"] as Record<string, unknown>).map(([k, v]) => [k, BaboonJsonDecode.i64(v)])),
            obj["texts"] === undefined || obj["texts"] === null ? undefined : obj["texts"] === undefined || obj["texts"] === null ? undefined : BaboonJsonDecode.i64(obj["texts"]),
            obj["bytes"] === undefined || obj["bytes"] === null ? undefined : obj["bytes"] === undefined || obj["bytes"] === null ? undefined : BaboonJsonDecode.i64(obj["bytes"]),
            obj["inputTokens"] === undefined || obj["inputTokens"] === null ? undefined : obj["inputTokens"] === undefined || obj["inputTokens"] === null ? undefined : BaboonJsonDecode.i64(obj["inputTokens"]),
            obj["outputTokens"] === undefined || obj["outputTokens"] === null ? undefined : obj["outputTokens"] === undefined || obj["outputTokens"] === null ? undefined : BaboonJsonDecode.i64(obj["outputTokens"]),
            obj["usageCalls"] === undefined || obj["usageCalls"] === null ? undefined : obj["usageCalls"] === undefined || obj["usageCalls"] === null ? undefined : BaboonJsonDecode.i64(obj["usageCalls"]),
            obj["inFlightMax"] === undefined || obj["inFlightMax"] === null ? undefined : obj["inFlightMax"] === undefined || obj["inFlightMax"] === null ? undefined : BaboonJsonDecode.i64(obj["inFlightMax"]),
            DurationStats_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["waitTime"]),
            DurationStats_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["request"]),
            DurationStats_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["total"]),
            obj["busiest"] === undefined || obj["busiest"] === null ? undefined : obj["busiest"] === undefined || obj["busiest"] === null ? undefined : Busiest_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["busiest"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Totals_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Totals_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Totals'
    public baboonTypeIdentifier() {
        return Totals_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Totals_JsonCodec())
    public static get instance(): Totals_JsonCodec {
        return Totals_JsonCodec.lazyInstance.value
    }
}

export class Totals_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Totals, writer: BaboonBinWriter): void {
        if (this !== Totals_UEBACodec.lazyInstance.value) {
            Totals_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.completed);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.cancelled);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, value.failed.size);
            for (const [k, v] of value.failed) {
                BinTools.writeString(buffer, k);
                BinTools.writeI64(buffer, v);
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
                if (value.texts === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.texts);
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
                if (value.bytes === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.bytes);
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
                if (value.inputTokens === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.inputTokens);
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
                if (value.outputTokens === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.outputTokens);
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
                if (value.usageCalls === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.usageCalls);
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
                if (value.inFlightMax === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.inFlightMax);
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
                DurationStats_UEBACodec.instance.encode(ctx, value.waitTime, buffer);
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
                DurationStats_UEBACodec.instance.encode(ctx, value.request, buffer);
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
                DurationStats_UEBACodec.instance.encode(ctx, value.total, buffer);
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
                if (value.busiest === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Busiest_UEBACodec.instance.encode(ctx, value.busiest, buffer);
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
            BinTools.writeI64(writer, value.completed);
            BinTools.writeI64(writer, value.cancelled);
            BinTools.writeI32(writer, value.failed.size);
            for (const [k, v] of value.failed) {
                BinTools.writeString(writer, k);
                BinTools.writeI64(writer, v);
            }
            if (value.texts === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.texts);
            }
            if (value.bytes === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.bytes);
            }
            if (value.inputTokens === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.inputTokens);
            }
            if (value.outputTokens === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.outputTokens);
            }
            if (value.usageCalls === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.usageCalls);
            }
            if (value.inFlightMax === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.inFlightMax);
            }
            DurationStats_UEBACodec.instance.encode(ctx, value.waitTime, writer);
            DurationStats_UEBACodec.instance.encode(ctx, value.request, writer);
            DurationStats_UEBACodec.instance.encode(ctx, value.total, writer);
            if (value.busiest === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Busiest_UEBACodec.instance.encode(ctx, value.busiest, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Totals {
        if (this !== Totals_UEBACodec .lazyInstance.value) {
            return Totals_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 11);
        if (ctx.useIndices && indexCount !== 11) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const completed = BinTools.readI64(reader);
        const cancelled = BinTools.readI64(reader);
        const failed = new Map(Array.from({ length: BinTools.readCount(reader) }, () => [BinTools.readString(reader), BinTools.readI64(reader)] as const));
        const texts = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const bytes = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const inputTokens = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const outputTokens = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const usageCalls = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const inFlightMax = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const waitTime = DurationStats_UEBACodec.instance.decode(ctx, reader);
        const request = DurationStats_UEBACodec.instance.decode(ctx, reader);
        const total = DurationStats_UEBACodec.instance.decode(ctx, reader);
        const busiest = (!BinTools.readBool(reader) ? undefined : Busiest_UEBACodec.instance.decode(ctx, reader));
        return new Totals(
            completed,
            cancelled,
            failed,
            texts,
            bytes,
            inputTokens,
            outputTokens,
            usageCalls,
            inFlightMax,
            waitTime,
            request,
            total,
            busiest,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Totals_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Totals_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Totals'
    public baboonTypeIdentifier() {
        return Totals_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Totals_UEBACodec())
    public static get instance(): Totals_UEBACodec {
        return Totals_UEBACodec.lazyInstance.value
    }
}