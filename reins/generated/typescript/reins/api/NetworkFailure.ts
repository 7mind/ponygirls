import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum NetworkFailure {
    Unreachable = "Unreachable",
    Refused = "Refused",
    ApprovalPending = "ApprovalPending",
    MagicDnsOff = "MagicDnsOff",
    HttpsOff = "HttpsOff",
    NodeInvalid = "NodeInvalid",
    Timeout = "Timeout",
    Internal = "Internal"
}

export const NetworkFailure_values: ReadonlyArray<NetworkFailure> = [
    NetworkFailure.Unreachable,
    NetworkFailure.Refused,
    NetworkFailure.ApprovalPending,
    NetworkFailure.MagicDnsOff,
    NetworkFailure.HttpsOff,
    NetworkFailure.NodeInvalid,
    NetworkFailure.Timeout,
    NetworkFailure.Internal
] as const;

export function NetworkFailure_parse(s: string): NetworkFailure {
    const found = NetworkFailure_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown NetworkFailure variant: " + s);
    }
    return found;
}

export class NetworkFailure_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: NetworkFailure): unknown {
        if (this !== NetworkFailure_JsonCodec.lazyInstance.value) {
          return NetworkFailure_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): NetworkFailure {
        if (this !== NetworkFailure_JsonCodec .lazyInstance.value) {
            return NetworkFailure_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return NetworkFailure_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkFailure_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkFailure_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkFailure'
    public baboonTypeIdentifier() {
        return NetworkFailure_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkFailure_JsonCodec())
    public static get instance(): NetworkFailure_JsonCodec {
        return NetworkFailure_JsonCodec.lazyInstance.value
    }
}