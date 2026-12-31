import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum RelationKind {
    Quotes = "Quotes",
    Interprets = "Interprets",
    Infers = "Infers",
    Assumes = "Assumes",
    Supports = "Supports",
    Challenges = "Challenges",
    Adopts = "Adopts",
    Chooses = "Chooses",
    Delegates = "Delegates",
    Supersedes = "Supersedes",
    Withdraws = "Withdraws",
    ContributesTo = "ContributesTo",
    DependsOn = "DependsOn",
    Requires = "Requires",
    Decomposes = "Decomposes",
    AssignedTo = "AssignedTo",
    PlannedOutput = "PlannedOutput",
    Produced = "Produced",
    Answers = "Answers",
    Assesses = "Assesses",
    UsesAssessment = "UsesAssessment"
}

export const RelationKind_values: ReadonlyArray<RelationKind> = [
    RelationKind.Quotes,
    RelationKind.Interprets,
    RelationKind.Infers,
    RelationKind.Assumes,
    RelationKind.Supports,
    RelationKind.Challenges,
    RelationKind.Adopts,
    RelationKind.Chooses,
    RelationKind.Delegates,
    RelationKind.Supersedes,
    RelationKind.Withdraws,
    RelationKind.ContributesTo,
    RelationKind.DependsOn,
    RelationKind.Requires,
    RelationKind.Decomposes,
    RelationKind.AssignedTo,
    RelationKind.PlannedOutput,
    RelationKind.Produced,
    RelationKind.Answers,
    RelationKind.Assesses,
    RelationKind.UsesAssessment
] as const;

export function RelationKind_parse(s: string): RelationKind {
    const found = RelationKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown RelationKind variant: " + s);
    }
    return found;
}

export class RelationKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RelationKind): unknown {
        if (this !== RelationKind_JsonCodec.lazyInstance.value) {
          return RelationKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RelationKind {
        if (this !== RelationKind_JsonCodec .lazyInstance.value) {
            return RelationKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return RelationKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RelationKind'
    public baboonTypeIdentifier() {
        return RelationKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationKind_JsonCodec())
    public static get instance(): RelationKind_JsonCodec {
        return RelationKind_JsonCodec.lazyInstance.value
    }
}

export class RelationKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RelationKind, writer: BaboonBinWriter): void {
        if (this !== RelationKind_UEBACodec.lazyInstance.value) {
            RelationKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Quotes": BinTools.writeByte(writer, 0); break;
                case "Interprets": BinTools.writeByte(writer, 1); break;
                case "Infers": BinTools.writeByte(writer, 2); break;
                case "Assumes": BinTools.writeByte(writer, 3); break;
                case "Supports": BinTools.writeByte(writer, 4); break;
                case "Challenges": BinTools.writeByte(writer, 5); break;
                case "Adopts": BinTools.writeByte(writer, 6); break;
                case "Chooses": BinTools.writeByte(writer, 7); break;
                case "Delegates": BinTools.writeByte(writer, 8); break;
                case "Supersedes": BinTools.writeByte(writer, 9); break;
                case "Withdraws": BinTools.writeByte(writer, 10); break;
                case "ContributesTo": BinTools.writeByte(writer, 11); break;
                case "DependsOn": BinTools.writeByte(writer, 12); break;
                case "Requires": BinTools.writeByte(writer, 13); break;
                case "Decomposes": BinTools.writeByte(writer, 14); break;
                case "AssignedTo": BinTools.writeByte(writer, 15); break;
                case "PlannedOutput": BinTools.writeByte(writer, 16); break;
                case "Produced": BinTools.writeByte(writer, 17); break;
                case "Answers": BinTools.writeByte(writer, 18); break;
                case "Assesses": BinTools.writeByte(writer, 19); break;
                case "UsesAssessment": BinTools.writeByte(writer, 20); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RelationKind {
        if (this !== RelationKind_UEBACodec .lazyInstance.value) {
            return RelationKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Quotes" as RelationKind;
                case 1: return "Interprets" as RelationKind;
                case 2: return "Infers" as RelationKind;
                case 3: return "Assumes" as RelationKind;
                case 4: return "Supports" as RelationKind;
                case 5: return "Challenges" as RelationKind;
                case 6: return "Adopts" as RelationKind;
                case 7: return "Chooses" as RelationKind;
                case 8: return "Delegates" as RelationKind;
                case 9: return "Supersedes" as RelationKind;
                case 10: return "Withdraws" as RelationKind;
                case 11: return "ContributesTo" as RelationKind;
                case 12: return "DependsOn" as RelationKind;
                case 13: return "Requires" as RelationKind;
                case 14: return "Decomposes" as RelationKind;
                case 15: return "AssignedTo" as RelationKind;
                case 16: return "PlannedOutput" as RelationKind;
                case 17: return "Produced" as RelationKind;
                case 18: return "Answers" as RelationKind;
                case 19: return "Assesses" as RelationKind;
                case 20: return "UsesAssessment" as RelationKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return RelationKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return RelationKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#RelationKind'
    public baboonTypeIdentifier() {
        return RelationKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RelationKind_UEBACodec())
    public static get instance(): RelationKind_UEBACodec {
        return RelationKind_UEBACodec.lazyInstance.value
    }
}