import { BaboonCodecContext, BaboonInt64, Lazy } from '../../BaboonSharedRuntime.js';
import { Edit_JsonCodec } from './Edit.js';
export class EditPage {
    _edits;
    _nextBefore;
    constructor(edits, nextBefore) {
        this._edits = edits;
        this._nextBefore = nextBefore;
    }
    get edits() {
        return this._edits;
    }
    get nextBefore() {
        return this._nextBefore;
    }
    toJSON() {
        return {
            edits: this._edits,
            nextBefore: this._nextBefore !== undefined ? this._nextBefore : undefined
        };
    }
    with(overrides) {
        return new EditPage('edits' in overrides ? overrides.edits : this._edits, 'nextBefore' in overrides ? overrides.nextBefore : this._nextBefore);
    }
    static fromPlain(obj) {
        return new EditPage(obj.edits, obj.nextBefore);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return EditPage.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return EditPage.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#EditPage';
    baboonTypeIdentifier() {
        return EditPage.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return EditPage.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return EditPage.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return EditPage.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return EditPage_JsonCodec.instance;
    }
}
export class EditPage_JsonCodec {
    encode(ctx, value) {
        if (this !== EditPage_JsonCodec.lazyInstance.value) {
            return EditPage_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "edits": Array.from(value.edits).map(item => Edit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "nextBefore": value.nextBefore === undefined ? null : value.nextBefore.toString(),
        };
    }
    decode(ctx, json) {
        if (this !== EditPage_JsonCodec.lazyInstance.value) {
            return EditPage_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new EditPage(obj["edits"].map(item => Edit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : obj["nextBefore"] === undefined || obj["nextBefore"] === null ? undefined : BaboonInt64.read(obj["nextBefore"], "i64/u64"));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return EditPage_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return EditPage_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#EditPage';
    baboonTypeIdentifier() {
        return EditPage_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new EditPage_JsonCodec());
    static get instance() {
        return EditPage_JsonCodec.lazyInstance.value;
    }
}
