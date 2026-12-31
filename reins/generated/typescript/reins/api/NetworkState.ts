import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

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

export class NetworkState_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: NetworkState, writer: BaboonBinWriter): void {
        if (this !== NetworkState_UEBACodec.lazyInstance.value) {
            NetworkState_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Off": BinTools.writeByte(writer, 0); break;
                case "Connecting": BinTools.writeByte(writer, 1); break;
                case "Online": BinTools.writeByte(writer, 2); break;
                case "Failed": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): NetworkState {
        if (this !== NetworkState_UEBACodec .lazyInstance.value) {
            return NetworkState_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Off" as NetworkState;
                case 1: return "Connecting" as NetworkState;
                case 2: return "Online" as NetworkState;
                case 3: return "Failed" as NetworkState;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return NetworkState_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return NetworkState_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#NetworkState'
    public baboonTypeIdentifier() {
        return NetworkState_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new NetworkState_UEBACodec())
    public static get instance(): NetworkState_UEBACodec {
        return NetworkState_UEBACodec.lazyInstance.value
    }
}