import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Escalation {
    NoEscalation = "NoEscalation",
    HumanRequired = "HumanRequired",
    Unresolved = "Unresolved"
}

export const Escalation_values: ReadonlyArray<Escalation> = [
    Escalation.NoEscalation,
    Escalation.HumanRequired,
    Escalation.Unresolved
] as const;

export function Escalation_parse(s: string): Escalation {
    const found = Escalation_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Escalation variant: " + s);
    }
    return found;
}

export class Escalation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Escalation): unknown {
        if (this !== Escalation_JsonCodec.lazyInstance.value) {
          return Escalation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Escalation {
        if (this !== Escalation_JsonCodec .lazyInstance.value) {
            return Escalation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Escalation_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Escalation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Escalation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Escalation'
    public baboonTypeIdentifier() {
        return Escalation_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Escalation_JsonCodec())
    public static get instance(): Escalation_JsonCodec {
        return Escalation_JsonCodec.lazyInstance.value
    }
}

export class Escalation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Escalation, writer: BaboonBinWriter): void {
        if (this !== Escalation_UEBACodec.lazyInstance.value) {
            Escalation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "NoEscalation": BinTools.writeByte(writer, 0); break;
                case "HumanRequired": BinTools.writeByte(writer, 1); break;
                case "Unresolved": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Escalation {
        if (this !== Escalation_UEBACodec .lazyInstance.value) {
            return Escalation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "NoEscalation" as Escalation;
                case 1: return "HumanRequired" as Escalation;
                case 2: return "Unresolved" as Escalation;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Escalation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Escalation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Escalation'
    public baboonTypeIdentifier() {
        return Escalation_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Escalation_UEBACodec())
    public static get instance(): Escalation_UEBACodec {
        return Escalation_UEBACodec.lazyInstance.value
    }
}