import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchMode, SearchMode_JsonCodec} from './SearchMode.js'

export class SearchCapabilities implements BaboonGeneratedLatest {
    private readonly _modes: Array<SearchMode>;
    private readonly _directModes: Array<SearchMode>;

    constructor(modes: Array<SearchMode>, directModes: Array<SearchMode>) {
        this._modes = modes
        this._directModes = directModes
    }

    public get modes(): Array<SearchMode> {
        return this._modes;
    }
    public get directModes(): Array<SearchMode> {
        return this._directModes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            modes: this._modes,
            directModes: this._directModes
        };
    }

    public with(overrides: {modes?: Array<SearchMode>; directModes?: Array<SearchMode>}): SearchCapabilities {
        return new SearchCapabilities(
            'modes' in overrides ? overrides.modes! : this._modes,
            'directModes' in overrides ? overrides.directModes! : this._directModes
        );
    }

    public static fromPlain(obj: {modes: Array<SearchMode>; directModes: Array<SearchMode>}): SearchCapabilities {
        return new SearchCapabilities(
            obj.modes,
            obj.directModes
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchCapabilities.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchCapabilities.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchCapabilities'
    public baboonTypeIdentifier() {
        return SearchCapabilities.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SearchCapabilities.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SearchCapabilities.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SearchCapabilities.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchCapabilities_JsonCodec {
        return SearchCapabilities_JsonCodec.instance
    }
}

export class SearchCapabilities_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchCapabilities): unknown {
        if (this !== SearchCapabilities_JsonCodec.lazyInstance.value) {
          return SearchCapabilities_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "modes": Array.from(value.modes).map(item => SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "directModes": Array.from(value.directModes).map(item => SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchCapabilities {
        if (this !== SearchCapabilities_JsonCodec .lazyInstance.value) {
            return SearchCapabilities_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchCapabilities (
            (obj["modes"] as unknown[]).map(item => SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["directModes"] as unknown[]).map(item => SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchCapabilities_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchCapabilities_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchCapabilities'
    public baboonTypeIdentifier() {
        return SearchCapabilities_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchCapabilities_JsonCodec())
    public static get instance(): SearchCapabilities_JsonCodec {
        return SearchCapabilities_JsonCodec.lazyInstance.value
    }
}