import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Span implements BaboonGeneratedLatest {
    private readonly _message: string;
    private readonly _start: number;
    private readonly _end: number;

    constructor(message: string, start: number, end: number) {
        this._message = message
        this._start = start
        this._end = end
    }

    public get message(): string {
        return this._message;
    }
    public get start(): number {
        return this._start;
    }
    public get end(): number {
        return this._end;
    }

    public toJSON(): Record<string, unknown> {
        return {
            message: this._message,
            start: this._start,
            end: this._end
        };
    }

    public with(overrides: {message?: string; start?: number; end?: number}): Span {
        return new Span(
            'message' in overrides ? overrides.message! : this._message,
            'start' in overrides ? overrides.start! : this._start,
            'end' in overrides ? overrides.end! : this._end
        );
    }

    public static fromPlain(obj: {message: string; start: number; end: number}): Span {
        return new Span(
            obj.message,
            obj.start,
            obj.end
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Span.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Span.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Span'
    public baboonTypeIdentifier() {
        return Span.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Span.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Span.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Span.BaboonMinReaderVersions
    }
    public static jsonCodec(): Span_JsonCodec {
        return Span_JsonCodec.instance
    }
    public static binCodec(): Span_UEBACodec {
        return Span_UEBACodec.instance
    }
}

export class Span_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Span): unknown {
        if (this !== Span_JsonCodec.lazyInstance.value) {
          return Span_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "message": value.message,
            "start": value.start,
            "end": value.end,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Span {
        if (this !== Span_JsonCodec .lazyInstance.value) {
            return Span_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Span (
            obj["message"] as string,
            BaboonJsonDecode.i32(obj["start"]),
            BaboonJsonDecode.i32(obj["end"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Span_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Span_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Span'
    public baboonTypeIdentifier() {
        return Span_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Span_JsonCodec())
    public static get instance(): Span_JsonCodec {
        return Span_JsonCodec.lazyInstance.value
    }
}

export class Span_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Span, writer: BaboonBinWriter): void {
        if (this !== Span_UEBACodec.lazyInstance.value) {
            Span_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.message);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.start);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.end);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.message);
            BinTools.writeI32(writer, value.start);
            BinTools.writeI32(writer, value.end);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Span {
        if (this !== Span_UEBACodec .lazyInstance.value) {
            return Span_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const message = BinTools.readString(reader);
        const start = BinTools.readI32(reader);
        const end = BinTools.readI32(reader);
        return new Span(
            message,
            start,
            end,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Span_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Span_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Span'
    public baboonTypeIdentifier() {
        return Span_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Span_UEBACodec())
    public static get instance(): Span_UEBACodec {
        return Span_UEBACodec.lazyInstance.value
    }
}