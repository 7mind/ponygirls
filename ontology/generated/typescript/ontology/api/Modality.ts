import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Modality {
    Assertion = "Assertion",
    Prediction = "Prediction",
    Assumption = "Assumption",
    ObservationAccount = "ObservationAccount"
}

export const Modality_values: ReadonlyArray<Modality> = [
    Modality.Assertion,
    Modality.Prediction,
    Modality.Assumption,
    Modality.ObservationAccount
] as const;

export function Modality_parse(s: string): Modality {
    const found = Modality_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Modality variant: " + s);
    }
    return found;
}

export class Modality_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Modality): unknown {
        if (this !== Modality_JsonCodec.lazyInstance.value) {
          return Modality_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Modality {
        if (this !== Modality_JsonCodec .lazyInstance.value) {
            return Modality_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Modality_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Modality_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Modality_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Modality'
    public baboonTypeIdentifier() {
        return Modality_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Modality_JsonCodec())
    public static get instance(): Modality_JsonCodec {
        return Modality_JsonCodec.lazyInstance.value
    }
}

export class Modality_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Modality, writer: BaboonBinWriter): void {
        if (this !== Modality_UEBACodec.lazyInstance.value) {
            Modality_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Assertion": BinTools.writeByte(writer, 0); break;
                case "Prediction": BinTools.writeByte(writer, 1); break;
                case "Assumption": BinTools.writeByte(writer, 2); break;
                case "ObservationAccount": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Modality {
        if (this !== Modality_UEBACodec .lazyInstance.value) {
            return Modality_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Assertion" as Modality;
                case 1: return "Prediction" as Modality;
                case 2: return "Assumption" as Modality;
                case 3: return "ObservationAccount" as Modality;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Modality_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Modality_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Modality'
    public baboonTypeIdentifier() {
        return Modality_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Modality_UEBACodec())
    public static get instance(): Modality_UEBACodec {
        return Modality_UEBACodec.lazyInstance.value
    }
}