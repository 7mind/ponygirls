import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class SearchScope implements BaboonGeneratedLatest {
    private readonly _sessionIds: Array<string>;
    private readonly _producerSessionIds: Array<string>;

    constructor(sessionIds: Array<string>, producerSessionIds: Array<string>) {
        this._sessionIds = sessionIds
        this._producerSessionIds = producerSessionIds
    }

    public get sessionIds(): Array<string> {
        return this._sessionIds;
    }
    public get producerSessionIds(): Array<string> {
        return this._producerSessionIds;
    }

    public toJSON(): Record<string, unknown> {
        return {
            sessionIds: this._sessionIds,
            producerSessionIds: this._producerSessionIds
        };
    }

    public with(overrides: {sessionIds?: Array<string>; producerSessionIds?: Array<string>}): SearchScope {
        return new SearchScope(
            'sessionIds' in overrides ? overrides.sessionIds! : this._sessionIds,
            'producerSessionIds' in overrides ? overrides.producerSessionIds! : this._producerSessionIds
        );
    }

    public static fromPlain(obj: {sessionIds: Array<string>; producerSessionIds: Array<string>}): SearchScope {
        return new SearchScope(
            obj.sessionIds,
            obj.producerSessionIds
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchScope.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchScope.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchScope'
    public baboonTypeIdentifier() {
        return SearchScope.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return SearchScope.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return SearchScope.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return SearchScope.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchScope_JsonCodec {
        return SearchScope_JsonCodec.instance
    }
}

export class SearchScope_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchScope): unknown {
        if (this !== SearchScope_JsonCodec.lazyInstance.value) {
          return SearchScope_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "sessionIds": Array.from(value.sessionIds),
            "producerSessionIds": Array.from(value.producerSessionIds),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchScope {
        if (this !== SearchScope_JsonCodec .lazyInstance.value) {
            return SearchScope_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchScope (
            (obj["sessionIds"] as unknown[]).map(item => item as string),
            (obj["producerSessionIds"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchScope_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchScope_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchScope'
    public baboonTypeIdentifier() {
        return SearchScope_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchScope_JsonCodec())
    public static get instance(): SearchScope_JsonCodec {
        return SearchScope_JsonCodec.lazyInstance.value
    }
}