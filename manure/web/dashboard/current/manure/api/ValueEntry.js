import { BaboonBinWriter, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export class ValueEntry {
    _key;
    _json;
    constructor(key, json) {
        this._key = key;
        this._json = json;
    }
    get key() {
        return this._key;
    }
    get json() {
        return this._json;
    }
    toJSON() {
        return {
            key: this._key,
            json: this._json
        };
    }
    with(overrides) {
        return new ValueEntry('key' in overrides ? overrides.key : this._key, 'json' in overrides ? overrides.json : this._json);
    }
    static fromPlain(obj) {
        return new ValueEntry(obj.key, obj.json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueEntry.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueEntry.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueEntry';
    baboonTypeIdentifier() {
        return ValueEntry.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ValueEntry.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ValueEntry.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ValueEntry.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ValueEntry_JsonCodec.instance;
    }
    static binCodec() {
        return ValueEntry_UEBACodec.instance;
    }
}
export class ValueEntry_JsonCodec {
    encode(ctx, value) {
        if (this !== ValueEntry_JsonCodec.lazyInstance.value) {
            return ValueEntry_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "key": value.key,
            "json": value.json,
        };
    }
    decode(ctx, json) {
        if (this !== ValueEntry_JsonCodec.lazyInstance.value) {
            return ValueEntry_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ValueEntry(obj["key"], obj["json"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueEntry_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueEntry_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueEntry';
    baboonTypeIdentifier() {
        return ValueEntry_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ValueEntry_JsonCodec());
    static get instance() {
        return ValueEntry_JsonCodec.lazyInstance.value;
    }
}
export class ValueEntry_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ValueEntry_UEBACodec.lazyInstance.value) {
            ValueEntry_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeString(buffer, value.key);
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
                BinTools.writeString(buffer, value.json);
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
            BinTools.writeString(writer, value.key);
            BinTools.writeString(writer, value.json);
        }
    }
    decode(ctx, reader) {
        if (this !== ValueEntry_UEBACodec.lazyInstance.value) {
            return ValueEntry_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const key = BinTools.readString(reader);
        const json = BinTools.readString(reader);
        return new ValueEntry(key, json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueEntry_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueEntry_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueEntry';
    baboonTypeIdentifier() {
        return ValueEntry_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ValueEntry_UEBACodec());
    static get instance() {
        return ValueEntry_UEBACodec.lazyInstance.value;
    }
}
