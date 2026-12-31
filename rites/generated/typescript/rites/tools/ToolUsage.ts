import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ToolCost, ToolCost_JsonCodec, ToolCost_UEBACodec} from './ToolCost.js'

export class ToolUsage implements BaboonGeneratedLatest {
    private readonly _input: number;
    private readonly _output: number;
    private readonly _cacheRead: number;
    private readonly _cacheWrite: number;
    private readonly _cacheWrite1h: number | undefined;
    private readonly _reasoning: number | undefined;
    private readonly _imageOutput: number | undefined;
    private readonly _totalTokens: number;
    private readonly _cost: ToolCost;

    constructor(input: number, output: number, cacheRead: number, cacheWrite: number, cacheWrite1h: number | undefined, reasoning: number | undefined, imageOutput: number | undefined, totalTokens: number, cost: ToolCost) {
        this._input = input
        this._output = output
        this._cacheRead = cacheRead
        this._cacheWrite = cacheWrite
        this._cacheWrite1h = cacheWrite1h
        this._reasoning = reasoning
        this._imageOutput = imageOutput
        this._totalTokens = totalTokens
        this._cost = cost
    }

    public get input(): number {
        return this._input;
    }
    public get output(): number {
        return this._output;
    }
    public get cacheRead(): number {
        return this._cacheRead;
    }
    public get cacheWrite(): number {
        return this._cacheWrite;
    }
    public get cacheWrite1h(): number | undefined {
        return this._cacheWrite1h;
    }
    public get reasoning(): number | undefined {
        return this._reasoning;
    }
    public get imageOutput(): number | undefined {
        return this._imageOutput;
    }
    public get totalTokens(): number {
        return this._totalTokens;
    }
    public get cost(): ToolCost {
        return this._cost;
    }

    public toJSON(): Record<string, unknown> {
        return {
            input: this._input,
            output: this._output,
            cacheRead: this._cacheRead,
            cacheWrite: this._cacheWrite,
            cacheWrite1h: this._cacheWrite1h !== undefined ? this._cacheWrite1h : undefined,
            reasoning: this._reasoning !== undefined ? this._reasoning : undefined,
            imageOutput: this._imageOutput !== undefined ? this._imageOutput : undefined,
            totalTokens: this._totalTokens,
            cost: this._cost
        };
    }

    public with(overrides: {input?: number; output?: number; cacheRead?: number; cacheWrite?: number; cacheWrite1h?: number | undefined; reasoning?: number | undefined; imageOutput?: number | undefined; totalTokens?: number; cost?: ToolCost}): ToolUsage {
        return new ToolUsage(
            'input' in overrides ? overrides.input! : this._input,
            'output' in overrides ? overrides.output! : this._output,
            'cacheRead' in overrides ? overrides.cacheRead! : this._cacheRead,
            'cacheWrite' in overrides ? overrides.cacheWrite! : this._cacheWrite,
            'cacheWrite1h' in overrides ? overrides.cacheWrite1h! : this._cacheWrite1h,
            'reasoning' in overrides ? overrides.reasoning! : this._reasoning,
            'imageOutput' in overrides ? overrides.imageOutput! : this._imageOutput,
            'totalTokens' in overrides ? overrides.totalTokens! : this._totalTokens,
            'cost' in overrides ? overrides.cost! : this._cost
        );
    }

