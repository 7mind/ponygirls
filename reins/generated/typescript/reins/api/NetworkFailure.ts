import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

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

export class NetworkFailure_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: NetworkFailure, writer: BaboonBinWriter): void {
        if (this !== NetworkFailure_UEBACodec.lazyInstance.value) {
            NetworkFailure_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Unreachable": BinTools.writeByte(writer, 0); break;
                case "Refused": BinTools.writeByte(writer, 1); break;
                case "ApprovalPending": BinTools.writeByte(writer, 2); break;
                case "MagicDnsOff": BinTools.writeByte(writer, 3); break;
                case "HttpsOff": BinTools.writeByte(writer, 4); break;
                case "NodeInvalid": BinTools.writeByte(writer, 5); break;
                case "Timeout": BinTools.writeByte(writer, 6); break;
                case "Internal": BinTools.writeByte(writer, 7); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): NetworkFailure {
        if (this !== NetworkFailure_UEBACodec .lazyInstance.value) {
            return NetworkFailure_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Unreachable" as NetworkFailure;
                case 1: return "Refused" as NetworkFailure;
                case 2: return "ApprovalPending" as NetworkFailure;
                case 3: return "MagicDnsOff" as NetworkFailure;
                case 4: return "HttpsOff" as NetworkFailure;
                case 5: return "NodeInvalid" as NetworkFailure;
                case 6: return "Timeout" as NetworkFailure;
                case 7: return "Internal" as NetworkFailure;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkFailure_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkFailure_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkFailure'
    public baboonTypeIdentifier() {
        return NetworkFailure_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkFailure_UEBACodec())
    public static get instance(): NetworkFailure_UEBACodec {
        return NetworkFailure_UEBACodec.lazyInstance.value
    }
}