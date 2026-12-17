import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {NetworkState, NetworkState_JsonCodec} from './NetworkState.js'

export class NetworkStatus implements BaboonGeneratedLatest {
    private readonly _state: NetworkState;
    private readonly _url: string;

    constructor(state: NetworkState, url: string) {
        this._state = state
        this._url = url
    }

    public get state(): NetworkState {
        return this._state;
    }
    public get url(): string {
        return this._url;
    }

    public toJSON(): Record<string, unknown> {
        return {
            state: this._state,
            url: this._url
        };
    }

    public with(overrides: {state?: NetworkState; url?: string}): NetworkStatus {
        return new NetworkStatus(
            'state' in overrides ? overrides.state! : this._state,
            'url' in overrides ? overrides.url! : this._url
        );
    }

    public static fromPlain(obj: {state: NetworkState; url: string}): NetworkStatus {
        return new NetworkStatus(
            obj.state,
            obj.url
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkStatus.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkStatus.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkStatus'
    public baboonTypeIdentifier() {
        return NetworkStatus.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return NetworkStatus.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return NetworkStatus.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return NetworkStatus.BaboonMinReaderVersions
    }
    public static jsonCodec(): NetworkStatus_JsonCodec {
        return NetworkStatus_JsonCodec.instance
    }
}

export class NetworkStatus_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkStatus): unknown {
        if (this !== NetworkStatus_JsonCodec.lazyInstance.value) {
          return NetworkStatus_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "state": NetworkState_JsonCodec.instance.encode(BaboonCodecContext.Default, value.state),
            "url": value.url,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkStatus {
        if (this !== NetworkStatus_JsonCodec .lazyInstance.value) {
            return NetworkStatus_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new NetworkStatus (
            NetworkState_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["state"]),
            obj["url"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkStatus_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkStatus_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkStatus'
    public baboonTypeIdentifier() {
        return NetworkStatus_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkStatus_JsonCodec())
    public static get instance(): NetworkStatus_JsonCodec {
        return NetworkStatus_JsonCodec.lazyInstance.value
    }
}