import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {DurationSeries, DurationSeries_JsonCodec, DurationSeries_UEBACodec} from './DurationSeries.js'
import {Totals, Totals_JsonCodec, Totals_UEBACodec} from './Totals.js'

export class Calls implements BaboonGeneratedLatest {
    private readonly _role: string;
    private readonly _purpose: string;
    private readonly _completed: Array<bigint | undefined>;
    private readonly _cancelled: Array<bigint | undefined>;
    private readonly _failed: Map<string, Array<bigint | undefined>>;
    private readonly _texts: Array<bigint | undefined> | undefined;
    private readonly _bytes: Array<bigint | undefined> | undefined;
    private readonly _inputTokens: Array<bigint | undefined> | undefined;
    private readonly _outputTokens: Array<bigint | undefined> | undefined;
    private readonly _usageCalls: Array<bigint | undefined> | undefined;
    private readonly _inFlightMax: Array<bigint | undefined> | undefined;
    private readonly _waitTime: DurationSeries;
    private readonly _request: DurationSeries;
    private readonly _total: DurationSeries;
    private readonly _range: Totals;

    constructor(role: string, purpose: string, completed: Array<bigint | undefined>, cancelled: Array<bigint | undefined>, failed: Map<string, Array<bigint | undefined>>, texts: Array<bigint | undefined> | undefined, bytes: Array<bigint | undefined> | undefined, inputTokens: Array<bigint | undefined> | undefined, outputTokens: Array<bigint | undefined> | undefined, usageCalls: Array<bigint | undefined> | undefined, inFlightMax: Array<bigint | undefined> | undefined, waitTime: DurationSeries, request: DurationSeries, total: DurationSeries, range: Totals) {
        this._role = role
        this._purpose = purpose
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
        this._range = range
    }

    public get role(): string {
        return this._role;
    }
    public get purpose(): string {
        return this._purpose;
    }
    public get completed(): Array<bigint | undefined> {
        return this._completed;
    }
    public get cancelled(): Array<bigint | undefined> {
        return this._cancelled;
    }
    public get failed(): Map<string, Array<bigint | undefined>> {
        return this._failed;
    }
    public get texts(): Array<bigint | undefined> | undefined {
        return this._texts;
    }
    public get bytes(): Array<bigint | undefined> | undefined {
        return this._bytes;
    }
    public get inputTokens(): Array<bigint | undefined> | undefined {
        return this._inputTokens;
    }
    public get outputTokens(): Array<bigint | undefined> | undefined {
        return this._outputTokens;
    }
    public get usageCalls(): Array<bigint | undefined> | undefined {
        return this._usageCalls;
    }
    public get inFlightMax(): Array<bigint | undefined> | undefined {
        return this._inFlightMax;
    }
    public get waitTime(): DurationSeries {
        return this._waitTime;
    }
    public get request(): DurationSeries {
        return this._request;
    }
    public get total(): DurationSeries {
        return this._total;
    }
    public get range(): Totals {
        return this._range;
    }

    public toJSON(): Record<string, unknown> {
        return {
            role: this._role,
            purpose: this._purpose,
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
            range: this._range
        };
    }

    public with(overrides: {role?: string; purpose?: string; completed?: Array<bigint | undefined>; cancelled?: Array<bigint | undefined>; failed?: Map<string, Array<bigint | undefined>>; texts?: Array<bigint | undefined> | undefined; bytes?: Array<bigint | undefined> | undefined; inputTokens?: Array<bigint | undefined> | undefined; outputTokens?: Array<bigint | undefined> | undefined; usageCalls?: Array<bigint | undefined> | undefined; inFlightMax?: Array<bigint | undefined> | undefined; waitTime?: DurationSeries; request?: DurationSeries; total?: DurationSeries; range?: Totals}): Calls {
        return new Calls(
            'role' in overrides ? overrides.role! : this._role,
            'purpose' in overrides ? overrides.purpose! : this._purpose,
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
            'range' in overrides ? overrides.range! : this._range
        );
    }

