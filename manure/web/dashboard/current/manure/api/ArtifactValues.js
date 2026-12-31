import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ValueEntry_JsonCodec, ValueEntry_UEBACodec } from './ValueEntry.js';
export class ArtifactValues {
    _artifactId;
    _editable;
    _revision;
    _updatedAt;
    _entries;
    constructor(artifactId, editable, revision, updatedAt, entries) {
        this._artifactId = artifactId;
        this._editable = editable;
        this._revision = revision;
        this._updatedAt = updatedAt;
        this._entries = entries;
    }
    get artifactId() {
        return this._artifactId;
    }
    get editable() {
        return this._editable;
    }
    get revision() {
        return this._revision;
    }
    get updatedAt() {
        return this._updatedAt;
    }
    get entries() {
        return this._entries;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            editable: this._editable,
            revision: this._revision,
            updatedAt: this._updatedAt !== undefined ? this._updatedAt : undefined,
            entries: this._entries
        };
    }
    with(overrides) {
        return new ArtifactValues('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'editable' in overrides ? overrides.editable : this._editable, 'revision' in overrides ? overrides.revision : this._revision, 'updatedAt' in overrides ? overrides.updatedAt : this._updatedAt, 'entries' in overrides ? overrides.entries : this._entries);
    }
    static fromPlain(obj) {
        return new ArtifactValues(obj.artifactId, obj.editable, obj.revision, obj.updatedAt, obj.entries);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactValues.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactValues.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactValues';
    baboonTypeIdentifier() {
        return ArtifactValues.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ArtifactValues.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ArtifactValues.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ArtifactValues.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ArtifactValues_JsonCodec.instance;
    }
    static binCodec() {
        return ArtifactValues_UEBACodec.instance;
    }
}
export class ArtifactValues_JsonCodec {
    encode(ctx, value) {
        if (this !== ArtifactValues_JsonCodec.lazyInstance.value) {
            return ArtifactValues_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "editable": value.editable,
            "revision": value.revision.toString(),
            "updatedAt": value.updatedAt === undefined ? null : value.updatedAt,
            "entries": Array.from(value.entries).map(item => ValueEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        };
    }
    decode(ctx, json) {
        if (this !== ArtifactValues_JsonCodec.lazyInstance.value) {
            return ArtifactValues_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ArtifactValues(obj["artifactId"], obj["editable"], BaboonJsonDecode.i64(obj["revision"]), obj["updatedAt"] === undefined || obj["updatedAt"] === null ? undefined : obj["updatedAt"] === undefined || obj["updatedAt"] === null ? undefined : obj["updatedAt"], obj["entries"].map(item => ValueEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactValues_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactValues_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactValues';
    baboonTypeIdentifier() {
        return ArtifactValues_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactValues_JsonCodec());
    static get instance() {
        return ArtifactValues_JsonCodec.lazyInstance.value;
    }
}
export class ArtifactValues_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ArtifactValues_UEBACodec.lazyInstance.value) {
            ArtifactValues_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                BinTools.writeBool(buffer, value.editable);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI64(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.updatedAt === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.updatedAt);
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
                BinTools.writeI32(buffer, Array.from(value.entries).length);
                for (const item of value.entries) {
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
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.artifactId);
            BinTools.writeBool(writer, value.editable);
            BinTools.writeI64(writer, value.revision);
            if (value.updatedAt === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.updatedAt);
            }
            BinTools.writeI32(writer, Array.from(value.entries).length);
            for (const item of value.entries) {
                ValueEntry_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== ArtifactValues_UEBACodec.lazyInstance.value) {
            return ArtifactValues_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const editable = BinTools.readBool(reader);
        const revision = BinTools.readI64(reader);
        const updatedAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const entries = Array.from({ length: BinTools.readCount(reader) }, () => ValueEntry_UEBACodec.instance.decode(ctx, reader));
        return new ArtifactValues(artifactId, editable, revision, updatedAt, entries);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactValues_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactValues_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactValues';
    baboonTypeIdentifier() {
        return ArtifactValues_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactValues_UEBACodec());
    static get instance() {
        return ArtifactValues_UEBACodec.lazyInstance.value;
    }
}
