import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class PassagePoint implements BaboonGeneratedLatest {
    private readonly _messageId: string;
    private readonly _messagePosition: number;
    private readonly _byteOffset: number;

    constructor(messageId: string, messagePosition: number, byteOffset: number) {
        this._messageId = messageId
        this._messagePosition = messagePosition
        this._byteOffset = byteOffset
    }

    public get messageId(): string {
        return this._messageId;
    }
    public get messagePosition(): number {
        return this._messagePosition;
    }
    public get byteOffset(): number {
        return this._byteOffset;
    }

    public toJSON(): Record<string, unknown> {
        return {
            messageId: this._messageId,
            messagePosition: this._messagePosition,
            byteOffset: this._byteOffset
        };
    }

    public with(overrides: {messageId?: string; messagePosition?: number; byteOffset?: number}): PassagePoint {
        return new PassagePoint(
            'messageId' in overrides ? overrides.messageId! : this._messageId,
            'messagePosition' in overrides ? overrides.messagePosition! : this._messagePosition,
            'byteOffset' in overrides ? overrides.byteOffset! : this._byteOffset
        );
    }

    public static fromPlain(obj: {messageId: string; messagePosition: number; byteOffset: number}): PassagePoint {
        return new PassagePoint(
            obj.messageId,
            obj.messagePosition,
            obj.byteOffset
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassagePoint.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassagePoint.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassagePoint'
    public baboonTypeIdentifier() {
        return PassagePoint.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return PassagePoint.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return PassagePoint.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return PassagePoint.BaboonMinReaderVersions
    }
    public static jsonCodec(): PassagePoint_JsonCodec {
        return PassagePoint_JsonCodec.instance
    }
    public static binCodec(): PassagePoint_UEBACodec {
        return PassagePoint_UEBACodec.instance
    }
}

export class PassagePoint_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PassagePoint): unknown {
        if (this !== PassagePoint_JsonCodec.lazyInstance.value) {
          return PassagePoint_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "messageId": value.messageId,
            "messagePosition": value.messagePosition,
            "byteOffset": value.byteOffset,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PassagePoint {
        if (this !== PassagePoint_JsonCodec .lazyInstance.value) {
            return PassagePoint_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PassagePoint (
            obj["messageId"] as string,
            BaboonJsonDecode.i32(obj["messagePosition"]),
            BaboonJsonDecode.i32(obj["byteOffset"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassagePoint_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassagePoint_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassagePoint'
    public baboonTypeIdentifier() {
        return PassagePoint_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassagePoint_JsonCodec())
    public static get instance(): PassagePoint_JsonCodec {
        return PassagePoint_JsonCodec.lazyInstance.value
    }
}

export class PassagePoint_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PassagePoint, writer: BaboonBinWriter): void {
        if (this !== PassagePoint_UEBACodec.lazyInstance.value) {
            PassagePoint_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.byteOffset);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.messageId);
            BinTools.writeI32(writer, value.messagePosition);
            BinTools.writeI32(writer, value.byteOffset);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PassagePoint {
        if (this !== PassagePoint_UEBACodec .lazyInstance.value) {
            return PassagePoint_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const messageId = BinTools.readString(reader);
        const messagePosition = BinTools.readI32(reader);
        const byteOffset = BinTools.readI32(reader);
        return new PassagePoint(
            messageId,
            messagePosition,
            byteOffset,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassagePoint_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassagePoint_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassagePoint'
    public baboonTypeIdentifier() {
        return PassagePoint_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassagePoint_UEBACodec())
    public static get instance(): PassagePoint_UEBACodec {
        return PassagePoint_UEBACodec.lazyInstance.value
    }
}