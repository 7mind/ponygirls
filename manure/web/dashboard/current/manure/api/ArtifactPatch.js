import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ExpiryChange_JsonCodec, ExpiryChange_UEBACodec } from './ExpiryChange.js';
import { Visibility_JsonCodec, Visibility_UEBACodec } from './Visibility.js';
export class ArtifactPatch {
    _name;
    _visibility;
    _expiry;
    constructor(name, visibility, expiry) {
        this._name = name;
        this._visibility = visibility;
        this._expiry = expiry;
    }
    get name() {
        return this._name;
    }
    get visibility() {
        return this._visibility;
    }
    get expiry() {
        return this._expiry;
    }
    toJSON() {
        return {
            name: this._name !== undefined ? this._name : undefined,
            visibility: this._visibility !== undefined ? this._visibility : undefined,
            expiry: this._expiry
        };
    }
    with(overrides) {
        return new ArtifactPatch('name' in overrides ? overrides.name : this._name, 'visibility' in overrides ? overrides.visibility : this._visibility, 'expiry' in overrides ? overrides.expiry : this._expiry);
    }
    static fromPlain(obj) {
        return new ArtifactPatch(obj.name, obj.visibility, obj.expiry);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactPatch.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactPatch.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactPatch';
    baboonTypeIdentifier() {
        return ArtifactPatch.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ArtifactPatch.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ArtifactPatch.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ArtifactPatch.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ArtifactPatch_JsonCodec.instance;
    }
    static binCodec() {
        return ArtifactPatch_UEBACodec.instance;
    }
}
export class ArtifactPatch_JsonCodec {
    encode(ctx, value) {
        if (this !== ArtifactPatch_JsonCodec.lazyInstance.value) {
            return ArtifactPatch_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "name": value.name === undefined ? null : value.name,
            "visibility": value.visibility === undefined ? null : Visibility_JsonCodec.instance.encode(BaboonCodecContext.Default, value.visibility),
            "expiry": ExpiryChange_JsonCodec.instance.encode(BaboonCodecContext.Default, value.expiry),
        };
    }
    decode(ctx, json) {
        if (this !== ArtifactPatch_JsonCodec.lazyInstance.value) {
            return ArtifactPatch_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ArtifactPatch(obj["name"] === undefined || obj["name"] === null ? undefined : obj["name"] === undefined || obj["name"] === null ? undefined : obj["name"], obj["visibility"] === undefined || obj["visibility"] === null ? undefined : obj["visibility"] === undefined || obj["visibility"] === null ? undefined : Visibility_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["visibility"]), ExpiryChange_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["expiry"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactPatch_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactPatch_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactPatch';
    baboonTypeIdentifier() {
        return ArtifactPatch_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactPatch_JsonCodec());
    static get instance() {
        return ArtifactPatch_JsonCodec.lazyInstance.value;
    }
}
export class ArtifactPatch_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ArtifactPatch_UEBACodec.lazyInstance.value) {
            ArtifactPatch_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                if (value.name === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.name);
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
                if (value.visibility === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    Visibility_UEBACodec.instance.encode(ctx, value.visibility, buffer);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                ExpiryChange_UEBACodec.instance.encode(ctx, value.expiry, buffer);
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
            if (value.name === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.name);
            }
            if (value.visibility === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                Visibility_UEBACodec.instance.encode(ctx, value.visibility, writer);
            }
            ExpiryChange_UEBACodec.instance.encode(ctx, value.expiry, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== ArtifactPatch_UEBACodec.lazyInstance.value) {
            return ArtifactPatch_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const name = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const visibility = (!BinTools.readBool(reader) ? undefined : Visibility_UEBACodec.instance.decode(ctx, reader));
        const expiry = ExpiryChange_UEBACodec.instance.decode(ctx, reader);
        return new ArtifactPatch(name, visibility, expiry);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactPatch_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactPatch_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactPatch';
    baboonTypeIdentifier() {
        return ArtifactPatch_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactPatch_UEBACodec());
    static get instance() {
        return ArtifactPatch_UEBACodec.lazyInstance.value;
    }
}
