import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ValueEntry, ValueEntry_JsonCodec, ValueEntry_UEBACodec} from './ValueEntry.js'

export class ValueChange implements BaboonGeneratedLatest {
    private readonly _set: Array<ValueEntry>;
    private readonly _remove: Array<string>;

    constructor(set: Array<ValueEntry>, remove: Array<string>) {
        this._set = set
        this._remove = remove
    }

    public get set(): Array<ValueEntry> {
        return this._set;
    }
    public get remove(): Array<string> {
        return this._remove;
    }

    public toJSON(): Record<string, unknown> {
        return {
            set: this._set,
            remove: this._remove
        };
    }

    public with(overrides: {set?: Array<ValueEntry>; remove?: Array<string>}): ValueChange {
        return new ValueChange(
            'set' in overrides ? overrides.set! : this._set,
            'remove' in overrides ? overrides.remove! : this._remove
        );
    }

    public static fromPlain(obj: {set: Array<ValueEntry>; remove: Array<string>}): ValueChange {
        return new ValueChange(
            obj.set,
            obj.remove
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueChange.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueChange.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueChange'
    public baboonTypeIdentifier() {
        return ValueChange.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ValueChange.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ValueChange.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ValueChange.BaboonMinReaderVersions
    }
    public static jsonCodec(): ValueChange_JsonCodec {
        return ValueChange_JsonCodec.instance
    }
    public static binCodec(): ValueChange_UEBACodec {
        return ValueChange_UEBACodec.instance
    }
}

export class ValueChange_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ValueChange): unknown {
        if (this !== ValueChange_JsonCodec.lazyInstance.value) {
          return ValueChange_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "set": Array.from(value.set).map(item => ValueEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "remove": Array.from(value.remove),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ValueChange {
        if (this !== ValueChange_JsonCodec .lazyInstance.value) {
            return ValueChange_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ValueChange (
            (obj["set"] as unknown[]).map(item => ValueEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["remove"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueChange_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueChange_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueChange'
    public baboonTypeIdentifier() {
        return ValueChange_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ValueChange_JsonCodec())
    public static get instance(): ValueChange_JsonCodec {
        return ValueChange_JsonCodec.lazyInstance.value
    }
}

export class ValueChange_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ValueChange, writer: BaboonBinWriter): void {
        if (this !== ValueChange_UEBACodec.lazyInstance.value) {
            ValueChange_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.set).length);
            for (const item of value.set) {
                ValueEntry_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                BinTools.writeI32(buffer, Array.from(value.remove).length);
            for (const item of value.remove) {
                BinTools.writeString(buffer, item);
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
            BinTools.writeI32(writer, Array.from(value.set).length);
            for (const item of value.set) {
                ValueEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.remove).length);
            for (const item of value.remove) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ValueChange {
        if (this !== ValueChange_UEBACodec .lazyInstance.value) {
            return ValueChange_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const set = Array.from({ length: BinTools.readCount(reader) }, () => ValueEntry_UEBACodec.instance.decode(ctx, reader));
        const remove = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new ValueChange(
            set,
            remove,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueChange_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueChange_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueChange'
    public baboonTypeIdentifier() {
        return ValueChange_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ValueChange_UEBACodec())
    public static get instance(): ValueChange_UEBACodec {
        return ValueChange_UEBACodec.lazyInstance.value
    }
}