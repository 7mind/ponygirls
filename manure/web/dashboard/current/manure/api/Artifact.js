import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ArtifactKind_JsonCodec, ArtifactKind_UEBACodec } from './ArtifactKind.js';
import { ArtifactState_JsonCodec, ArtifactState_UEBACodec } from './ArtifactState.js';
import { Visibility_JsonCodec, Visibility_UEBACodec } from './Visibility.js';
export class Artifact {
    _artifactId;
    _name;
    _kind;
    _visibility;
    _state;
    _createdByUser;
    _createdAt;
    _expiresAt;
    _totalBytes;
    _fileCount;
    _contentUrl;
    _tags;
    _hostname;
    _projectPath;
    constructor(artifactId, name, kind, visibility, state, createdByUser, createdAt, expiresAt, totalBytes, fileCount, contentUrl, tags, hostname, projectPath) {
        this._artifactId = artifactId;
        this._name = name;
        this._kind = kind;
        this._visibility = visibility;
        this._state = state;
        this._createdByUser = createdByUser;
        this._createdAt = createdAt;
        this._expiresAt = expiresAt;
        this._totalBytes = totalBytes;
        this._fileCount = fileCount;
        this._contentUrl = contentUrl;
        this._tags = tags;
        this._hostname = hostname;
        this._projectPath = projectPath;
    }
    get artifactId() {
        return this._artifactId;
    }
    get name() {
        return this._name;
    }
    get kind() {
        return this._kind;
    }
    get visibility() {
        return this._visibility;
    }
    get state() {
        return this._state;
    }
    get createdByUser() {
        return this._createdByUser;
    }
    get createdAt() {
        return this._createdAt;
    }
    get expiresAt() {
        return this._expiresAt;
    }
    get totalBytes() {
        return this._totalBytes;
    }
    get fileCount() {
        return this._fileCount;
    }
    get contentUrl() {
        return this._contentUrl;
    }
    get tags() {
        return this._tags;
    }
    get hostname() {
        return this._hostname;
    }
    get projectPath() {
        return this._projectPath;
    }
    toJSON() {
        return {
            artifactId: this._artifactId,
            name: this._name,
            kind: this._kind,
            visibility: this._visibility,
            state: this._state,
            createdByUser: this._createdByUser,
            createdAt: this._createdAt,
            expiresAt: this._expiresAt !== undefined ? this._expiresAt : undefined,
            totalBytes: this._totalBytes,
            fileCount: this._fileCount,
            contentUrl: this._contentUrl,
            tags: this._tags,
            hostname: this._hostname !== undefined ? this._hostname : undefined,
            projectPath: this._projectPath !== undefined ? this._projectPath : undefined
        };
    }
    with(overrides) {
        return new Artifact('artifactId' in overrides ? overrides.artifactId : this._artifactId, 'name' in overrides ? overrides.name : this._name, 'kind' in overrides ? overrides.kind : this._kind, 'visibility' in overrides ? overrides.visibility : this._visibility, 'state' in overrides ? overrides.state : this._state, 'createdByUser' in overrides ? overrides.createdByUser : this._createdByUser, 'createdAt' in overrides ? overrides.createdAt : this._createdAt, 'expiresAt' in overrides ? overrides.expiresAt : this._expiresAt, 'totalBytes' in overrides ? overrides.totalBytes : this._totalBytes, 'fileCount' in overrides ? overrides.fileCount : this._fileCount, 'contentUrl' in overrides ? overrides.contentUrl : this._contentUrl, 'tags' in overrides ? overrides.tags : this._tags, 'hostname' in overrides ? overrides.hostname : this._hostname, 'projectPath' in overrides ? overrides.projectPath : this._projectPath);
    }
    static fromPlain(obj) {
        return new Artifact(obj.artifactId, obj.name, obj.kind, obj.visibility, obj.state, obj.createdByUser, obj.createdAt, obj.expiresAt, obj.totalBytes, obj.fileCount, obj.contentUrl, obj.tags, obj.hostname, obj.projectPath);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Artifact.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Artifact.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Artifact';
    baboonTypeIdentifier() {
        return Artifact.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Artifact.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Artifact.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Artifact.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return Artifact_JsonCodec.instance;
    }
    static binCodec() {
        return Artifact_UEBACodec.instance;
    }
}
export class Artifact_JsonCodec {
    encode(ctx, value) {
        if (this !== Artifact_JsonCodec.lazyInstance.value) {
            return Artifact_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "artifactId": value.artifactId,
            "name": value.name,
            "kind": ArtifactKind_JsonCodec.instance.encode(BaboonCodecContext.Default, value.kind),
            "visibility": Visibility_JsonCodec.instance.encode(BaboonCodecContext.Default, value.visibility),
            "state": ArtifactState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "createdByUser": value.createdByUser,
            "createdAt": value.createdAt,
            "expiresAt": value.expiresAt === undefined ? null : value.expiresAt,
            "totalBytes": value.totalBytes.toString(),
            "fileCount": value.fileCount,
            "contentUrl": value.contentUrl,
            "tags": Array.from(value.tags),
            "hostname": value.hostname === undefined ? null : value.hostname,
            "projectPath": value.projectPath === undefined ? null : value.projectPath,
        };
    }
    decode(ctx, json) {
        if (this !== Artifact_JsonCodec.lazyInstance.value) {
            return Artifact_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Artifact(obj["artifactId"], obj["name"], ArtifactKind_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["kind"]), Visibility_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["visibility"]), ArtifactState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]), obj["createdByUser"], obj["createdAt"], obj["expiresAt"] === undefined || obj["expiresAt"] === null ? undefined : obj["expiresAt"] === undefined || obj["expiresAt"] === null ? undefined : obj["expiresAt"], BaboonJsonDecode.i64(obj["totalBytes"]), BaboonJsonDecode.i32(obj["fileCount"]), obj["contentUrl"], obj["tags"].map(item => item), obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"] === undefined || obj["hostname"] === null ? undefined : obj["hostname"], obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"] === undefined || obj["projectPath"] === null ? undefined : obj["projectPath"]);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Artifact_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Artifact_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Artifact';
    baboonTypeIdentifier() {
        return Artifact_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Artifact_JsonCodec());
    static get instance() {
        return Artifact_JsonCodec.lazyInstance.value;
    }
}
export class Artifact_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Artifact_UEBACodec.lazyInstance.value) {
            Artifact_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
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
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                Visibility_UEBACodec.instance.encode(ctx, value.visibility, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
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
                BinTools.writeString(buffer, value.createdByUser);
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
                BinTools.writeString(buffer, value.createdAt);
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
                if (value.expiresAt === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.expiresAt);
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
                BinTools.writeI64(buffer, value.totalBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                BinTools.writeI32(buffer, value.fileCount);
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
                BinTools.writeString(buffer, value.contentUrl);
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
                BinTools.writeI32(buffer, Array.from(value.tags).length);
                for (const item of value.tags) {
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
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.hostname === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.hostname);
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
                if (value.projectPath === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeString(buffer, value.projectPath);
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
            BinTools.writeString(writer, value.name);
            ArtifactKind_UEBACodec.instance.encode(ctx, value.kind, writer);
            Visibility_UEBACodec.instance.encode(ctx, value.visibility, writer);
            ArtifactState_UEBACodec.instance.encode(ctx, value.state, writer);
            BinTools.writeString(writer, value.createdByUser);
            BinTools.writeString(writer, value.createdAt);
            if (value.expiresAt === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.expiresAt);
            }
            BinTools.writeI64(writer, value.totalBytes);
            BinTools.writeI32(writer, value.fileCount);
            BinTools.writeString(writer, value.contentUrl);
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            if (value.hostname === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.hostname);
            }
            if (value.projectPath === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.projectPath);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== Artifact_UEBACodec.lazyInstance.value) {
            return Artifact_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 9);
        if (ctx.useIndices && indexCount !== 9)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const artifactId = BinTools.readString(reader);
        const name = BinTools.readString(reader);
        const kind = ArtifactKind_UEBACodec.instance.decode(ctx, reader);
        const visibility = Visibility_UEBACodec.instance.decode(ctx, reader);
        const state = ArtifactState_UEBACodec.instance.decode(ctx, reader);
        const createdByUser = BinTools.readString(reader);
        const createdAt = BinTools.readString(reader);
        const expiresAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const totalBytes = BinTools.readI64(reader);
        const fileCount = BinTools.readI32(reader);
        const contentUrl = BinTools.readString(reader);
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const hostname = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const projectPath = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new Artifact(artifactId, name, kind, visibility, state, createdByUser, createdAt, expiresAt, totalBytes, fileCount, contentUrl, tags, hostname, projectPath);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Artifact_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Artifact_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Artifact';
    baboonTypeIdentifier() {
        return Artifact_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Artifact_UEBACodec());
    static get instance() {
        return Artifact_UEBACodec.lazyInstance.value;
    }
}
