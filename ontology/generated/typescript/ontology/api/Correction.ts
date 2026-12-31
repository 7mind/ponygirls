import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Correction {
    Implementation = "Implementation",
    Interpretation = "Interpretation",
    IntentChange = "IntentChange",
    Mixed = "Mixed",
    Unresolved = "Unresolved"
}

export const Correction_values: ReadonlyArray<Correction> = [
    Correction.Implementation,
    Correction.Interpretation,
    Correction.IntentChange,
    Correction.Mixed,
    Correction.Unresolved
] as const;

export function Correction_parse(s: string): Correction {
    const found = Correction_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Correction variant: " + s);
    }
    return found;
}

export class Correction_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Correction): unknown {
        if (this !== Correction_JsonCodec.lazyInstance.value) {
          return Correction_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Correction {
        if (this !== Correction_JsonCodec .lazyInstance.value) {
            return Correction_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Correction_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Correction_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Correction_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Correction'
    public baboonTypeIdentifier() {
        return Correction_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Correction_JsonCodec())
    public static get instance(): Correction_JsonCodec {
        return Correction_JsonCodec.lazyInstance.value
    }
}

export class Correction_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Correction, writer: BaboonBinWriter): void {
        if (this !== Correction_UEBACodec.lazyInstance.value) {
            Correction_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Implementation": BinTools.writeByte(writer, 0); break;
                case "Interpretation": BinTools.writeByte(writer, 1); break;
                case "IntentChange": BinTools.writeByte(writer, 2); break;
                case "Mixed": BinTools.writeByte(writer, 3); break;
                case "Unresolved": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Correction {
        if (this !== Correction_UEBACodec .lazyInstance.value) {
            return Correction_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Implementation" as Correction;
                case 1: return "Interpretation" as Correction;
                case 2: return "IntentChange" as Correction;
                case 3: return "Mixed" as Correction;
                case 4: return "Unresolved" as Correction;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Correction_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Correction_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Correction'
    public baboonTypeIdentifier() {
        return Correction_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Correction_UEBACodec())
    public static get instance(): Correction_UEBACodec {
        return Correction_UEBACodec.lazyInstance.value
    }
}