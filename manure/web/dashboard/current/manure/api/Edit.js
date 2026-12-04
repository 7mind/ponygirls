import { BaboonCodecContext, BaboonInt64, Lazy } from '../../BaboonSharedRuntime.js';
import { ValueChange_JsonCodec } from './ValueChange.js';
export class Edit {
    _revision;
    _createdAt;
    _author;
    _change;
    constructor(revision, createdAt, author, change) {
        this._revision = revision;
        this._createdAt = createdAt;
        this._author = author;
        this._change = change;
    }
    get revision() {
        return this._revision;
    }
    get createdAt() {
        return this._createdAt;
    }
    get author() {
        return this._author;
    }
    get change() {
        return this._change;
    }
    toJSON() {
        return {
            revision: this._revision,
            createdAt: this._createdAt,
            author: this._author !== undefined ? this._author : undefined,
            change: this._change
        };
    }
    with(overrides) {
        return new Edit('revision' in overrides ? overrides.revision : this._revision, 'createdAt' in overrides ? overrides.createdAt : this._createdAt, 'author' in overrides ? overrides.author : this._author, 'change' in overrides ? overrides.change : this._change);
    }
    static fromPlain(obj) {
        return new Edit(obj.revision, obj.createdAt, obj.author, obj.change);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Edit.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Edit.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Edit';
    baboonTypeIdentifier() {
        return Edit.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Edit.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Edit.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Edit.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return Edit_JsonCodec.instance;
    }
}
export class Edit_JsonCodec {
    encode(ctx, value) {
        if (this !== Edit_JsonCodec.lazyInstance.value) {
            return Edit_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "revision": value.revision.toString(),
            "createdAt": value.createdAt,
            "author": value.author === undefined ? null : value.author,
            "change": ValueChange_JsonCodec.instance.encode(BaboonCodecContext.Default, value.change),
        };
    }
    decode(ctx, json) {
        if (this !== Edit_JsonCodec.lazyInstance.value) {
            return Edit_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Edit(BaboonInt64.read(obj["revision"], "i64/u64"), obj["createdAt"], obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"] === undefined || obj["author"] === null ? undefined : obj["author"], ValueChange_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["change"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Edit_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Edit_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Edit';
    baboonTypeIdentifier() {
        return Edit_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Edit_JsonCodec());
    static get instance() {
        return Edit_JsonCodec.lazyInstance.value;
    }
}
