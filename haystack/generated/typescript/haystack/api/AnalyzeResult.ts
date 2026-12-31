import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Span, Span_JsonCodec, Span_UEBACodec} from './Span.js'

export class AnalyzeResult implements BaboonGeneratedLatest {
    private readonly _valid: boolean;
    private readonly _spans: Array<Span>;

    constructor(valid: boolean, spans: Array<Span>) {
        this._valid = valid
        this._spans = spans
    }

    public get valid(): boolean {
        return this._valid;
    }
    public get spans(): Array<Span> {
        return this._spans;
    }

    public toJSON(): Record<string, unknown> {
        return {
            valid: this._valid,
            spans: this._spans
        };
    }

    public with(overrides: {valid?: boolean; spans?: Array<Span>}): AnalyzeResult {
        return new AnalyzeResult(
            'valid' in overrides ? overrides.valid! : this._valid,
            'spans' in overrides ? overrides.spans! : this._spans
        );
    }

    public static fromPlain(obj: {valid: boolean; spans: Array<Span>}): AnalyzeResult {
        return new AnalyzeResult(
            obj.valid,
            obj.spans
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AnalyzeResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return AnalyzeResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#AnalyzeResult'
    public baboonTypeIdentifier() {
        return AnalyzeResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return AnalyzeResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return AnalyzeResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return AnalyzeResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): AnalyzeResult_JsonCodec {
        return AnalyzeResult_JsonCodec.instance
    }
    public static binCodec(): AnalyzeResult_UEBACodec {
        return AnalyzeResult_UEBACodec.instance
    }
}

export class AnalyzeResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AnalyzeResult): unknown {
        if (this !== AnalyzeResult_JsonCodec.lazyInstance.value) {
          return AnalyzeResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "valid": value.valid,
            "spans": Array.from(value.spans).map(item => Span_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AnalyzeResult {
        if (this !== AnalyzeResult_JsonCodec .lazyInstance.value) {
            return AnalyzeResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new AnalyzeResult (
            obj["valid"] as boolean,
            (obj["spans"] as unknown[]).map(item => Span_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AnalyzeResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return AnalyzeResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#AnalyzeResult'
    public baboonTypeIdentifier() {
        return AnalyzeResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AnalyzeResult_JsonCodec())
    public static get instance(): AnalyzeResult_JsonCodec {
        return AnalyzeResult_JsonCodec.lazyInstance.value
    }
}

export class AnalyzeResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AnalyzeResult, writer: BaboonBinWriter): void {
        if (this !== AnalyzeResult_UEBACodec.lazyInstance.value) {
            AnalyzeResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.valid);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.spans).length);
            for (const item of value.spans) {
                Span_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeBool(writer, value.valid);
            BinTools.writeI32(writer, Array.from(value.spans).length);
            for (const item of value.spans) {
                Span_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AnalyzeResult {
        if (this !== AnalyzeResult_UEBACodec .lazyInstance.value) {
            return AnalyzeResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const valid = BinTools.readBool(reader);
        const spans = Array.from({ length: BinTools.readCount(reader) }, () => Span_UEBACodec.instance.decode(ctx, reader));
        return new AnalyzeResult(
            valid,
            spans,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return AnalyzeResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return AnalyzeResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#AnalyzeResult'
    public baboonTypeIdentifier() {
        return AnalyzeResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AnalyzeResult_UEBACodec())
    public static get instance(): AnalyzeResult_UEBACodec {
        return AnalyzeResult_UEBACodec.lazyInstance.value
    }
}