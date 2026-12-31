import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum DefinitionKind {
    Outcome = "Outcome",
    Constraint = "Constraint",
    Task = "Task",
    Statement = "Statement",
    Hypothesis = "Hypothesis",
    Defect = "Defect",
    Question = "Question",
    Decision = "Decision",
    Review = "Review",
    Source = "Source",
    Artifact = "Artifact",
    Conflict = "Conflict"
}

export const DefinitionKind_values: ReadonlyArray<DefinitionKind> = [
    DefinitionKind.Outcome,
    DefinitionKind.Constraint,
    DefinitionKind.Task,
    DefinitionKind.Statement,
    DefinitionKind.Hypothesis,
    DefinitionKind.Defect,
    DefinitionKind.Question,
    DefinitionKind.Decision,
    DefinitionKind.Review,
    DefinitionKind.Source,
    DefinitionKind.Artifact,
    DefinitionKind.Conflict
] as const;

export function DefinitionKind_parse(s: string): DefinitionKind {
    const found = DefinitionKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown DefinitionKind variant: " + s);
    }
    return found;
}

export class DefinitionKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DefinitionKind): unknown {
        if (this !== DefinitionKind_JsonCodec.lazyInstance.value) {
          return DefinitionKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DefinitionKind {
        if (this !== DefinitionKind_JsonCodec .lazyInstance.value) {
            return DefinitionKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return DefinitionKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DefinitionKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DefinitionKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DefinitionKind'
    public baboonTypeIdentifier() {
        return DefinitionKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DefinitionKind_JsonCodec())
    public static get instance(): DefinitionKind_JsonCodec {
        return DefinitionKind_JsonCodec.lazyInstance.value
    }
}

export class DefinitionKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DefinitionKind, writer: BaboonBinWriter): void {
        if (this !== DefinitionKind_UEBACodec.lazyInstance.value) {
            DefinitionKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Outcome": BinTools.writeByte(writer, 0); break;
                case "Constraint": BinTools.writeByte(writer, 1); break;
                case "Task": BinTools.writeByte(writer, 2); break;
                case "Statement": BinTools.writeByte(writer, 3); break;
                case "Hypothesis": BinTools.writeByte(writer, 4); break;
                case "Defect": BinTools.writeByte(writer, 5); break;
                case "Question": BinTools.writeByte(writer, 6); break;
                case "Decision": BinTools.writeByte(writer, 7); break;
                case "Review": BinTools.writeByte(writer, 8); break;
                case "Source": BinTools.writeByte(writer, 9); break;
                case "Artifact": BinTools.writeByte(writer, 10); break;
                case "Conflict": BinTools.writeByte(writer, 11); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DefinitionKind {
        if (this !== DefinitionKind_UEBACodec .lazyInstance.value) {
            return DefinitionKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Outcome" as DefinitionKind;
                case 1: return "Constraint" as DefinitionKind;
                case 2: return "Task" as DefinitionKind;
                case 3: return "Statement" as DefinitionKind;
                case 4: return "Hypothesis" as DefinitionKind;
                case 5: return "Defect" as DefinitionKind;
                case 6: return "Question" as DefinitionKind;
                case 7: return "Decision" as DefinitionKind;
                case 8: return "Review" as DefinitionKind;
                case 9: return "Source" as DefinitionKind;
                case 10: return "Artifact" as DefinitionKind;
                case 11: return "Conflict" as DefinitionKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DefinitionKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DefinitionKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DefinitionKind'
    public baboonTypeIdentifier() {
        return DefinitionKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DefinitionKind_UEBACodec())
    public static get instance(): DefinitionKind_UEBACodec {
        return DefinitionKind_UEBACodec.lazyInstance.value
    }
}