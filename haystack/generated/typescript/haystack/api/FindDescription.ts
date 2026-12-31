import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class FindDescription implements BaboonGeneratedLatest {
    private readonly _text: string;
    private readonly _cut: boolean;

    constructor(text: string, cut: boolean) {
        this._text = text
        this._cut = cut
    }

    public get text(): string {
        return this._text;
    }
    public get cut(): boolean {
        return this._cut;
    }

    public toJSON(): Record<string, unknown> {
        return {
            text: this._text,
            cut: this._cut
        };
    }

    public with(overrides: {text?: string; cut?: boolean}): FindDescription {
        return new FindDescription(
            'text' in overrides ? overrides.text! : this._text,
            'cut' in overrides ? overrides.cut! : this._cut
        );
    }

    public static fromPlain(obj: {text: string; cut: boolean}): FindDescription {
        return new FindDescription(
            obj.text,
            obj.cut
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindDescription.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindDescription.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindDescription'
    public baboonTypeIdentifier() {
        return FindDescription.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return FindDescription.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return FindDescription.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return FindDescription.BaboonMinReaderVersions
    }
    public static jsonCodec(): FindDescription_JsonCodec {
        return FindDescription_JsonCodec.instance
    }
    public static binCodec(): FindDescription_UEBACodec {
        return FindDescription_UEBACodec.instance
    }
}

export class FindDescription_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindDescription): unknown {
        if (this !== FindDescription_JsonCodec.lazyInstance.value) {
          return FindDescription_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "text": value.text,
            "cut": value.cut,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindDescription {
        if (this !== FindDescription_JsonCodec .lazyInstance.value) {
            return FindDescription_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindDescription (
            obj["text"] as string,
            obj["cut"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindDescription_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindDescription_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindDescription'
    public baboonTypeIdentifier() {
        return FindDescription_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindDescription_JsonCodec())
    public static get instance(): FindDescription_JsonCodec {
        return FindDescription_JsonCodec.lazyInstance.value
    }
}

export class FindDescription_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: FindDescription, writer: BaboonBinWriter): void {
        if (this !== FindDescription_UEBACodec.lazyInstance.value) {
            FindDescription_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.cut);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.text);
            BinTools.writeBool(writer, value.cut);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): FindDescription {
        if (this !== FindDescription_UEBACodec .lazyInstance.value) {
            return FindDescription_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const text = BinTools.readString(reader);
        const cut = BinTools.readBool(reader);
        return new FindDescription(
            text,
            cut,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindDescription_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindDescription_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindDescription'
    public baboonTypeIdentifier() {
        return FindDescription_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindDescription_UEBACodec())
    public static get instance(): FindDescription_UEBACodec {
        return FindDescription_UEBACodec.lazyInstance.value
    }
}