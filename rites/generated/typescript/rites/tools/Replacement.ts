import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Replacement implements BaboonGeneratedLatest {
    private readonly _oldText: string;
    private readonly _newText: string;

    constructor(oldText: string, newText: string) {
        this._oldText = oldText
        this._newText = newText
    }

    public get oldText(): string {
        return this._oldText;
    }
    public get newText(): string {
        return this._newText;
    }

    public toJSON(): Record<string, unknown> {
        return {
            oldText: this._oldText,
            newText: this._newText
        };
    }

    public with(overrides: {oldText?: string; newText?: string}): Replacement {
        return new Replacement(
            'oldText' in overrides ? overrides.oldText! : this._oldText,
            'newText' in overrides ? overrides.newText! : this._newText
        );
    }

    public static fromPlain(obj: {oldText: string; newText: string}): Replacement {
        return new Replacement(
            obj.oldText,
            obj.newText
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Replacement.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return Replacement.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#Replacement'
    public baboonTypeIdentifier() {
        return Replacement.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Replacement.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Replacement.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Replacement.BaboonMinReaderVersions
    }
    public static jsonCodec(): Replacement_JsonCodec {
        return Replacement_JsonCodec.instance
    }
    public static binCodec(): Replacement_UEBACodec {
        return Replacement_UEBACodec.instance
    }
}

export class Replacement_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Replacement): unknown {
        if (this !== Replacement_JsonCodec.lazyInstance.value) {
          return Replacement_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "oldText": value.oldText,
            "newText": value.newText,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Replacement {
        if (this !== Replacement_JsonCodec .lazyInstance.value) {
            return Replacement_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Replacement (
            obj["oldText"] as string,
            obj["newText"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Replacement_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return Replacement_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#Replacement'
    public baboonTypeIdentifier() {
        return Replacement_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Replacement_JsonCodec())
    public static get instance(): Replacement_JsonCodec {
        return Replacement_JsonCodec.lazyInstance.value
    }
}

export class Replacement_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Replacement, writer: BaboonBinWriter): void {
        if (this !== Replacement_UEBACodec.lazyInstance.value) {
            Replacement_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.oldText);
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
                BinTools.writeString(buffer, value.newText);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.oldText);
            BinTools.writeString(writer, value.newText);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Replacement {
        if (this !== Replacement_UEBACodec .lazyInstance.value) {
            return Replacement_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const oldText = BinTools.readString(reader);
        const newText = BinTools.readString(reader);
        return new Replacement(
            oldText,
            newText,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Replacement_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return Replacement_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#Replacement'
    public baboonTypeIdentifier() {
        return Replacement_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Replacement_UEBACodec())
    public static get instance(): Replacement_UEBACodec {
        return Replacement_UEBACodec.lazyInstance.value
    }
}