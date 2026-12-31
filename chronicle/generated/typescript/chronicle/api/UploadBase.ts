import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class UploadBase implements BaboonGeneratedLatest {
    private readonly _digest: string;
    private readonly _rawBytes: bigint;
    private readonly _messageCount: number;
    private readonly _messageChain: string;

    constructor(digest: string, rawBytes: bigint, messageCount: number, messageChain: string) {
        this._digest = digest
        this._rawBytes = rawBytes
        this._messageCount = messageCount
        this._messageChain = messageChain
    }

    public get digest(): string {
        return this._digest;
    }
    public get rawBytes(): bigint {
        return this._rawBytes;
    }
    public get messageCount(): number {
        return this._messageCount;
    }
    public get messageChain(): string {
        return this._messageChain;
    }

    public toJSON(): Record<string, unknown> {
        return {
            digest: this._digest,
            rawBytes: this._rawBytes,
            messageCount: this._messageCount,
            messageChain: this._messageChain
        };
    }

    public with(overrides: {digest?: string; rawBytes?: bigint; messageCount?: number; messageChain?: string}): UploadBase {
        return new UploadBase(
            'digest' in overrides ? overrides.digest! : this._digest,
            'rawBytes' in overrides ? overrides.rawBytes! : this._rawBytes,
            'messageCount' in overrides ? overrides.messageCount! : this._messageCount,
            'messageChain' in overrides ? overrides.messageChain! : this._messageChain
        );
    }

    public static fromPlain(obj: {digest: string; rawBytes: bigint; messageCount: number; messageChain: string}): UploadBase {
        return new UploadBase(
            obj.digest,
            obj.rawBytes,
            obj.messageCount,
            obj.messageChain
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadBase.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadBase.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadBase'
    public baboonTypeIdentifier() {
        return UploadBase.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return UploadBase.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return UploadBase.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return UploadBase.BaboonMinReaderVersions
    }
    public static jsonCodec(): UploadBase_JsonCodec {
        return UploadBase_JsonCodec.instance
    }
    public static binCodec(): UploadBase_UEBACodec {
        return UploadBase_UEBACodec.instance
    }
}

export class UploadBase_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UploadBase): unknown {
        if (this !== UploadBase_JsonCodec.lazyInstance.value) {
          return UploadBase_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "digest": value.digest,
            "rawBytes": value.rawBytes.toString(),
            "messageCount": value.messageCount,
            "messageChain": value.messageChain,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UploadBase {
        if (this !== UploadBase_JsonCodec .lazyInstance.value) {
            return UploadBase_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new UploadBase (
            obj["digest"] as string,
            BaboonJsonDecode.i64(obj["rawBytes"]),
            BaboonJsonDecode.i32(obj["messageCount"]),
            obj["messageChain"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadBase_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadBase_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadBase'
    public baboonTypeIdentifier() {
        return UploadBase_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadBase_JsonCodec())
    public static get instance(): UploadBase_JsonCodec {
        return UploadBase_JsonCodec.lazyInstance.value
    }
}

export class UploadBase_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UploadBase, writer: BaboonBinWriter): void {
        if (this !== UploadBase_UEBACodec.lazyInstance.value) {
            UploadBase_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.digest);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.rawBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.messageCount);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.messageChain);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.digest);
            BinTools.writeI64(writer, value.rawBytes);
            BinTools.writeI32(writer, value.messageCount);
            BinTools.writeString(writer, value.messageChain);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UploadBase {
        if (this !== UploadBase_UEBACodec .lazyInstance.value) {
            return UploadBase_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const digest = BinTools.readString(reader);
        const rawBytes = BinTools.readI64(reader);
        const messageCount = BinTools.readI32(reader);
        const messageChain = BinTools.readString(reader);
        return new UploadBase(
            digest,
            rawBytes,
            messageCount,
            messageChain,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadBase_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadBase_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadBase'
    public baboonTypeIdentifier() {
        return UploadBase_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadBase_UEBACodec())
    public static get instance(): UploadBase_UEBACodec {
        return UploadBase_UEBACodec.lazyInstance.value
    }
}