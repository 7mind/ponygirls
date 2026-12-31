import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ToolImage implements BaboonGeneratedLatest {
    private readonly _base64: string;
    private readonly _mimeType: string;

    constructor(base64: string, mimeType: string) {
        this._base64 = base64
        this._mimeType = mimeType
    }

    public get base64(): string {
        return this._base64;
    }
    public get mimeType(): string {
        return this._mimeType;
    }

    public toJSON(): Record<string, unknown> {
        return {
            base64: this._base64,
            mimeType: this._mimeType
        };
    }

    public with(overrides: {base64?: string; mimeType?: string}): ToolImage {
        return new ToolImage(
            'base64' in overrides ? overrides.base64! : this._base64,
            'mimeType' in overrides ? overrides.mimeType! : this._mimeType
        );
    }

    public static fromPlain(obj: {base64: string; mimeType: string}): ToolImage {
        return new ToolImage(
            obj.base64,
            obj.mimeType
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolImage.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolImage.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolImage'
    public baboonTypeIdentifier() {
        return ToolImage.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return ToolImage.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return ToolImage.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return ToolImage.BaboonMinReaderVersions
    }
    public static jsonCodec(): ToolImage_JsonCodec {
        return ToolImage_JsonCodec.instance
    }
    public static binCodec(): ToolImage_UEBACodec {
        return ToolImage_UEBACodec.instance
    }
}

export class ToolImage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ToolImage): unknown {
        if (this !== ToolImage_JsonCodec.lazyInstance.value) {
          return ToolImage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "base64": value.base64,
            "mimeType": value.mimeType,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ToolImage {
        if (this !== ToolImage_JsonCodec .lazyInstance.value) {
            return ToolImage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ToolImage (
            obj["base64"] as string,
            obj["mimeType"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolImage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolImage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolImage'
    public baboonTypeIdentifier() {
        return ToolImage_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolImage_JsonCodec())
    public static get instance(): ToolImage_JsonCodec {
        return ToolImage_JsonCodec.lazyInstance.value
    }
}

export class ToolImage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ToolImage, writer: BaboonBinWriter): void {
        if (this !== ToolImage_UEBACodec.lazyInstance.value) {
            ToolImage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.base64);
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
                BinTools.writeString(buffer, value.mimeType);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.base64);
            BinTools.writeString(writer, value.mimeType);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ToolImage {
        if (this !== ToolImage_UEBACodec .lazyInstance.value) {
            return ToolImage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const base64 = BinTools.readString(reader);
        const mimeType = BinTools.readString(reader);
        return new ToolImage(
            base64,
            mimeType,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ToolImage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return ToolImage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#ToolImage'
    public baboonTypeIdentifier() {
        return ToolImage_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ToolImage_UEBACodec())
    public static get instance(): ToolImage_UEBACodec {
        return ToolImage_UEBACodec.lazyInstance.value
    }
}