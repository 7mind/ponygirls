import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CapsuleRole {
    RecordAccount = "RecordAccount",
    IntentAccount = "IntentAccount",
    HumanBasisAccount = "HumanBasisAccount",
    DerivedAccount = "DerivedAccount",
    Observation = "Observation",
    Binding = "Binding",
    Selection = "Selection",
    Progress = "Progress",
    Relation = "Relation",
    SourceBasis = "SourceBasis",
    Artifact = "Artifact",
    Attribution = "Attribution"
}

export const CapsuleRole_values: ReadonlyArray<CapsuleRole> = [
    CapsuleRole.RecordAccount,
    CapsuleRole.IntentAccount,
    CapsuleRole.HumanBasisAccount,
    CapsuleRole.DerivedAccount,
    CapsuleRole.Observation,
    CapsuleRole.Binding,
    CapsuleRole.Selection,
    CapsuleRole.Progress,
    CapsuleRole.Relation,
    CapsuleRole.SourceBasis,
    CapsuleRole.Artifact,
    CapsuleRole.Attribution
] as const;

export function CapsuleRole_parse(s: string): CapsuleRole {
    const found = CapsuleRole_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CapsuleRole variant: " + s);
    }
    return found;
}

export class CapsuleRole_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleRole): unknown {
        if (this !== CapsuleRole_JsonCodec.lazyInstance.value) {
          return CapsuleRole_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CapsuleRole {
        if (this !== CapsuleRole_JsonCodec .lazyInstance.value) {
            return CapsuleRole_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CapsuleRole_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleRole_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleRole_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleRole'
    public baboonTypeIdentifier() {
        return CapsuleRole_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleRole_JsonCodec())
    public static get instance(): CapsuleRole_JsonCodec {
        return CapsuleRole_JsonCodec.lazyInstance.value
    }
}

export class CapsuleRole_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CapsuleRole, writer: BaboonBinWriter): void {
        if (this !== CapsuleRole_UEBACodec.lazyInstance.value) {
            CapsuleRole_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "RecordAccount": BinTools.writeByte(writer, 0); break;
                case "IntentAccount": BinTools.writeByte(writer, 1); break;
                case "HumanBasisAccount": BinTools.writeByte(writer, 2); break;
                case "DerivedAccount": BinTools.writeByte(writer, 3); break;
                case "Observation": BinTools.writeByte(writer, 4); break;
                case "Binding": BinTools.writeByte(writer, 5); break;
                case "Selection": BinTools.writeByte(writer, 6); break;
                case "Progress": BinTools.writeByte(writer, 7); break;
                case "Relation": BinTools.writeByte(writer, 8); break;
                case "SourceBasis": BinTools.writeByte(writer, 9); break;
                case "Artifact": BinTools.writeByte(writer, 10); break;
                case "Attribution": BinTools.writeByte(writer, 11); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CapsuleRole {
        if (this !== CapsuleRole_UEBACodec .lazyInstance.value) {
            return CapsuleRole_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "RecordAccount" as CapsuleRole;
                case 1: return "IntentAccount" as CapsuleRole;
                case 2: return "HumanBasisAccount" as CapsuleRole;
                case 3: return "DerivedAccount" as CapsuleRole;
                case 4: return "Observation" as CapsuleRole;
                case 5: return "Binding" as CapsuleRole;
                case 6: return "Selection" as CapsuleRole;
                case 7: return "Progress" as CapsuleRole;
                case 8: return "Relation" as CapsuleRole;
                case 9: return "SourceBasis" as CapsuleRole;
                case 10: return "Artifact" as CapsuleRole;
                case 11: return "Attribution" as CapsuleRole;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CapsuleRole_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CapsuleRole_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CapsuleRole'
    public baboonTypeIdentifier() {
        return CapsuleRole_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CapsuleRole_UEBACodec())
    public static get instance(): CapsuleRole_UEBACodec {
        return CapsuleRole_UEBACodec.lazyInstance.value
    }
}