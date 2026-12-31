import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ModelPurpose, ModelPurpose_JsonCodec, ModelPurpose_UEBACodec} from './ModelPurpose.js'
import {TokenRateWindow, TokenRateWindow_JsonCodec, TokenRateWindow_UEBACodec} from './TokenRateWindow.js'

export class ModelUsageSlice implements BaboonGeneratedLatest {
    private readonly _purpose: ModelPurpose;
    private readonly _inFlight: number;
    private readonly _finishedCalls: bigint;
    private readonly _failedCalls: bigint;
    private readonly _cancelledCalls: bigint;
    private readonly _invalidUsageCalls: bigint;
    private readonly _input: TokenRateWindow;
    private readonly _output: TokenRateWindow | undefined;
    private readonly _reasoningSubset: TokenRateWindow | undefined;

    constructor(purpose: ModelPurpose, inFlight: number, finishedCalls: bigint, failedCalls: bigint, cancelledCalls: bigint, invalidUsageCalls: bigint, input: TokenRateWindow, output: TokenRateWindow | undefined, reasoningSubset: TokenRateWindow | undefined) {
        this._purpose = purpose
        this._inFlight = inFlight
        this._finishedCalls = finishedCalls
        this._failedCalls = failedCalls
        this._cancelledCalls = cancelledCalls
        this._invalidUsageCalls = invalidUsageCalls
        this._input = input
        this._output = output
        this._reasoningSubset = reasoningSubset
    }

