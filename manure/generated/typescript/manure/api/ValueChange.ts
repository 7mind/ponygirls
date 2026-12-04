import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {ValueEntry, ValueEntry_JsonCodec} from './ValueEntry.js'

export class ValueChange implements BaboonGeneratedLatest {
    private readonly _set: Array<ValueEntry>;
    private readonly _remove: Array<string>;

    constructor(set: Array<ValueEntry>, remove: Array<string>) {
        this._set = set
        this._remove = remove
    }

    public get set(): Array<ValueEntry> {
        return this._set;
    }
    public get remove(): Array<string> {
        return this._remove;
    }

    public toJSON(): Record<string, unknown> {
        return {
            set: this._set,
            remove: this._remove
        };
    }

    public with(overrides: {set?: Array<ValueEntry>; remove?: Array<string>}): ValueChange {
        return new ValueChange(
            'set' in overrides ? overrides.set! : this._set,
            'remove' in overrides ? overrides.remove! : this._remove
        );
    }

    public static fromPlain(obj: {set: Array<ValueEntry>; remove: Array<string>}): ValueChange {
        return new ValueChange(
            obj.set,
            obj.remove
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueChange.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueChange.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueChange'
    public baboonTypeIdentifier() {
        return ValueChange.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return ValueChange.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return ValueChange.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return ValueChange.BaboonMinReaderVersions
    }
    public static jsonCodec(): ValueChange_JsonCodec {
        return ValueChange_JsonCodec.instance
    }
}

export class ValueChange_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ValueChange): unknown {
        if (this !== ValueChange_JsonCodec.lazyInstance.value) {
          return ValueChange_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "set": Array.from(value.set).map(item => ValueEntry_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "remove": Array.from(value.remove),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ValueChange {
        if (this !== ValueChange_JsonCodec .lazyInstance.value) {
            return ValueChange_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ValueChange (
            (obj["set"] as unknown[]).map(item => ValueEntry_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["remove"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ValueChange_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ValueChange_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ValueChange'
    public baboonTypeIdentifier() {
        return ValueChange_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ValueChange_JsonCodec())
    public static get instance(): ValueChange_JsonCodec {
        return ValueChange_JsonCodec.lazyInstance.value
    }
}