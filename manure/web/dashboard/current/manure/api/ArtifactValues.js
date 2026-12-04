import { BaboonCodecContext, BaboonInt64, Lazy } from '../../BaboonSharedRuntime.js';
import { ValueEntry_JsonCodec } from './ValueEntry.js';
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
        return new ArtifactValues(obj["artifactId"], obj["editable"], BaboonInt64.read(obj["revision"], "i64/u64"), obj["updatedAt"] === undefined || obj["updatedAt"] === null ? undefined : obj["updatedAt"] === undefined || obj["updatedAt"] === null ? undefined : obj["updatedAt"], obj["entries"].map(item => ValueEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)));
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