    public get purpose(): ModelPurpose {
        return this._purpose;
    }
    public get inFlight(): number {
        return this._inFlight;
    }
    public get finishedCalls(): bigint {
        return this._finishedCalls;
    }
    public get failedCalls(): bigint {
        return this._failedCalls;
    }
    public get cancelledCalls(): bigint {
        return this._cancelledCalls;
    }
    public get invalidUsageCalls(): bigint {
        return this._invalidUsageCalls;
    }
    public get input(): TokenRateWindow {
        return this._input;
    }
    public get output(): TokenRateWindow | undefined {
        return this._output;
    }
    public get reasoningSubset(): TokenRateWindow | undefined {
        return this._reasoningSubset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            purpose: this._purpose,
            inFlight: this._inFlight,
            finishedCalls: this._finishedCalls,
            failedCalls: this._failedCalls,
            cancelledCalls: this._cancelledCalls,
            invalidUsageCalls: this._invalidUsageCalls,
            input: this._input,
            output: this._output !== undefined ? this._output : undefined,
            reasoningSubset: this._reasoningSubset !== undefined ? this._reasoningSubset : undefined
        };
    }

    public with(overrides: {purpose?: ModelPurpose; inFlight?: number; finishedCalls?: bigint; failedCalls?: bigint; cancelledCalls?: bigint; invalidUsageCalls?: bigint; input?: TokenRateWindow; output?: TokenRateWindow | undefined; reasoningSubset?: TokenRateWindow | undefined}): ModelUsageSlice {
        return new ModelUsageSlice(
            'purpose' in overrides ? overrides.purpose! : this._purpose,
            'inFlight' in overrides ? overrides.inFlight! : this._inFlight,
            'finishedCalls' in overrides ? overrides.finishedCalls! : this._finishedCalls,
            'failedCalls' in overrides ? overrides.failedCalls! : this._failedCalls,
            'cancelledCalls' in overrides ? overrides.cancelledCalls! : this._cancelledCalls,
            'invalidUsageCalls' in overrides ? overrides.invalidUsageCalls! : this._invalidUsageCalls,
            'input' in overrides ? overrides.input! : this._input,
            'output' in overrides ? overrides.output! : this._output,
            'reasoningSubset' in overrides ? overrides.reasoningSubset! : this._reasoningSubset
        );
    }

    public static fromPlain(obj: {purpose: ModelPurpose; inFlight: number; finishedCalls: bigint; failedCalls: bigint; cancelledCalls: bigint; invalidUsageCalls: bigint; input: TokenRateWindow; output: TokenRateWindow | undefined; reasoningSubset: TokenRateWindow | undefined}): ModelUsageSlice {
        return new ModelUsageSlice(
            obj.purpose,
            obj.inFlight,
            obj.finishedCalls,
            obj.failedCalls,
            obj.cancelledCalls,
            obj.invalidUsageCalls,
            obj.input,
            obj.output,
            obj.reasoningSubset
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelUsageSlice.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelUsageSlice.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelUsageSlice'
    public baboonTypeIdentifier() {
        return ModelUsageSlice.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ModelUsageSlice.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ModelUsageSlice.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ModelUsageSlice.BaboonMinReaderVersions
    }
    public static jsonCodec(): ModelUsageSlice_JsonCodec {
        return ModelUsageSlice_JsonCodec.instance
    }
    public static binCodec(): ModelUsageSlice_UEBACodec {
        return ModelUsageSlice_UEBACodec.instance
    }
}

export class ModelUsageSlice_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ModelUsageSlice): unknown {
        if (this !== ModelUsageSlice_JsonCodec.lazyInstance.value) {
          return ModelUsageSlice_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "purpose": ModelPurpose_JsonCodec.instance.encode(BaboonCodecContext.Default, value.purpose),
            "inFlight": value.inFlight,
            "finishedCalls": value.finishedCalls.toString(),
            "failedCalls": value.failedCalls.toString(),
            "cancelledCalls": value.cancelledCalls.toString(),
            "invalidUsageCalls": value.invalidUsageCalls.toString(),
            "input": TokenRateWindow_JsonCodec.instance.encode(BaboonCodecContext.Default, value.input),
            "output": value.output === undefined ? null : TokenRateWindow_JsonCodec.instance.encode(BaboonCodecContext.Default, value.output),
            "reasoningSubset": value.reasoningSubset === undefined ? null : TokenRateWindow_JsonCodec.instance.encode(BaboonCodecContext.Default, value.reasoningSubset),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ModelUsageSlice {
        if (this !== ModelUsageSlice_JsonCodec .lazyInstance.value) {
            return ModelUsageSlice_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ModelUsageSlice (
            ModelPurpose_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["purpose"]),
            BaboonJsonDecode.i32(obj["inFlight"]),
            BaboonJsonDecode.i64(obj["finishedCalls"]),
            BaboonJsonDecode.i64(obj["failedCalls"]),
            BaboonJsonDecode.i64(obj["cancelledCalls"]),
            BaboonJsonDecode.i64(obj["invalidUsageCalls"]),
            TokenRateWindow_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["input"]),
            obj["output"] === undefined || obj["output"] === null ? undefined : obj["output"] === undefined || obj["output"] === null ? undefined : TokenRateWindow_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["output"]),
            obj["reasoningSubset"] === undefined || obj["reasoningSubset"] === null ? undefined : obj["reasoningSubset"] === undefined || obj["reasoningSubset"] === null ? undefined : TokenRateWindow_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["reasoningSubset"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelUsageSlice_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelUsageSlice_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelUsageSlice'
    public baboonTypeIdentifier() {
        return ModelUsageSlice_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ModelUsageSlice_JsonCodec())
    public static get instance(): ModelUsageSlice_JsonCodec {
        return ModelUsageSlice_JsonCodec.lazyInstance.value
    }
}

export class ModelUsageSlice_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ModelUsageSlice, writer: BaboonBinWriter): void {
        if (this !== ModelUsageSlice_UEBACodec.lazyInstance.value) {
            ModelUsageSlice_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                ModelPurpose_UEBACodec.instance.encode(ctx, value.purpose, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.inFlight);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.finishedCalls);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.failedCalls);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.cancelledCalls);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.invalidUsageCalls);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                TokenRateWindow_UEBACodec.instance.encode(ctx, value.input, buffer);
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
                if (value.output === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                TokenRateWindow_UEBACodec.instance.encode(ctx, value.output, buffer);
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
                if (value.reasoningSubset === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                TokenRateWindow_UEBACodec.instance.encode(ctx, value.reasoningSubset, buffer);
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
            ModelPurpose_UEBACodec.instance.encode(ctx, value.purpose, writer);
            BinTools.writeI32(writer, value.inFlight);
            BinTools.writeI64(writer, value.finishedCalls);
            BinTools.writeI64(writer, value.failedCalls);
            BinTools.writeI64(writer, value.cancelledCalls);
            BinTools.writeI64(writer, value.invalidUsageCalls);
            TokenRateWindow_UEBACodec.instance.encode(ctx, value.input, writer);
            if (value.output === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                TokenRateWindow_UEBACodec.instance.encode(ctx, value.output, writer);
            }
            if (value.reasoningSubset === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                TokenRateWindow_UEBACodec.instance.encode(ctx, value.reasoningSubset, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ModelUsageSlice {
        if (this !== ModelUsageSlice_UEBACodec .lazyInstance.value) {
            return ModelUsageSlice_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const purpose = ModelPurpose_UEBACodec.instance.decode(ctx, reader);
        const inFlight = BinTools.readI32(reader);
        const finishedCalls = BinTools.readI64(reader);
        const failedCalls = BinTools.readI64(reader);
        const cancelledCalls = BinTools.readI64(reader);
        const invalidUsageCalls = BinTools.readI64(reader);
        const input = TokenRateWindow_UEBACodec.instance.decode(ctx, reader);
        const output = (!BinTools.readBool(reader) ? undefined : TokenRateWindow_UEBACodec.instance.decode(ctx, reader));
        const reasoningSubset = (!BinTools.readBool(reader) ? undefined : TokenRateWindow_UEBACodec.instance.decode(ctx, reader));
        return new ModelUsageSlice(
            purpose,
            inFlight,
            finishedCalls,
            failedCalls,
            cancelledCalls,
            invalidUsageCalls,
            input,
            output,
            reasoningSubset,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelUsageSlice_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelUsageSlice_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelUsageSlice'
    public baboonTypeIdentifier() {
        return ModelUsageSlice_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ModelUsageSlice_UEBACodec())
    public static get instance(): ModelUsageSlice_UEBACodec {
        return ModelUsageSlice_UEBACodec.lazyInstance.value
    }
}