import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class ValueEntry implements BaboonGeneratedLatest {
    private readonly _key: string;
    private readonly _json: string;

    constructor(key: string, json: string) {
        this._key = key
        this._json = json
    }

    public get key(): string {
        return this._key;
    }
    public get json(): string {
        return this._json;
    }

    public toJSON(): Record<string, unknown> {
        return {
            key: this._key,
            json: this._json
        };
    }

    public with(overrides: {key?: string; json?: string}): ValueEntry {
        return new ValueEntry(
            'key' in overrides ? overrides.key! : this._key,
            'json' in overrides ? overrides.json! : this._json
        );
    }

    public static fromPlain(obj: {key: string; json: string}): ValueEntry {
        return new ValueEntry(
            obj.key,
            obj.json
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueEntry.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueEntry.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueEntry'
    public baboonTypeIdentifier() {
        return ValueEntry.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ValueEntry.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ValueEntry.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ValueEntry.BaboonMinReaderVersions
    }
    public static jsonCodec(): ValueEntry_JsonCodec {
        return ValueEntry_JsonCodec.instance
    }
    public static binCodec(): ValueEntry_UEBACodec {
        return ValueEntry_UEBACodec.instance
    }
}

export class ValueEntry_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ValueEntry): unknown {
        if (this !== ValueEntry_JsonCodec.lazyInstance.value) {
          return ValueEntry_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "key": value.key,
            "json": value.json,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ValueEntry {
        if (this !== ValueEntry_JsonCodec .lazyInstance.value) {
            return ValueEntry_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ValueEntry (
            obj["key"] as string,
            obj["json"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueEntry_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueEntry_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueEntry'
    public baboonTypeIdentifier() {
        return ValueEntry_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ValueEntry_JsonCodec())
    public static get instance(): ValueEntry_JsonCodec {
        return ValueEntry_JsonCodec.lazyInstance.value
    }
}

export class ValueEntry_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ValueEntry, writer: BaboonBinWriter): void {
        if (this !== ValueEntry_UEBACodec.lazyInstance.value) {
            ValueEntry_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.key);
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
                BinTools.writeString(buffer, value.json);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.key);
            BinTools.writeString(writer, value.json);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ValueEntry {
        if (this !== ValueEntry_UEBACodec .lazyInstance.value) {
            return ValueEntry_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const key = BinTools.readString(reader);
        const json = BinTools.readString(reader);
        return new ValueEntry(
            key,
            json,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueEntry_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueEntry_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueEntry'
    public baboonTypeIdentifier() {
        return ValueEntry_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ValueEntry_UEBACodec())
    public static get instance(): ValueEntry_UEBACodec {
        return ValueEntry_UEBACodec.lazyInstance.value
    }
}