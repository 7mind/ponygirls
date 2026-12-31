import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Phase {
    Planned = "Planned",
    Active = "Active",
    Blocked = "Blocked",
    Completed = "Completed",
    Cancelled = "Cancelled",
    Open = "Open",
    Resolved = "Resolved"
}

export const Phase_values: ReadonlyArray<Phase> = [
    Phase.Planned,
    Phase.Active,
    Phase.Blocked,
    Phase.Completed,
    Phase.Cancelled,
    Phase.Open,
    Phase.Resolved
] as const;

export function Phase_parse(s: string): Phase {
    const found = Phase_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Phase variant: " + s);
    }
    return found;
}

export class Phase_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Phase): unknown {
        if (this !== Phase_JsonCodec.lazyInstance.value) {
          return Phase_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Phase {
        if (this !== Phase_JsonCodec .lazyInstance.value) {
            return Phase_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Phase_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Phase_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Phase_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Phase'
    public baboonTypeIdentifier() {
        return Phase_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Phase_JsonCodec())
    public static get instance(): Phase_JsonCodec {
        return Phase_JsonCodec.lazyInstance.value
    }
}

export class Phase_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Phase, writer: BaboonBinWriter): void {
        if (this !== Phase_UEBACodec.lazyInstance.value) {
            Phase_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Planned": BinTools.writeByte(writer, 0); break;
                case "Active": BinTools.writeByte(writer, 1); break;
                case "Blocked": BinTools.writeByte(writer, 2); break;
                case "Completed": BinTools.writeByte(writer, 3); break;
                case "Cancelled": BinTools.writeByte(writer, 4); break;
                case "Open": BinTools.writeByte(writer, 5); break;
                case "Resolved": BinTools.writeByte(writer, 6); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Phase {
        if (this !== Phase_UEBACodec .lazyInstance.value) {
            return Phase_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Planned" as Phase;
                case 1: return "Active" as Phase;
                case 2: return "Blocked" as Phase;
                case 3: return "Completed" as Phase;
                case 4: return "Cancelled" as Phase;
                case 5: return "Open" as Phase;
                case 6: return "Resolved" as Phase;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Phase_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Phase_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Phase'
    public baboonTypeIdentifier() {
        return Phase_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Phase_UEBACodec())
    public static get instance(): Phase_UEBACodec {
        return Phase_UEBACodec.lazyInstance.value
    }
}