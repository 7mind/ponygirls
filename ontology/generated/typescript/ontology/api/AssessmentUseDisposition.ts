import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum AssessmentUseDisposition {
    Applicable = "Applicable",
    Excluded = "Excluded",
    Unresolved = "Unresolved"
}

export const AssessmentUseDisposition_values: ReadonlyArray<AssessmentUseDisposition> = [
    AssessmentUseDisposition.Applicable,
    AssessmentUseDisposition.Excluded,
    AssessmentUseDisposition.Unresolved
] as const;

export function AssessmentUseDisposition_parse(s: string): AssessmentUseDisposition {
    const found = AssessmentUseDisposition_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown AssessmentUseDisposition variant: " + s);
    }
    return found;
}

export class AssessmentUseDisposition_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AssessmentUseDisposition): unknown {
        if (this !== AssessmentUseDisposition_JsonCodec.lazyInstance.value) {
          return AssessmentUseDisposition_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AssessmentUseDisposition {
        if (this !== AssessmentUseDisposition_JsonCodec .lazyInstance.value) {
            return AssessmentUseDisposition_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return AssessmentUseDisposition_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AssessmentUseDisposition_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return AssessmentUseDisposition_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#AssessmentUseDisposition'
    public baboonTypeIdentifier() {
        return AssessmentUseDisposition_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AssessmentUseDisposition_JsonCodec())
    public static get instance(): AssessmentUseDisposition_JsonCodec {
        return AssessmentUseDisposition_JsonCodec.lazyInstance.value
    }
}

export class AssessmentUseDisposition_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AssessmentUseDisposition, writer: BaboonBinWriter): void {
        if (this !== AssessmentUseDisposition_UEBACodec.lazyInstance.value) {
            AssessmentUseDisposition_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Applicable": BinTools.writeByte(writer, 0); break;
                case "Excluded": BinTools.writeByte(writer, 1); break;
                case "Unresolved": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AssessmentUseDisposition {
        if (this !== AssessmentUseDisposition_UEBACodec .lazyInstance.value) {
            return AssessmentUseDisposition_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Applicable" as AssessmentUseDisposition;
                case 1: return "Excluded" as AssessmentUseDisposition;
                case 2: return "Unresolved" as AssessmentUseDisposition;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AssessmentUseDisposition_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return AssessmentUseDisposition_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#AssessmentUseDisposition'
    public baboonTypeIdentifier() {
        return AssessmentUseDisposition_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AssessmentUseDisposition_UEBACodec())
    public static get instance(): AssessmentUseDisposition_UEBACodec {
        return AssessmentUseDisposition_UEBACodec.lazyInstance.value
    }
}