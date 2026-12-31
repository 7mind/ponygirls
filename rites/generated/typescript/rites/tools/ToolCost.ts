import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ToolCost implements BaboonGeneratedLatest {
    private readonly _input: number;
    private readonly _output: number;
    private readonly _cacheRead: number;
    private readonly _cacheWrite: number;
    private readonly _total: number;
    private readonly _totalFromProvider: boolean | undefined;

    constructor(input: number, output: number, cacheRead: number, cacheWrite: number, total: number, totalFromProvider: boolean | undefined) {
        this._input = input
        this._output = output
        this._cacheRead = cacheRead
        this._cacheWrite = cacheWrite
        this._total = total
        this._totalFromProvider = totalFromProvider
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
    public get total(): number {
        return this._total;
    }
    public get totalFromProvider(): boolean | undefined {
        return this._totalFromProvider;
    }

    public toJSON(): Record<string, unknown> {
        return {
            input: this._input,
            output: this._output,
            cacheRead: this._cacheRead,
            cacheWrite: this._cacheWrite,
            total: this._total,
            totalFromProvider: this._totalFromProvider !== undefined ? this._totalFromProvider : undefined
        };
    }

    public with(overrides: {input?: number; output?: number; cacheRead?: number; cacheWrite?: number; total?: number; totalFromProvider?: boolean | undefined}): ToolCost {
        return new ToolCost(
            'input' in overrides ? overrides.input! : this._input,
            'output' in overrides ? overrides.output! : this._output,
            'cacheRead' in overrides ? overrides.cacheRead! : this._cacheRead,
            'cacheWrite' in overrides ? overrides.cacheWrite! : this._cacheWrite,
            'total' in overrides ? overrides.total! : this._total,
            'totalFromProvider' in overrides ? overrides.totalFromProvider! : this._totalFromProvider
        );
    }

    public static fromPlain(obj: {input: number; output: number; cacheRead: number; cacheWrite: number; total: number; totalFromProvider: boolean | undefined}): ToolCost {
        return new ToolCost(
            obj.input,
            obj.output,
            obj.cacheRead,
            obj.cacheWrite,
            obj.total,
            obj.totalFromProvider
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolCost.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolCost.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolCost'
    public baboonTypeIdentifier() {
        return ToolCost.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolCost.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolCost.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolCost.BaboonMinReaderVersions
    }
    public static jsonCodec(): ToolCost_JsonCodec {
        return ToolCost_JsonCodec.instance
    }
    public static binCodec(): ToolCost_UEBACodec {
        return ToolCost_UEBACodec.instance
    }
}

export class ToolCost_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolCost): unknown {
        if (this !== ToolCost_JsonCodec.lazyInstance.value) {
          return ToolCost_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "input": value.input,
            "output": value.output,
            "cacheRead": value.cacheRead,
            "cacheWrite": value.cacheWrite,
            "total": value.total,
            "totalFromProvider": value.totalFromProvider === undefined ? null : value.totalFromProvider,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolCost {
        if (this !== ToolCost_JsonCodec .lazyInstance.value) {
            return ToolCost_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolCost (
            obj["input"] as number,
            obj["output"] as number,
            obj["cacheRead"] as number,
            obj["cacheWrite"] as number,
            obj["total"] as number,
            obj["totalFromProvider"] === undefined || obj["totalFromProvider"] === null ? undefined : obj["totalFromProvider"] === undefined || obj["totalFromProvider"] === null ? undefined : obj["totalFromProvider"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolCost_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolCost_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolCost'
    public baboonTypeIdentifier() {
        return ToolCost_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolCost_JsonCodec())
    public static get instance(): ToolCost_JsonCodec {
        return ToolCost_JsonCodec.lazyInstance.value
    }
}

export class ToolCost_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolCost, writer: BaboonBinWriter): void {
        if (this !== ToolCost_UEBACodec.lazyInstance.value) {
            ToolCost_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeF64(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.totalFromProvider === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeBool(buffer, value.totalFromProvider);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeF64(writer, value.input);
            BinTools.writeF64(writer, value.output);
            BinTools.writeF64(writer, value.cacheRead);
            BinTools.writeF64(writer, value.cacheWrite);
            BinTools.writeF64(writer, value.total);
            if (value.totalFromProvider === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeBool(writer, value.totalFromProvider);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolCost {
        if (this !== ToolCost_UEBACodec .lazyInstance.value) {
            return ToolCost_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const input = BinTools.readF64(reader);
        const output = BinTools.readF64(reader);
        const cacheRead = BinTools.readF64(reader);
        const cacheWrite = BinTools.readF64(reader);
        const total = BinTools.readF64(reader);
        const totalFromProvider = (!BinTools.readBool(reader) ? undefined : BinTools.readBool(reader));
        return new ToolCost(
            input,
            output,
            cacheRead,
            cacheWrite,
            total,
            totalFromProvider,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolCost_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolCost_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolCost'
    public baboonTypeIdentifier() {
        return ToolCost_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolCost_UEBACodec())
    public static get instance(): ToolCost_UEBACodec {
        return ToolCost_UEBACodec.lazyInstance.value
    }
}