import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CapsuleQualificationCode {
    CoverageLag = "CoverageLag",
    NoCurationPublication = "NoCurationPublication",
    GraphChangedAfterCuration = "GraphChangedAfterCuration",
    ReportedContextUnknown = "ReportedContextUnknown",
    UnresolvedApplicability = "UnresolvedApplicability",
    UnboundIntent = "UnboundIntent",
    StaleBinding = "StaleBinding",
    StaleWarrant = "StaleWarrant",
    MissingHumanBasis = "MissingHumanBasis",
    AmbiguousHumanBasis = "AmbiguousHumanBasis",
    UnresolvedConflict = "UnresolvedConflict",
    UnresolvedChange = "UnresolvedChange",
    HistoricalEvidence = "HistoricalEvidence"
}

export const CapsuleQualificationCode_values: ReadonlyArray<CapsuleQualificationCode> = [
    CapsuleQualificationCode.CoverageLag,
    CapsuleQualificationCode.NoCurationPublication,
    CapsuleQualificationCode.GraphChangedAfterCuration,
    CapsuleQualificationCode.ReportedContextUnknown,
    CapsuleQualificationCode.UnresolvedApplicability,
    CapsuleQualificationCode.UnboundIntent,
    CapsuleQualificationCode.StaleBinding,
    CapsuleQualificationCode.StaleWarrant,
    CapsuleQualificationCode.MissingHumanBasis,
    CapsuleQualificationCode.AmbiguousHumanBasis,
    CapsuleQualificationCode.UnresolvedConflict,
    CapsuleQualificationCode.UnresolvedChange,
    CapsuleQualificationCode.HistoricalEvidence
] as const;

export function CapsuleQualificationCode_parse(s: string): CapsuleQualificationCode {
    const found = CapsuleQualificationCode_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CapsuleQualificationCode variant: " + s);
    }
    return found;
}

export class CapsuleQualificationCode_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleQualificationCode): unknown {
        if (this !== CapsuleQualificationCode_JsonCodec.lazyInstance.value) {
          return CapsuleQualificationCode_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CapsuleQualificationCode {
        if (this !== CapsuleQualificationCode_JsonCodec .lazyInstance.value) {
            return CapsuleQualificationCode_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CapsuleQualificationCode_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleQualificationCode_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleQualificationCode_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleQualificationCode'
    public baboonTypeIdentifier() {
        return CapsuleQualificationCode_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleQualificationCode_JsonCodec())
    public static get instance(): CapsuleQualificationCode_JsonCodec {
        return CapsuleQualificationCode_JsonCodec.lazyInstance.value
    }
}

export class CapsuleQualificationCode_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleQualificationCode, writer: BaboonBinWriter): void {
        if (this !== CapsuleQualificationCode_UEBACodec.lazyInstance.value) {
            CapsuleQualificationCode_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "CoverageLag": BinTools.writeByte(writer, 0); break;
                case "NoCurationPublication": BinTools.writeByte(writer, 1); break;
                case "GraphChangedAfterCuration": BinTools.writeByte(writer, 2); break;
                case "ReportedContextUnknown": BinTools.writeByte(writer, 3); break;
                case "UnresolvedApplicability": BinTools.writeByte(writer, 4); break;
                case "UnboundIntent": BinTools.writeByte(writer, 5); break;
                case "StaleBinding": BinTools.writeByte(writer, 6); break;
                case "StaleWarrant": BinTools.writeByte(writer, 7); break;
                case "MissingHumanBasis": BinTools.writeByte(writer, 8); break;
                case "AmbiguousHumanBasis": BinTools.writeByte(writer, 9); break;
                case "UnresolvedConflict": BinTools.writeByte(writer, 10); break;
                case "UnresolvedChange": BinTools.writeByte(writer, 11); break;
                case "HistoricalEvidence": BinTools.writeByte(writer, 12); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CapsuleQualificationCode {
        if (this !== CapsuleQualificationCode_UEBACodec .lazyInstance.value) {
            return CapsuleQualificationCode_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "CoverageLag" as CapsuleQualificationCode;
                case 1: return "NoCurationPublication" as CapsuleQualificationCode;
                case 2: return "GraphChangedAfterCuration" as CapsuleQualificationCode;
                case 3: return "ReportedContextUnknown" as CapsuleQualificationCode;
                case 4: return "UnresolvedApplicability" as CapsuleQualificationCode;
                case 5: return "UnboundIntent" as CapsuleQualificationCode;
                case 6: return "StaleBinding" as CapsuleQualificationCode;
                case 7: return "StaleWarrant" as CapsuleQualificationCode;
                case 8: return "MissingHumanBasis" as CapsuleQualificationCode;
                case 9: return "AmbiguousHumanBasis" as CapsuleQualificationCode;
                case 10: return "UnresolvedConflict" as CapsuleQualificationCode;
                case 11: return "UnresolvedChange" as CapsuleQualificationCode;
                case 12: return "HistoricalEvidence" as CapsuleQualificationCode;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleQualificationCode_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleQualificationCode_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleQualificationCode'
    public baboonTypeIdentifier() {
        return CapsuleQualificationCode_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleQualificationCode_UEBACodec())
    public static get instance(): CapsuleQualificationCode_UEBACodec {
        return CapsuleQualificationCode_UEBACodec.lazyInstance.value
    }
}