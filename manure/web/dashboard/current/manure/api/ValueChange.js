import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ValueEntry_JsonCodec, ValueEntry_UEBACodec } from './ValueEntry.js';
export class ValueChange {
    _set;
    _remove;
    constructor(set, remove) {
        this._set = set;
        this._remove = remove;
    }
    get set() {
        return this._set;
    }
    get remove() {
        return this._remove;
    }
    toJSON() {
        return {
            set: this._set,
            remove: this._remove
        };
    }
    with(overrides) {
        return new ValueChange('set' in overrides ? overrides.set : this._set, 'remove' in overrides ? overrides.remove : this._remove);
    }
    static fromPlain(obj) {
        return new ValueChange(obj.set, obj.remove);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueChange.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueChange.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueChange';
    baboonTypeIdentifier() {
        return ValueChange.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ValueChange.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ValueChange.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ValueChange.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ValueChange_JsonCodec.instance;
    }
    static binCodec() {
        return ValueChange_UEBACodec.instance;
    }
}
export class ValueChange_JsonCodec {
    encode(ctx, value) {
        if (this !== ValueChange_JsonCodec.lazyInstance.value) {
            return ValueChange_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "set": Array.from(value.set).map(item => ValueEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "remove": Array.from(value.remove),
        };
    }
    decode(ctx, json) {
        if (this !== ValueChange_JsonCodec.lazyInstance.value) {
            return ValueChange_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ValueChange(obj["set"].map(item => ValueEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), obj["remove"].map(item => item));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueChange_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueChange_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueChange';
    baboonTypeIdentifier() {
        return ValueChange_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ValueChange_JsonCodec());
    static get instance() {
        return ValueChange_JsonCodec.lazyInstance.value;
    }
}
export class ValueChange_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ValueChange_UEBACodec.lazyInstance.value) {
            ValueChange_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.set).length);
                for (const item of value.set) {
                    ValueEntry_UEBACodec.instance.encode(ctx, item, buffer);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.remove).length);
                for (const item of value.remove) {
                    BinTools.writeString(buffer, item);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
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
    decode(ctx, reader) {
        if (this !== ValueChange_UEBACodec.lazyInstance.value) {
            return ValueChange_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const set = Array.from({ length: BinTools.readCount(reader) }, () => ValueEntry_UEBACodec.instance.decode(ctx, reader));
        const remove = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new ValueChange(set, remove);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueChange_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueChange_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueChange';
    baboonTypeIdentifier() {
        return ValueChange_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ValueChange_UEBACodec());
    static get instance() {
        return ValueChange_UEBACodec.lazyInstance.value;
    }
}
