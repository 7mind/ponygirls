import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum RunState {
    Queued = "Queued",
    Running = "Running",
    NoChange = "NoChange",
    Published = "Published",
    Failed = "Failed",
    PublicationUncertain = "PublicationUncertain",
    SupersessionPending = "SupersessionPending",
    Cancelled = "Cancelled"
}

export const RunState_values: ReadonlyArray<RunState> = [
    RunState.Queued,
    RunState.Running,
    RunState.NoChange,
    RunState.Published,
    RunState.Failed,
    RunState.PublicationUncertain,
    RunState.SupersessionPending,
    RunState.Cancelled
] as const;

export function RunState_parse(s: string): RunState {
    const found = RunState_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown RunState variant: " + s);
    }
    return found;
}

export class RunState_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RunState): unknown {
        if (this !== RunState_JsonCodec.lazyInstance.value) {
          return RunState_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RunState {
        if (this !== RunState_JsonCodec .lazyInstance.value) {
            return RunState_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return RunState_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RunState_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RunState_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RunState'
    public baboonTypeIdentifier() {
        return RunState_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RunState_JsonCodec())
    public static get instance(): RunState_JsonCodec {
        return RunState_JsonCodec.lazyInstance.value
    }
}

export class RunState_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RunState, writer: BaboonBinWriter): void {
        if (this !== RunState_UEBACodec.lazyInstance.value) {
            RunState_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Queued": BinTools.writeByte(writer, 0); break;
                case "Running": BinTools.writeByte(writer, 1); break;
                case "NoChange": BinTools.writeByte(writer, 2); break;
                case "Published": BinTools.writeByte(writer, 3); break;
                case "Failed": BinTools.writeByte(writer, 4); break;
                case "PublicationUncertain": BinTools.writeByte(writer, 5); break;
                case "SupersessionPending": BinTools.writeByte(writer, 6); break;
                case "Cancelled": BinTools.writeByte(writer, 7); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RunState {
        if (this !== RunState_UEBACodec .lazyInstance.value) {
            return RunState_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Queued" as RunState;
                case 1: return "Running" as RunState;
                case 2: return "NoChange" as RunState;
                case 3: return "Published" as RunState;
                case 4: return "Failed" as RunState;
                case 5: return "PublicationUncertain" as RunState;
                case 6: return "SupersessionPending" as RunState;
                case 7: return "Cancelled" as RunState;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RunState_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RunState_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RunState'
    public baboonTypeIdentifier() {
        return RunState_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RunState_UEBACodec())
    public static get instance(): RunState_UEBACodec {
        return RunState_UEBACodec.lazyInstance.value
    }
}