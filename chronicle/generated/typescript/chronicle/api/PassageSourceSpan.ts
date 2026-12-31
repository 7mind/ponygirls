import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class PassageSourceSpan implements BaboonGeneratedLatest {
    private readonly _messageId: string;
    private readonly _messagePosition: number;
    private readonly _start: number;
    private readonly _end: number;

    constructor(messageId: string, messagePosition: number, start: number, end: number) {
        this._messageId = messageId
        this._messagePosition = messagePosition
        this._start = start
        this._end = end
    }

    public get messageId(): string {
        return this._messageId;
    }
    public get messagePosition(): number {
        return this._messagePosition;
    }
    public get start(): number {
        return this._start;
    }
    public get end(): number {
        return this._end;
    }

    public toJSON(): Record<string, unknown> {
        return {
            messageId: this._messageId,
            messagePosition: this._messagePosition,
            start: this._start,
            end: this._end
        };
    }

    public with(overrides: {messageId?: string; messagePosition?: number; start?: number; end?: number}): PassageSourceSpan {
        return new PassageSourceSpan(
            'messageId' in overrides ? overrides.messageId! : this._messageId,
            'messagePosition' in overrides ? overrides.messagePosition! : this._messagePosition,
            'start' in overrides ? overrides.start! : this._start,
            'end' in overrides ? overrides.end! : this._end
        );
    }

    public static fromPlain(obj: {messageId: string; messagePosition: number; start: number; end: number}): PassageSourceSpan {
        return new PassageSourceSpan(
            obj.messageId,
            obj.messagePosition,
            obj.start,
            obj.end
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageSourceSpan.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageSourceSpan.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageSourceSpan'
    public baboonTypeIdentifier() {
        return PassageSourceSpan.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return PassageSourceSpan.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return PassageSourceSpan.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return PassageSourceSpan.BaboonMinReaderVersions
    }
    public static jsonCodec(): PassageSourceSpan_JsonCodec {
        return PassageSourceSpan_JsonCodec.instance
    }
    public static binCodec(): PassageSourceSpan_UEBACodec {
        return PassageSourceSpan_UEBACodec.instance
    }
}

export class PassageSourceSpan_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PassageSourceSpan): unknown {
        if (this !== PassageSourceSpan_JsonCodec.lazyInstance.value) {
          return PassageSourceSpan_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "messageId": value.messageId,
            "messagePosition": value.messagePosition,
            "start": value.start,
            "end": value.end,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PassageSourceSpan {
        if (this !== PassageSourceSpan_JsonCodec .lazyInstance.value) {
            return PassageSourceSpan_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PassageSourceSpan (
            obj["messageId"] as string,
            BaboonJsonDecode.i32(obj["messagePosition"]),
            BaboonJsonDecode.i32(obj["start"]),
            BaboonJsonDecode.i32(obj["end"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageSourceSpan_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageSourceSpan_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageSourceSpan'
    public baboonTypeIdentifier() {
        return PassageSourceSpan_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageSourceSpan_JsonCodec())
    public static get instance(): PassageSourceSpan_JsonCodec {
        return PassageSourceSpan_JsonCodec.lazyInstance.value
    }
}

export class PassageSourceSpan_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PassageSourceSpan, writer: BaboonBinWriter): void {
        if (this !== PassageSourceSpan_UEBACodec.lazyInstance.value) {
            PassageSourceSpan_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.messageId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.messagePosition);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
            BinTools.writeString(writer, value.messageId);
            BinTools.writeI32(writer, value.messagePosition);
            BinTools.writeI32(writer, value.start);
            BinTools.writeI32(writer, value.end);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PassageSourceSpan {
        if (this !== PassageSourceSpan_UEBACodec .lazyInstance.value) {
            return PassageSourceSpan_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const messageId = BinTools.readString(reader);
        const messagePosition = BinTools.readI32(reader);
        const start = BinTools.readI32(reader);
        const end = BinTools.readI32(reader);
        return new PassageSourceSpan(
            messageId,
            messagePosition,
            start,
            end,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageSourceSpan_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageSourceSpan_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageSourceSpan'
    public baboonTypeIdentifier() {
        return PassageSourceSpan_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageSourceSpan_UEBACodec())
    public static get instance(): PassageSourceSpan_UEBACodec {
        return PassageSourceSpan_UEBACodec.lazyInstance.value
    }
}