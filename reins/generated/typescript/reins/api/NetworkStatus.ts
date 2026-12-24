import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'
import {NetworkFailure, NetworkFailure_JsonCodec} from './NetworkFailure.js'
import {NetworkState, NetworkState_JsonCodec} from './NetworkState.js'

export class NetworkStatus implements BaboonGeneratedLatest {
    private readonly _state: NetworkState;
    private readonly _url: string;
    private readonly _failure: NetworkFailure | undefined;
    private readonly _detail: string | undefined;

    constructor(state: NetworkState, url: string, failure: NetworkFailure | undefined, detail: string | undefined) {
        this._state = state
        this._url = url
        this._failure = failure
        this._detail = detail
    }

    public get state(): NetworkState {
        return this._state;
    }
    public get url(): string {
        return this._url;
    }
    public get failure(): NetworkFailure | undefined {
        return this._failure;
    }
    public get detail(): string | undefined {
        return this._detail;
    }

    public toJSON(): Record<string, unknown> {
        return {
            state: this._state,
            url: this._url,
            failure: this._failure !== undefined ? this._failure : undefined,
            detail: this._detail !== undefined ? this._detail : undefined
        };
    }

    public with(overrides: {state?: NetworkState; url?: string; failure?: NetworkFailure | undefined; detail?: string | undefined}): NetworkStatus {
        return new NetworkStatus(
            'state' in overrides ? overrides.state! : this._state,
            'url' in overrides ? overrides.url! : this._url,
            'failure' in overrides ? overrides.failure! : this._failure,
            'detail' in overrides ? overrides.detail! : this._detail
        );
    }

    public static fromPlain(obj: {state: NetworkState; url: string; failure: NetworkFailure | undefined; detail: string | undefined}): NetworkStatus {
        return new NetworkStatus(
            obj.state,
            obj.url,
            obj.failure,
            obj.detail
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
            "failure": value.failure === undefined ? null : NetworkFailure_JsonCodec.instance.encode(BaboonCodecContext.Default, value.failure),
            "detail": value.detail === undefined ? null : value.detail,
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
            obj["failure"] === undefined || obj["failure"] === null ? undefined : obj["failure"] === undefined || obj["failure"] === null ? undefined : NetworkFailure_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["failure"]),
            obj["detail"] === undefined || obj["detail"] === null ? undefined : obj["detail"] === undefined || obj["detail"] === null ? undefined : obj["detail"] as string,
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