import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum NetworkState {
    Off = "Off",
    Connecting = "Connecting",
    Online = "Online",
    Failed = "Failed"
}

export const NetworkState_values: ReadonlyArray<NetworkState> = [
    NetworkState.Off,
    NetworkState.Connecting,
    NetworkState.Online,
    NetworkState.Failed
] as const;

export function NetworkState_parse(s: string): NetworkState {
    const found = NetworkState_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown NetworkState variant: " + s);
    }
    return found;
}

export class NetworkState_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkState): unknown {
        if (this !== NetworkState_JsonCodec.lazyInstance.value) {
          return NetworkState_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkState {
        if (this !== NetworkState_JsonCodec .lazyInstance.value) {
            return NetworkState_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return NetworkState_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkState_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkState_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkState'
    public baboonTypeIdentifier() {
        return NetworkState_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkState_JsonCodec())
    public static get instance(): NetworkState_JsonCodec {
        return NetworkState_JsonCodec.lazyInstance.value
    }
}