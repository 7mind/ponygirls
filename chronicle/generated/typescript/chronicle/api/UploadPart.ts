import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Message, Message_JsonCodec, Message_UEBACodec} from './Message.js'

export class UploadPart implements BaboonGeneratedLatest {
    private readonly _ordinal: number;
    private readonly _sha256: string;
    private readonly _raw: string;
    private readonly _messages: Array<Message>;

    constructor(ordinal: number, sha256: string, raw: string, messages: Array<Message>) {
        this._ordinal = ordinal
        this._sha256 = sha256
        this._raw = raw
        this._messages = messages
    }

    public get ordinal(): number {
        return this._ordinal;
    }
    public get sha256(): string {
        return this._sha256;
    }
    public get raw(): string {
        return this._raw;
    }
    public get messages(): Array<Message> {
        return this._messages;
    }

    public toJSON(): Record<string, unknown> {
        return {
            ordinal: this._ordinal,
            sha256: this._sha256,
            raw: this._raw,
            messages: this._messages
        };
    }

    public with(overrides: {ordinal?: number; sha256?: string; raw?: string; messages?: Array<Message>}): UploadPart {
        return new UploadPart(
            'ordinal' in overrides ? overrides.ordinal! : this._ordinal,
            'sha256' in overrides ? overrides.sha256! : this._sha256,
            'raw' in overrides ? overrides.raw! : this._raw,
            'messages' in overrides ? overrides.messages! : this._messages
        );
    }

    public static fromPlain(obj: {ordinal: number; sha256: string; raw: string; messages: Array<Message>}): UploadPart {
        return new UploadPart(
            obj.ordinal,
            obj.sha256,
            obj.raw,
            obj.messages
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadPart.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadPart.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadPart'
    public baboonTypeIdentifier() {
        return UploadPart.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return UploadPart.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return UploadPart.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return UploadPart.BaboonMinReaderVersions
    }
    public static jsonCodec(): UploadPart_JsonCodec {
        return UploadPart_JsonCodec.instance
    }
    public static binCodec(): UploadPart_UEBACodec {
        return UploadPart_UEBACodec.instance
    }
}

export class UploadPart_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UploadPart): unknown {
        if (this !== UploadPart_JsonCodec.lazyInstance.value) {
          return UploadPart_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "ordinal": value.ordinal,
            "sha256": value.sha256,
            "raw": value.raw,
            "messages": Array.from(value.messages).map(item => Message_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UploadPart {
        if (this !== UploadPart_JsonCodec .lazyInstance.value) {
            return UploadPart_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new UploadPart (
            BaboonJsonDecode.i32(obj["ordinal"]),
            obj["sha256"] as string,
            obj["raw"] as string,
            (obj["messages"] as unknown[]).map(item => Message_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadPart_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadPart_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadPart'
    public baboonTypeIdentifier() {
        return UploadPart_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadPart_JsonCodec())
    public static get instance(): UploadPart_JsonCodec {
        return UploadPart_JsonCodec.lazyInstance.value
    }
}

export class UploadPart_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UploadPart, writer: BaboonBinWriter): void {
        if (this !== UploadPart_UEBACodec.lazyInstance.value) {
            UploadPart_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.ordinal);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.sha256);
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
                BinTools.writeString(buffer, value.raw);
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
                BinTools.writeI32(buffer, Array.from(value.messages).length);
            for (const item of value.messages) {
                Message_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, value.ordinal);
            BinTools.writeString(writer, value.sha256);
            BinTools.writeString(writer, value.raw);
            BinTools.writeI32(writer, Array.from(value.messages).length);
            for (const item of value.messages) {
                Message_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UploadPart {
        if (this !== UploadPart_UEBACodec .lazyInstance.value) {
            return UploadPart_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const ordinal = BinTools.readI32(reader);
        const sha256 = BinTools.readString(reader);
        const raw = BinTools.readString(reader);
        const messages = Array.from({ length: BinTools.readCount(reader) }, () => Message_UEBACodec.instance.decode(ctx, reader));
        return new UploadPart(
            ordinal,
            sha256,
            raw,
            messages,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadPart_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadPart_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadPart'
    public baboonTypeIdentifier() {
        return UploadPart_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadPart_UEBACodec())
    public static get instance(): UploadPart_UEBACodec {
        return UploadPart_UEBACodec.lazyInstance.value
    }
}