import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ArtifactState_JsonCodec, ArtifactState_UEBACodec } from './ArtifactState.js';
import { FileProgress_JsonCodec, FileProgress_UEBACodec } from './FileProgress.js';
export class UploadStatus {
    _artifactId;
    _state;
    _chunkBytes;
    _files;
    constructor(artifactId, state, chunkBytes, files) {
        this._artifactId = artifactId;
        this._state = state;
        this._chunkBytes = chunkBytes;
        this._files = files;
    }
    get artifactId() {
        return this._artifactId;
    }
    get state() {
        return this._state;
    }
    get chunkBytes() {
        return this._chunkBytes;
    }
    get files() {
        return this._files;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            state: this._state,
            chunkBytes: this._chunkBytes,
            files: this._files
        };
    }
    with(overrides) {
        return new UploadStatus('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'state' in overrides ? overrides.state : this._state, 'chunkBytes' in overrides ? overrides.chunkBytes : this._chunkBytes, 'files' in overrides ? overrides.files : this._files);
    }
    static fromPlain(obj) {
        return new UploadStatus(obj.artifactId, obj.state, obj.chunkBytes, obj.files);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return UploadStatus.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return UploadStatus.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#UploadStatus';
    baboonTypeIdentifier() {
        return UploadStatus.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return UploadStatus.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return UploadStatus.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return UploadStatus.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return UploadStatus_JsonCodec.instance;
    }
    static binCodec() {
        return UploadStatus_UEBACodec.instance;
    }
}
export class UploadStatus_JsonCodec {
    encode(ctx, value) {
        if (this !== UploadStatus_JsonCodec.lazyInstance.value) {
            return UploadStatus_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "state": ArtifactState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "chunkBytes": value.chunkBytes,
            "files": Array.from(value.files).map(item => FileProgress_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        };
    }
    decode(ctx, json) {
        if (this !== UploadStatus_JsonCodec.lazyInstance.value) {
            return UploadStatus_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new UploadStatus(obj["artifactId"], ArtifactState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]), BaboonJsonDecode.i32(obj["chunkBytes"]), obj["files"].map(item => FileProgress_JsonCodec.instance.decode(BaboonCodecContext.Default, item)));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return UploadStatus_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return UploadStatus_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#UploadStatus';
    baboonTypeIdentifier() {
        return UploadStatus_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new UploadStatus_JsonCodec());
    static get instance() {
        return UploadStatus_JsonCodec.lazyInstance.value;
    }
}
export class UploadStatus_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== UploadStatus_UEBACodec.lazyInstance.value) {
            UploadStatus_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeI32(buffer, value.chunkBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.files).length);
                for (const item of value.files) {
                    FileProgress_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, value.chunkBytes);
            BinTools.writeI32(writer, Array.from(value.files).length);
            for (const item of value.files) {
                FileProgress_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== UploadStatus_UEBACodec.lazyInstance.value) {
            return UploadStatus_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const state = ArtifactState_UEBACodec.instance.decode(ctx, reader);
        const chunkBytes = BinTools.readI32(reader);
        const files = Array.from({ length: BinTools.readCount(reader) }, () => FileProgress_UEBACodec.instance.decode(ctx, reader));
        return new UploadStatus(artifactId, state, chunkBytes, files);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return UploadStatus_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return UploadStatus_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#UploadStatus';
    baboonTypeIdentifier() {
        return UploadStatus_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new UploadStatus_UEBACodec());
    static get instance() {
        return UploadStatus_UEBACodec.lazyInstance.value;
    }
}
