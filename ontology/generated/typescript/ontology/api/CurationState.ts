import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CurationState {
    Idle = "Idle",
    Pending = "Pending",
    Running = "Running",
    Failed = "Failed",
    Stale = "Stale",
    Interrupted = "Interrupted"
}

export const CurationState_values: ReadonlyArray<CurationState> = [
    CurationState.Idle,
    CurationState.Pending,
    CurationState.Running,
    CurationState.Failed,
    CurationState.Stale,
    CurationState.Interrupted
] as const;

export function CurationState_parse(s: string): CurationState {
    const found = CurationState_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CurationState variant: " + s);
    }
    return found;
}

export class CurationState_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationState): unknown {
        if (this !== CurationState_JsonCodec.lazyInstance.value) {
          return CurationState_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationState {
        if (this !== CurationState_JsonCodec .lazyInstance.value) {
            return CurationState_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CurationState_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationState_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationState_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationState'
    public baboonTypeIdentifier() {
        return CurationState_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationState_JsonCodec())
    public static get instance(): CurationState_JsonCodec {
        return CurationState_JsonCodec.lazyInstance.value
    }
}

export class CurationState_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationState, writer: BaboonBinWriter): void {
        if (this !== CurationState_UEBACodec.lazyInstance.value) {
            CurationState_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Idle": BinTools.writeByte(writer, 0); break;
                case "Pending": BinTools.writeByte(writer, 1); break;
                case "Running": BinTools.writeByte(writer, 2); break;
                case "Failed": BinTools.writeByte(writer, 3); break;
                case "Stale": BinTools.writeByte(writer, 4); break;
                case "Interrupted": BinTools.writeByte(writer, 5); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationState {
        if (this !== CurationState_UEBACodec .lazyInstance.value) {
            return CurationState_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Idle" as CurationState;
                case 1: return "Pending" as CurationState;
                case 2: return "Running" as CurationState;
                case 3: return "Failed" as CurationState;
                case 4: return "Stale" as CurationState;
                case 5: return "Interrupted" as CurationState;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationState_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationState_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationState'
    public baboonTypeIdentifier() {
        return CurationState_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationState_UEBACodec())
    public static get instance(): CurationState_UEBACodec {
        return CurationState_UEBACodec.lazyInstance.value
    }
}