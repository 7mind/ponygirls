import { BaboonBinWriter, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export class VersionInfo {
    _current;
    _supported;
    constructor(current, supported) {
        this._current = current;
        this._supported = supported;
    }
    get current() {
        return this._current;
    }
    get supported() {
        return this._supported;
    }
    toJSON() {
        return {
            current: this._current,
            supported: this._supported
        };
    }
    with(overrides) {
        return new VersionInfo('current' in overrides ? overrides.current : this._current, 'supported' in overrides ? overrides.supported : this._supported);
    }
    static fromPlain(obj) {
        return new VersionInfo(obj.current, obj.supported);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return VersionInfo.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return VersionInfo.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#VersionInfo';
    baboonTypeIdentifier() {
        return VersionInfo.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return VersionInfo.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return VersionInfo.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return VersionInfo.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return VersionInfo_JsonCodec.instance;
    }
    static binCodec() {
        return VersionInfo_UEBACodec.instance;
    }
}
export class VersionInfo_JsonCodec {
    encode(ctx, value) {
        if (this !== VersionInfo_JsonCodec.lazyInstance.value) {
            return VersionInfo_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "current": value.current,
            "supported": Array.from(value.supported),
        };
    }
    decode(ctx, json) {
        if (this !== VersionInfo_JsonCodec.lazyInstance.value) {
            return VersionInfo_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new VersionInfo(obj["current"], obj["supported"].map(item => item));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return VersionInfo_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return VersionInfo_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#VersionInfo';
    baboonTypeIdentifier() {
        return VersionInfo_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new VersionInfo_JsonCodec());
    static get instance() {
        return VersionInfo_JsonCodec.lazyInstance.value;
    }
}
export class VersionInfo_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== VersionInfo_UEBACodec.lazyInstance.value) {
            VersionInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeString(buffer, value.current);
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
                BinTools.writeI32(buffer, Array.from(value.supported).length);
                for (const item of value.supported) {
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
            BinTools.writeString(writer, value.current);
            BinTools.writeI32(writer, Array.from(value.supported).length);
            for (const item of value.supported) {
                BinTools.writeString(writer, item);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== VersionInfo_UEBACodec.lazyInstance.value) {
            return VersionInfo_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const current = BinTools.readString(reader);
        const supported = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new VersionInfo(current, supported);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return VersionInfo_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return VersionInfo_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#VersionInfo';
    baboonTypeIdentifier() {
        return VersionInfo_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new VersionInfo_UEBACodec());
    static get instance() {
        return VersionInfo_UEBACodec.lazyInstance.value;
    }
}
