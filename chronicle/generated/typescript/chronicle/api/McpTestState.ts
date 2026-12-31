import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum McpTestState {
    Queued = "Queued",
    Running = "Running",
    Complete = "Complete",
    Failed = "Failed",
    Cancelled = "Cancelled",
    AuthorizationLost = "AuthorizationLost",
    Expired = "Expired"
}

export const McpTestState_values: ReadonlyArray<McpTestState> = [
    McpTestState.Queued,
    McpTestState.Running,
    McpTestState.Complete,
    McpTestState.Failed,
    McpTestState.Cancelled,
    McpTestState.AuthorizationLost,
    McpTestState.Expired
] as const;

export function McpTestState_parse(s: string): McpTestState {
    const found = McpTestState_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown McpTestState variant: " + s);
    }
    return found;
}

export class McpTestState_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: McpTestState): unknown {
        if (this !== McpTestState_JsonCodec.lazyInstance.value) {
          return McpTestState_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): McpTestState {
        if (this !== McpTestState_JsonCodec .lazyInstance.value) {
            return McpTestState_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return McpTestState_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestState_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestState_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestState'
    public baboonTypeIdentifier() {
        return McpTestState_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestState_JsonCodec())
    public static get instance(): McpTestState_JsonCodec {
        return McpTestState_JsonCodec.lazyInstance.value
    }
}

export class McpTestState_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: McpTestState, writer: BaboonBinWriter): void {
        if (this !== McpTestState_UEBACodec.lazyInstance.value) {
            McpTestState_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Queued": BinTools.writeByte(writer, 0); break;
                case "Running": BinTools.writeByte(writer, 1); break;
                case "Complete": BinTools.writeByte(writer, 2); break;
                case "Failed": BinTools.writeByte(writer, 3); break;
                case "Cancelled": BinTools.writeByte(writer, 4); break;
                case "AuthorizationLost": BinTools.writeByte(writer, 5); break;
                case "Expired": BinTools.writeByte(writer, 6); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): McpTestState {
        if (this !== McpTestState_UEBACodec .lazyInstance.value) {
            return McpTestState_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Queued" as McpTestState;
                case 1: return "Running" as McpTestState;
                case 2: return "Complete" as McpTestState;
                case 3: return "Failed" as McpTestState;
                case 4: return "Cancelled" as McpTestState;
                case 5: return "AuthorizationLost" as McpTestState;
                case 6: return "Expired" as McpTestState;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return McpTestState_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return McpTestState_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#McpTestState'
    public baboonTypeIdentifier() {
        return McpTestState_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new McpTestState_UEBACodec())
    public static get instance(): McpTestState_UEBACodec {
        return McpTestState_UEBACodec.lazyInstance.value
    }
}