    public static fromPlain(obj: {input: number; output: number; cacheRead: number; cacheWrite: number; cacheWrite1h: number | undefined; reasoning: number | undefined; imageOutput: number | undefined; totalTokens: number; cost: ToolCost}): ToolUsage {
        return new ToolUsage(
            obj.input,
            obj.output,
            obj.cacheRead,
            obj.cacheWrite,
            obj.cacheWrite1h,
            obj.reasoning,
            obj.imageOutput,
            obj.totalTokens,
            obj.cost
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolUsage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolUsage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolUsage'
    public baboonTypeIdentifier() {
        return ToolUsage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolUsage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolUsage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolUsage.BaboonMinReaderVersions
    }
    public static jsonCodec(): ToolUsage_JsonCodec {
        return ToolUsage_JsonCodec.instance
    }
    public static binCodec(): ToolUsage_UEBACodec {
        return ToolUsage_UEBACodec.instance
    }
}

export class ToolUsage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolUsage): unknown {
        if (this !== ToolUsage_JsonCodec.lazyInstance.value) {
          return ToolUsage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "input": value.input,
            "output": value.output,
            "cacheRead": value.cacheRead,
            "cacheWrite": value.cacheWrite,
            "cacheWrite1h": value.cacheWrite1h === undefined ? null : value.cacheWrite1h,
            "reasoning": value.reasoning === undefined ? null : value.reasoning,
            "imageOutput": value.imageOutput === undefined ? null : value.imageOutput,
            "totalTokens": value.totalTokens,
            "cost": ToolCost_JsonCodec.instance.encode(BaboonCodecContext.Default, value.cost),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolUsage {
        if (this !== ToolUsage_JsonCodec .lazyInstance.value) {
            return ToolUsage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolUsage (
            obj["input"] as number,
            obj["output"] as number,
            obj["cacheRead"] as number,
            obj["cacheWrite"] as number,
            obj["cacheWrite1h"] === undefined || obj["cacheWrite1h"] === null ? undefined : obj["cacheWrite1h"] === undefined || obj["cacheWrite1h"] === null ? undefined : obj["cacheWrite1h"] as number,
            obj["reasoning"] === undefined || obj["reasoning"] === null ? undefined : obj["reasoning"] === undefined || obj["reasoning"] === null ? undefined : obj["reasoning"] as number,
            obj["imageOutput"] === undefined || obj["imageOutput"] === null ? undefined : obj["imageOutput"] === undefined || obj["imageOutput"] === null ? undefined : obj["imageOutput"] as number,
            obj["totalTokens"] as number,
            ToolCost_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["cost"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolUsage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolUsage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolUsage'
    public baboonTypeIdentifier() {
        return ToolUsage_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolUsage_JsonCodec())
    public static get instance(): ToolUsage_JsonCodec {
        return ToolUsage_JsonCodec.lazyInstance.value
    }
}

export class ToolUsage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolUsage, writer: BaboonBinWriter): void {
        if (this !== ToolUsage_UEBACodec.lazyInstance.value) {
            ToolUsage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.input);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.output);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.cacheRead);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.cacheWrite);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.cacheWrite1h === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.cacheWrite1h);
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
                if (value.reasoning === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.reasoning);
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
                if (value.imageOutput === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeF64(buffer, value.imageOutput);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.totalTokens);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                ToolCost_UEBACodec.instance.encode(ctx, value.cost, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeF64(writer, value.input);
            BinTools.writeF64(writer, value.output);
            BinTools.writeF64(writer, value.cacheRead);
            BinTools.writeF64(writer, value.cacheWrite);
            if (value.cacheWrite1h === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.cacheWrite1h);
            }
            if (value.reasoning === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.reasoning);
            }
            if (value.imageOutput === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeF64(writer, value.imageOutput);
            }
            BinTools.writeF64(writer, value.totalTokens);
            ToolCost_UEBACodec.instance.encode(ctx, value.cost, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolUsage {
        if (this !== ToolUsage_UEBACodec .lazyInstance.value) {
            return ToolUsage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const input = BinTools.readF64(reader);
        const output = BinTools.readF64(reader);
        const cacheRead = BinTools.readF64(reader);
        const cacheWrite = BinTools.readF64(reader);
        const cacheWrite1h = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        const reasoning = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        const imageOutput = (!BinTools.readBool(reader) ? undefined : BinTools.readF64(reader));
        const totalTokens = BinTools.readF64(reader);
        const cost = ToolCost_UEBACodec.instance.decode(ctx, reader);
        return new ToolUsage(
            input,
            output,
            cacheRead,
            cacheWrite,
            cacheWrite1h,
            reasoning,
            imageOutput,
            totalTokens,
            cost,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolUsage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolUsage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolUsage'
    public baboonTypeIdentifier() {
        return ToolUsage_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolUsage_UEBACodec())
    public static get instance(): ToolUsage_UEBACodec {
        return ToolUsage_UEBACodec.lazyInstance.value
    }
}