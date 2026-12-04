import { BaboonCodecContext, Lazy } from '../../BaboonSharedRuntime.js';
import { ValueEntry_JsonCodec } from './ValueEntry.js';
export class ValueChange {
    _set;
    _remove;
    constructor(set, remove) {
        this._set = set;
        this._remove = remove;
    }
    get set() {
        return this._set;
    }
    get remove() {
        return this._remove;
    }
    toJSON() {
        return {
            set: this._set,
            remove: this._remove
        };
    }
    with(overrides) {
        return new ValueChange('set' in overrides ? overrides.set : this._set, 'remove' in overrides ? overrides.remove : this._remove);
    }
    static fromPlain(obj) {
        return new ValueChange(obj.set, obj.remove);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueChange.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueChange.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueChange';
    baboonTypeIdentifier() {
        return ValueChange.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return ValueChange.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return ValueChange.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return ValueChange.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return ValueChange_JsonCodec.instance;
    }
}
export class ValueChange_JsonCodec {
    encode(ctx, value) {
        if (this !== ValueChange_JsonCodec.lazyInstance.value) {
            return ValueChange_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "set": Array.from(value.set).map(item => ValueEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "remove": Array.from(value.remove),
        };
    }
    decode(ctx, json) {
        if (this !== ValueChange_JsonCodec.lazyInstance.value) {
            return ValueChange_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new ValueChange(obj["set"].map(item => ValueEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)), obj["remove"].map(item => item));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ValueChange_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ValueChange_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ValueChange';
    baboonTypeIdentifier() {
        return ValueChange_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ValueChange_JsonCodec());
    static get instance() {
        return ValueChange_JsonCodec.lazyInstance.value;
    }
}
