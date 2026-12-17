import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {Presence, Presence_JsonCodec} from './Presence.js'

export class Session implements BaboonGeneratedLatest {
    private readonly _route: string;
    private readonly _presence: Presence;

    constructor(route: string, presence: Presence) {
        this._route = route
        this._presence = presence
    }

    public get route(): string {
        return this._route;
    }
    public get presence(): Presence {
        return this._presence;
    }

    public toJSON(): Record<string, unknown> {
        return {
            route: this._route,
            presence: this._presence
        };
    }

    public with(overrides: {route?: string; presence?: Presence}): Session {
        return new Session(
            'route' in overrides ? overrides.route! : this._route,
            'presence' in overrides ? overrides.presence! : this._presence
        );
    }

    public static fromPlain(obj: {route: string; presence: Presence}): Session {
        return new Session(
            obj.route,
            obj.presence
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Session.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Session.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Session'
    public baboonTypeIdentifier() {
        return Session.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return Session.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return Session.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return Session.BaboonMinReaderVersions
    }
    public static jsonCodec(): Session_JsonCodec {
        return Session_JsonCodec.instance
    }
}

export class Session_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Session): unknown {
        if (this !== Session_JsonCodec.lazyInstance.value) {
          return Session_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "route": value.route,
            "presence": Presence_JsonCodec.instance.encode(BaboonCodecContext.Default, value.presence),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Session {
        if (this !== Session_JsonCodec .lazyInstance.value) {
            return Session_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Session (
            obj["route"] as string,
            Presence_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["presence"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Session_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Session_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Session'
    public baboonTypeIdentifier() {
        return Session_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Session_JsonCodec())
    public static get instance(): Session_JsonCodec {
        return Session_JsonCodec.lazyInstance.value
    }
}