    public static fromPlain(obj: {role: string; purpose: string; completed: Array<bigint | undefined>; cancelled: Array<bigint | undefined>; failed: Map<string, Array<bigint | undefined>>; texts: Array<bigint | undefined> | undefined; bytes: Array<bigint | undefined> | undefined; inputTokens: Array<bigint | undefined> | undefined; outputTokens: Array<bigint | undefined> | undefined; usageCalls: Array<bigint | undefined> | undefined; inFlightMax: Array<bigint | undefined> | undefined; waitTime: DurationSeries; request: DurationSeries; total: DurationSeries; range: Totals}): Calls {
        return new Calls(
            obj.role,
            obj.purpose,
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
            obj.range
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Calls.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Calls.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Calls'
    public baboonTypeIdentifier() {
        return Calls.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Calls.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Calls.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Calls.BaboonMinReaderVersions
    }
    public static jsonCodec(): Calls_JsonCodec {
        return Calls_JsonCodec.instance
    }
    public static binCodec(): Calls_UEBACodec {
        return Calls_UEBACodec.instance
    }
}

export class Calls_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Calls): unknown {
        if (this !== Calls_JsonCodec.lazyInstance.value) {
          return Calls_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "role": value.role,
            "purpose": value.purpose,
            "completed": Array.from(value.completed).map(item => item === undefined ? null : item.toString()),
            "cancelled": Array.from(value.cancelled).map(item => item === undefined ? null : item.toString()),
            "failed": Object.fromEntries(Array.from(value.failed.entries()).map(([k, v]) => [k, Array.from(v).map(item => item === undefined ? null : item.toString())])),
            "texts": value.texts === undefined ? null : Array.from(value.texts).map(item => item === undefined ? null : item.toString()),
            "bytes": value.bytes === undefined ? null : Array.from(value.bytes).map(item => item === undefined ? null : item.toString()),
            "inputTokens": value.inputTokens === undefined ? null : Array.from(value.inputTokens).map(item => item === undefined ? null : item.toString()),
            "outputTokens": value.outputTokens === undefined ? null : Array.from(value.outputTokens).map(item => item === undefined ? null : item.toString()),
            "usageCalls": value.usageCalls === undefined ? null : Array.from(value.usageCalls).map(item => item === undefined ? null : item.toString()),
            "inFlightMax": value.inFlightMax === undefined ? null : Array.from(value.inFlightMax).map(item => item === undefined ? null : item.toString()),
            "waitTime": DurationSeries_JsonCodec.instance.encode(BaboonCodecContext.Default, value.waitTime),
            "request": DurationSeries_JsonCodec.instance.encode(BaboonCodecContext.Default, value.request),
            "total": DurationSeries_JsonCodec.instance.encode(BaboonCodecContext.Default, value.total),
            "range": Totals_JsonCodec.instance.encode(BaboonCodecContext.Default, value.range),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Calls {
        if (this !== Calls_JsonCodec .lazyInstance.value) {
            return Calls_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Calls (
            obj["role"] as string,
            obj["purpose"] as string,
            (obj["completed"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            (obj["cancelled"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            new Map(Object.entries(obj["failed"] as Record<string, unknown>).map(([k, v]) => [k, (v as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item))])),
            obj["texts"] === undefined || obj["texts"] === null ? undefined : obj["texts"] === undefined || obj["texts"] === null ? undefined : (obj["texts"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            obj["bytes"] === undefined || obj["bytes"] === null ? undefined : obj["bytes"] === undefined || obj["bytes"] === null ? undefined : (obj["bytes"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            obj["inputTokens"] === undefined || obj["inputTokens"] === null ? undefined : obj["inputTokens"] === undefined || obj["inputTokens"] === null ? undefined : (obj["inputTokens"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            obj["outputTokens"] === undefined || obj["outputTokens"] === null ? undefined : obj["outputTokens"] === undefined || obj["outputTokens"] === null ? undefined : (obj["outputTokens"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            obj["usageCalls"] === undefined || obj["usageCalls"] === null ? undefined : obj["usageCalls"] === undefined || obj["usageCalls"] === null ? undefined : (obj["usageCalls"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            obj["inFlightMax"] === undefined || obj["inFlightMax"] === null ? undefined : obj["inFlightMax"] === undefined || obj["inFlightMax"] === null ? undefined : (obj["inFlightMax"] as unknown[]).map(item => item === undefined || item === null ? undefined : BaboonJsonDecode.i64(item)),
            DurationSeries_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["waitTime"]),
            DurationSeries_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["request"]),
            DurationSeries_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["total"]),
            Totals_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["range"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Calls_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Calls_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Calls'
    public baboonTypeIdentifier() {
        return Calls_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Calls_JsonCodec())
    public static get instance(): Calls_JsonCodec {
        return Calls_JsonCodec.lazyInstance.value
    }
}

export class Calls_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Calls, writer: BaboonBinWriter): void {
        if (this !== Calls_UEBACodec.lazyInstance.value) {
            Calls_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.role);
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
                BinTools.writeString(buffer, value.purpose);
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
                BinTools.writeI32(buffer, Array.from(value.completed).length);
            for (const item of value.completed) {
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
                BinTools.writeI32(buffer, Array.from(value.cancelled).length);
            for (const item of value.cancelled) {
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
                BinTools.writeI32(buffer, value.failed.size);
            for (const [k, v] of value.failed) {
                BinTools.writeString(buffer, k);
                BinTools.writeI32(buffer, Array.from(v).length);
                for (const item of v) {
                    if (item === undefined) {
                        BinTools.writeByte(buffer, 0);
                    } else {
                        BinTools.writeByte(buffer, 1);
                        BinTools.writeI64(buffer, item);
                    }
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
                if (value.texts === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.texts).length);
                for (const item of value.texts) {
                    if (item === undefined) {
                        BinTools.writeByte(buffer, 0);
                    } else {
                        BinTools.writeByte(buffer, 1);
                        BinTools.writeI64(buffer, item);
                    }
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
                if (value.bytes === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.bytes).length);
                for (const item of value.bytes) {
                    if (item === undefined) {
                        BinTools.writeByte(buffer, 0);
                    } else {
                        BinTools.writeByte(buffer, 1);
                        BinTools.writeI64(buffer, item);
                    }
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
                if (value.inputTokens === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.inputTokens).length);
                for (const item of value.inputTokens) {
                    if (item === undefined) {
                        BinTools.writeByte(buffer, 0);
                    } else {
                        BinTools.writeByte(buffer, 1);
                        BinTools.writeI64(buffer, item);
                    }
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
                if (value.outputTokens === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.outputTokens).length);
                for (const item of value.outputTokens) {
                    if (item === undefined) {
                        BinTools.writeByte(buffer, 0);
                    } else {
                        BinTools.writeByte(buffer, 1);
                        BinTools.writeI64(buffer, item);
                    }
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
                if (value.usageCalls === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.usageCalls).length);
                for (const item of value.usageCalls) {
                    if (item === undefined) {
                        BinTools.writeByte(buffer, 0);
                    } else {
                        BinTools.writeByte(buffer, 1);
                        BinTools.writeI64(buffer, item);
                    }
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
                if (value.inFlightMax === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, Array.from(value.inFlightMax).length);
                for (const item of value.inFlightMax) {
                    if (item === undefined) {
                        BinTools.writeByte(buffer, 0);
                    } else {
                        BinTools.writeByte(buffer, 1);
                        BinTools.writeI64(buffer, item);
                    }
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
                DurationSeries_UEBACodec.instance.encode(ctx, value.waitTime, buffer);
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
                DurationSeries_UEBACodec.instance.encode(ctx, value.request, buffer);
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
                DurationSeries_UEBACodec.instance.encode(ctx, value.total, buffer);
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
                Totals_UEBACodec.instance.encode(ctx, value.range, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.role);
            BinTools.writeString(writer, value.purpose);
            BinTools.writeI32(writer, Array.from(value.completed).length);
            for (const item of value.completed) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, Array.from(value.cancelled).length);
            for (const item of value.cancelled) {
                if (item === undefined) {
                    BinTools.writeByte(writer, 0);
                } else {
                    BinTools.writeByte(writer, 1);
                    BinTools.writeI64(writer, item);
                }
            }
            BinTools.writeI32(writer, value.failed.size);
            for (const [k, v] of value.failed) {
                BinTools.writeString(writer, k);
                BinTools.writeI32(writer, Array.from(v).length);
                for (const item of v) {
                    if (item === undefined) {
                        BinTools.writeByte(writer, 0);
                    } else {
                        BinTools.writeByte(writer, 1);
                        BinTools.writeI64(writer, item);
                    }
                }
            }
            if (value.texts === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.texts).length);
                for (const item of value.texts) {
                    if (item === undefined) {
                        BinTools.writeByte(writer, 0);
                    } else {
                        BinTools.writeByte(writer, 1);
                        BinTools.writeI64(writer, item);
                    }
                }
            }
            if (value.bytes === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.bytes).length);
                for (const item of value.bytes) {
                    if (item === undefined) {
                        BinTools.writeByte(writer, 0);
                    } else {
                        BinTools.writeByte(writer, 1);
                        BinTools.writeI64(writer, item);
                    }
                }
            }
            if (value.inputTokens === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.inputTokens).length);
                for (const item of value.inputTokens) {
                    if (item === undefined) {
                        BinTools.writeByte(writer, 0);
                    } else {
                        BinTools.writeByte(writer, 1);
                        BinTools.writeI64(writer, item);
                    }
                }
            }
            if (value.outputTokens === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.outputTokens).length);
                for (const item of value.outputTokens) {
                    if (item === undefined) {
                        BinTools.writeByte(writer, 0);
                    } else {
                        BinTools.writeByte(writer, 1);
                        BinTools.writeI64(writer, item);
                    }
                }
            }
            if (value.usageCalls === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.usageCalls).length);
                for (const item of value.usageCalls) {
                    if (item === undefined) {
                        BinTools.writeByte(writer, 0);
                    } else {
                        BinTools.writeByte(writer, 1);
                        BinTools.writeI64(writer, item);
                    }
                }
            }
            if (value.inFlightMax === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, Array.from(value.inFlightMax).length);
                for (const item of value.inFlightMax) {
                    if (item === undefined) {
                        BinTools.writeByte(writer, 0);
                    } else {
                        BinTools.writeByte(writer, 1);
                        BinTools.writeI64(writer, item);
                    }
                }
            }
            DurationSeries_UEBACodec.instance.encode(ctx, value.waitTime, writer);
            DurationSeries_UEBACodec.instance.encode(ctx, value.request, writer);
            DurationSeries_UEBACodec.instance.encode(ctx, value.total, writer);
            Totals_UEBACodec.instance.encode(ctx, value.range, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Calls {
        if (this !== Calls_UEBACodec .lazyInstance.value) {
            return Calls_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 15);
        if (ctx.useIndices && indexCount !== 15) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const role = BinTools.readString(reader);
        const purpose = BinTools.readString(reader);
        const completed = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const cancelled = Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)));
        const failed = new Map(Array.from({ length: BinTools.readCount(reader) }, () => [BinTools.readString(reader), Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader)))] as const));
        const texts = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader))));
        const bytes = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader))));
        const inputTokens = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader))));
        const outputTokens = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader))));
        const usageCalls = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader))));
        const inFlightMax = (!BinTools.readBool(reader) ? undefined : Array.from({ length: BinTools.readCount(reader) }, () => (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader))));
        const waitTime = DurationSeries_UEBACodec.instance.decode(ctx, reader);
        const request = DurationSeries_UEBACodec.instance.decode(ctx, reader);
        const total = DurationSeries_UEBACodec.instance.decode(ctx, reader);
        const range = Totals_UEBACodec.instance.decode(ctx, reader);
        return new Calls(
            role,
            purpose,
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
            range,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Calls_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Calls_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Calls'
    public baboonTypeIdentifier() {
        return Calls_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Calls_UEBACodec())
    public static get instance(): Calls_UEBACodec {
        return Calls_UEBACodec.lazyInstance.value
    }
}