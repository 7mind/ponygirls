import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CurationAttemptState {
    Claimed = "Claimed",
    InputSealed = "InputSealed",
    Running = "Running",
    Published = "Published",
    Failed = "Failed",
    Stale = "Stale",
    Interrupted = "Interrupted"
}

export const CurationAttemptState_values: ReadonlyArray<CurationAttemptState> = [
    CurationAttemptState.Claimed,
    CurationAttemptState.InputSealed,
    CurationAttemptState.Running,
    CurationAttemptState.Published,
    CurationAttemptState.Failed,
    CurationAttemptState.Stale,
    CurationAttemptState.Interrupted
] as const;

export function CurationAttemptState_parse(s: string): CurationAttemptState {
    const found = CurationAttemptState_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CurationAttemptState variant: " + s);
    }
    return found;
}

export class CurationAttemptState_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationAttemptState): unknown {
        if (this !== CurationAttemptState_JsonCodec.lazyInstance.value) {
          return CurationAttemptState_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationAttemptState {
        if (this !== CurationAttemptState_JsonCodec .lazyInstance.value) {
            return CurationAttemptState_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CurationAttemptState_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttemptState_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttemptState_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttemptState'
    public baboonTypeIdentifier() {
        return CurationAttemptState_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAttemptState_JsonCodec())
    public static get instance(): CurationAttemptState_JsonCodec {
        return CurationAttemptState_JsonCodec.lazyInstance.value
    }
}

export class CurationAttemptState_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationAttemptState, writer: BaboonBinWriter): void {
        if (this !== CurationAttemptState_UEBACodec.lazyInstance.value) {
            CurationAttemptState_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Claimed": BinTools.writeByte(writer, 0); break;
                case "InputSealed": BinTools.writeByte(writer, 1); break;
                case "Running": BinTools.writeByte(writer, 2); break;
                case "Published": BinTools.writeByte(writer, 3); break;
                case "Failed": BinTools.writeByte(writer, 4); break;
                case "Stale": BinTools.writeByte(writer, 5); break;
                case "Interrupted": BinTools.writeByte(writer, 6); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationAttemptState {
        if (this !== CurationAttemptState_UEBACodec .lazyInstance.value) {
            return CurationAttemptState_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Claimed" as CurationAttemptState;
                case 1: return "InputSealed" as CurationAttemptState;
                case 2: return "Running" as CurationAttemptState;
                case 3: return "Published" as CurationAttemptState;
                case 4: return "Failed" as CurationAttemptState;
                case 5: return "Stale" as CurationAttemptState;
                case 6: return "Interrupted" as CurationAttemptState;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAttemptState_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAttemptState_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAttemptState'
    public baboonTypeIdentifier() {
        return CurationAttemptState_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAttemptState_UEBACodec())
    public static get instance(): CurationAttemptState_UEBACodec {
        return CurationAttemptState_UEBACodec.lazyInstance.value
    }
}