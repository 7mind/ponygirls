import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CapsulePartition {
    SelectedWorkContext = "SelectedWorkContext",
    UnresolvedScopeContext = "UnresolvedScopeContext",
    SupportingContext = "SupportingContext",
    HistoricalContext = "HistoricalContext"
}

export const CapsulePartition_values: ReadonlyArray<CapsulePartition> = [
    CapsulePartition.SelectedWorkContext,
    CapsulePartition.UnresolvedScopeContext,
    CapsulePartition.SupportingContext,
    CapsulePartition.HistoricalContext
] as const;

export function CapsulePartition_parse(s: string): CapsulePartition {
    const found = CapsulePartition_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CapsulePartition variant: " + s);
    }
    return found;
}

export class CapsulePartition_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CapsulePartition): unknown {
        if (this !== CapsulePartition_JsonCodec.lazyInstance.value) {
          return CapsulePartition_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CapsulePartition {
        if (this !== CapsulePartition_JsonCodec .lazyInstance.value) {
            return CapsulePartition_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CapsulePartition_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsulePartition_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsulePartition_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsulePartition'
    public baboonTypeIdentifier() {
        return CapsulePartition_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsulePartition_JsonCodec())
    public static get instance(): CapsulePartition_JsonCodec {
        return CapsulePartition_JsonCodec.lazyInstance.value
    }
}

export class CapsulePartition_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CapsulePartition, writer: BaboonBinWriter): void {
        if (this !== CapsulePartition_UEBACodec.lazyInstance.value) {
            CapsulePartition_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "SelectedWorkContext": BinTools.writeByte(writer, 0); break;
                case "UnresolvedScopeContext": BinTools.writeByte(writer, 1); break;
                case "SupportingContext": BinTools.writeByte(writer, 2); break;
                case "HistoricalContext": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CapsulePartition {
        if (this !== CapsulePartition_UEBACodec .lazyInstance.value) {
            return CapsulePartition_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "SelectedWorkContext" as CapsulePartition;
                case 1: return "UnresolvedScopeContext" as CapsulePartition;
                case 2: return "SupportingContext" as CapsulePartition;
                case 3: return "HistoricalContext" as CapsulePartition;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsulePartition_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsulePartition_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsulePartition'
    public baboonTypeIdentifier() {
        return CapsulePartition_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsulePartition_UEBACodec())
    public static get instance(): CapsulePartition_UEBACodec {
        return CapsulePartition_UEBACodec.lazyInstance.value
    }
}