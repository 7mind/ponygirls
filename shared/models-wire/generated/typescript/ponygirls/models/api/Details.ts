import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Details implements BaboonGeneratedLatest {
    private readonly _name: string;
    private readonly _weights: string;
    private readonly _runtime: string;
    private readonly _dtype: string;
    private readonly _pooling: string;
    private readonly _maxInputTokens: number;
    private readonly _nativeDimensions: number;
    private readonly _matryoshka: Array<number>;

    constructor(name: string, weights: string, runtime: string, dtype: string, pooling: string, maxInputTokens: number, nativeDimensions: number, matryoshka: Array<number>) {
        this._name = name
        this._weights = weights
        this._runtime = runtime
        this._dtype = dtype
        this._pooling = pooling
        this._maxInputTokens = maxInputTokens
        this._nativeDimensions = nativeDimensions
        this._matryoshka = matryoshka
    }

    public get name(): string {
        return this._name;
    }
    public get weights(): string {
        return this._weights;
    }
    public get runtime(): string {
        return this._runtime;
    }
    public get dtype(): string {
        return this._dtype;
    }
    public get pooling(): string {
        return this._pooling;
    }
    public get maxInputTokens(): number {
        return this._maxInputTokens;
    }
    public get nativeDimensions(): number {
        return this._nativeDimensions;
    }
    public get matryoshka(): Array<number> {
        return this._matryoshka;
    }

    public toJSON(): Record<string, unknown> {
        return {
            name: this._name,
            weights: this._weights,
            runtime: this._runtime,
            dtype: this._dtype,
            pooling: this._pooling,
            maxInputTokens: this._maxInputTokens,
            nativeDimensions: this._nativeDimensions,
            matryoshka: this._matryoshka
        };
    }

    public with(overrides: {name?: string; weights?: string; runtime?: string; dtype?: string; pooling?: string; maxInputTokens?: number; nativeDimensions?: number; matryoshka?: Array<number>}): Details {
        return new Details(
            'name' in overrides ? overrides.name! : this._name,
            'weights' in overrides ? overrides.weights! : this._weights,
            'runtime' in overrides ? overrides.runtime! : this._runtime,
            'dtype' in overrides ? overrides.dtype! : this._dtype,
            'pooling' in overrides ? overrides.pooling! : this._pooling,
            'maxInputTokens' in overrides ? overrides.maxInputTokens! : this._maxInputTokens,
            'nativeDimensions' in overrides ? overrides.nativeDimensions! : this._nativeDimensions,
            'matryoshka' in overrides ? overrides.matryoshka! : this._matryoshka
        );
    }

    public static fromPlain(obj: {name: string; weights: string; runtime: string; dtype: string; pooling: string; maxInputTokens: number; nativeDimensions: number; matryoshka: Array<number>}): Details {
        return new Details(
            obj.name,
            obj.weights,
            obj.runtime,
            obj.dtype,
            obj.pooling,
            obj.maxInputTokens,
            obj.nativeDimensions,
            obj.matryoshka
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Details.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Details.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Details'
    public baboonTypeIdentifier() {
        return Details.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Details.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Details.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Details.BaboonMinReaderVersions
    }
    public static jsonCodec(): Details_JsonCodec {
        return Details_JsonCodec.instance
    }
    public static binCodec(): Details_UEBACodec {
        return Details_UEBACodec.instance
    }
}

export class Details_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Details): unknown {
        if (this !== Details_JsonCodec.lazyInstance.value) {
          return Details_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "name": value.name,
            "weights": value.weights,
            "runtime": value.runtime,
            "dtype": value.dtype,
            "pooling": value.pooling,
            "maxInputTokens": value.maxInputTokens,
            "nativeDimensions": value.nativeDimensions,
            "matryoshka": Array.from(value.matryoshka),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Details {
        if (this !== Details_JsonCodec .lazyInstance.value) {
            return Details_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Details (
            obj["name"] as string,
            obj["weights"] as string,
            obj["runtime"] as string,
            obj["dtype"] as string,
            obj["pooling"] as string,
            BaboonJsonDecode.i32(obj["maxInputTokens"]),
            BaboonJsonDecode.i32(obj["nativeDimensions"]),
            (obj["matryoshka"] as unknown[]).map(item => BaboonJsonDecode.i32(item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Details_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Details_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Details'
    public baboonTypeIdentifier() {
        return Details_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Details_JsonCodec())
    public static get instance(): Details_JsonCodec {
        return Details_JsonCodec.lazyInstance.value
    }
}

export class Details_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Details, writer: BaboonBinWriter): void {
        if (this !== Details_UEBACodec.lazyInstance.value) {
            Details_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeString(buffer, value.weights);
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
                BinTools.writeString(buffer, value.runtime);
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
                BinTools.writeString(buffer, value.dtype);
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
                BinTools.writeString(buffer, value.pooling);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maxInputTokens);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.nativeDimensions);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.matryoshka).length);
            for (const item of value.matryoshka) {
                BinTools.writeI32(buffer, item);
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
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.weights);
            BinTools.writeString(writer, value.runtime);
            BinTools.writeString(writer, value.dtype);
            BinTools.writeString(writer, value.pooling);
            BinTools.writeI32(writer, value.maxInputTokens);
            BinTools.writeI32(writer, value.nativeDimensions);
            BinTools.writeI32(writer, Array.from(value.matryoshka).length);
            for (const item of value.matryoshka) {
                BinTools.writeI32(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Details {
        if (this !== Details_UEBACodec .lazyInstance.value) {
            return Details_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = BinTools.readString(reader);
        const weights = BinTools.readString(reader);
        const runtime = BinTools.readString(reader);
        const dtype = BinTools.readString(reader);
        const pooling = BinTools.readString(reader);
        const maxInputTokens = BinTools.readI32(reader);
        const nativeDimensions = BinTools.readI32(reader);
        const matryoshka = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readI32(reader));
        return new Details(
            name,
            weights,
            runtime,
            dtype,
            pooling,
            maxInputTokens,
            nativeDimensions,
            matryoshka,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Details_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Details_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Details'
    public baboonTypeIdentifier() {
        return Details_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Details_UEBACodec())
    public static get instance(): Details_UEBACodec {
        return Details_UEBACodec.lazyInstance.value
    }
}