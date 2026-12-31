import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ArtifactState_JsonCodec, ArtifactState_UEBACodec } from './ArtifactState.js';
import { ManifestEntry_JsonCodec, ManifestEntry_UEBACodec } from './ManifestEntry.js';
export class Manifest {
    _artifactId;
    _state;
    _files;
    constructor(artifactId, state, files) {
        this._artifactId = artifactId;
        this._state = state;
        this._files = files;
    }
    get artifactId() {
        return this._artifactId;
    }
    get state() {
        return this._state;
    }
    get files() {
        return this._files;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            state: this._state,
            files: this._files
        };
    }
    with(overrides) {
        return new Manifest('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'state' in overrides ? overrides.state : this._state, 'files' in overrides ? overrides.files : this._files);
    }
    static fromPlain(obj) {
        return new Manifest(obj.artifactId, obj.state, obj.files);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Manifest.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Manifest.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Manifest';
    baboonTypeIdentifier() {
        return Manifest.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Manifest.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Manifest.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Manifest.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return Manifest_JsonCodec.instance;
    }
    static binCodec() {
        return Manifest_UEBACodec.instance;
    }
}
export class Manifest_JsonCodec {
    encode(ctx, value) {
        if (this !== Manifest_JsonCodec.lazyInstance.value) {
            return Manifest_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "state": ArtifactState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "files": Array.from(value.files).map(item => ManifestEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        };
    }
    decode(ctx, json) {
        if (this !== Manifest_JsonCodec.lazyInstance.value) {
            return Manifest_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Manifest(obj["artifactId"], ArtifactState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]), obj["files"].map(item => ManifestEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Manifest_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Manifest_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Manifest';
    baboonTypeIdentifier() {
        return Manifest_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Manifest_JsonCodec());
    static get instance() {
        return Manifest_JsonCodec.lazyInstance.value;
    }
}
export class Manifest_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Manifest_UEBACodec.lazyInstance.value) {
            Manifest_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeString(buffer, value.artifactId);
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
                ArtifactState_UEBACodec.instance.encode(ctx, value.state, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.files).length);
                for (const item of value.files) {
                    ManifestEntry_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeString(writer, value.artifactId);
            ArtifactState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                ManifestEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== Manifest_UEBACodec.lazyInstance.value) {
            return Manifest_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const state = ArtifactState_UEBACodec.instance.decode(ctx, reader);
        const files = Array.from({ length: BinTools.readCount(reader) }, () => ManifestEntry_UEBACodec.instance.decode(ctx, reader));
        return new Manifest(artifactId, state, files);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Manifest_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Manifest_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Manifest';
    baboonTypeIdentifier() {
        return Manifest_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Manifest_UEBACodec());
    static get instance() {
        return Manifest_UEBACodec.lazyInstance.value;
    }
}
