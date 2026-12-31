import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class MessageSearchHit implements BaboonGeneratedLatest {
    private readonly _messageId: string;
    private readonly _position: number;

    constructor(messageId: string, position: number) {
        this._messageId = messageId
        this._position = position
    }

    public get messageId(): string {
        return this._messageId;
    }
    public get position(): number {
        return this._position;
    }

    public toJSON(): Record<string, unknown> {
        return {
            messageId: this._messageId,
            position: this._position
        };
    }

    public with(overrides: {messageId?: string; position?: number}): MessageSearchHit {
        return new MessageSearchHit(
            'messageId' in overrides ? overrides.messageId! : this._messageId,
            'position' in overrides ? overrides.position! : this._position
        );
    }

    public static fromPlain(obj: {messageId: string; position: number}): MessageSearchHit {
        return new MessageSearchHit(
            obj.messageId,
            obj.position
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageSearchHit.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageSearchHit.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageSearchHit'
    public baboonTypeIdentifier() {
        return MessageSearchHit.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return MessageSearchHit.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return MessageSearchHit.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return MessageSearchHit.BaboonMinReaderVersions
    }
    public static jsonCodec(): MessageSearchHit_JsonCodec {
        return MessageSearchHit_JsonCodec.instance
    }
    public static binCodec(): MessageSearchHit_UEBACodec {
        return MessageSearchHit_UEBACodec.instance
    }
}

export class MessageSearchHit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MessageSearchHit): unknown {
        if (this !== MessageSearchHit_JsonCodec.lazyInstance.value) {
          return MessageSearchHit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "messageId": value.messageId,
            "position": value.position,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MessageSearchHit {
        if (this !== MessageSearchHit_JsonCodec .lazyInstance.value) {
            return MessageSearchHit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new MessageSearchHit (
            obj["messageId"] as string,
            BaboonJsonDecode.i32(obj["position"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageSearchHit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageSearchHit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageSearchHit'
    public baboonTypeIdentifier() {
        return MessageSearchHit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageSearchHit_JsonCodec())
    public static get instance(): MessageSearchHit_JsonCodec {
        return MessageSearchHit_JsonCodec.lazyInstance.value
    }
}

export class MessageSearchHit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MessageSearchHit, writer: BaboonBinWriter): void {
        if (this !== MessageSearchHit_UEBACodec.lazyInstance.value) {
            MessageSearchHit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.position);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.messageId);
            BinTools.writeI32(writer, value.position);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MessageSearchHit {
        if (this !== MessageSearchHit_UEBACodec .lazyInstance.value) {
            return MessageSearchHit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const messageId = BinTools.readString(reader);
        const position = BinTools.readI32(reader);
        return new MessageSearchHit(
            messageId,
            position,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return MessageSearchHit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return MessageSearchHit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#MessageSearchHit'
    public baboonTypeIdentifier() {
        return MessageSearchHit_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageSearchHit_UEBACodec())
    public static get instance(): MessageSearchHit_UEBACodec {
        return MessageSearchHit_UEBACodec.lazyInstance.value
    }
}