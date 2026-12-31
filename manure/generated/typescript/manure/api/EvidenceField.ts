import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum EvidenceField {
    Name = "Name",
    ManifestPath = "ManifestPath",
    Tag = "Tag",
    Hostname = "Hostname",
    ProjectPath = "ProjectPath"
}

export const EvidenceField_values: ReadonlyArray<EvidenceField> = [
    EvidenceField.Name,
    EvidenceField.ManifestPath,
    EvidenceField.Tag,
    EvidenceField.Hostname,
    EvidenceField.ProjectPath
] as const;

export function EvidenceField_parse(s: string): EvidenceField {
    const found = EvidenceField_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown EvidenceField variant: " + s);
    }
    return found;
}

export class EvidenceField_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: EvidenceField): unknown {
        if (this !== EvidenceField_JsonCodec.lazyInstance.value) {
          return EvidenceField_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): EvidenceField {
        if (this !== EvidenceField_JsonCodec .lazyInstance.value) {
            return EvidenceField_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return EvidenceField_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EvidenceField_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return EvidenceField_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#EvidenceField'
    public baboonTypeIdentifier() {
        return EvidenceField_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EvidenceField_JsonCodec())
    public static get instance(): EvidenceField_JsonCodec {
        return EvidenceField_JsonCodec.lazyInstance.value
    }
}

export class EvidenceField_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: EvidenceField, writer: BaboonBinWriter): void {
        if (this !== EvidenceField_UEBACodec.lazyInstance.value) {
            EvidenceField_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Name": BinTools.writeByte(writer, 0); break;
                case "ManifestPath": BinTools.writeByte(writer, 1); break;
                case "Tag": BinTools.writeByte(writer, 2); break;
                case "Hostname": BinTools.writeByte(writer, 3); break;
                case "ProjectPath": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): EvidenceField {
        if (this !== EvidenceField_UEBACodec .lazyInstance.value) {
            return EvidenceField_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Name" as EvidenceField;
                case 1: return "ManifestPath" as EvidenceField;
                case 2: return "Tag" as EvidenceField;
                case 3: return "Hostname" as EvidenceField;
                case 4: return "ProjectPath" as EvidenceField;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return EvidenceField_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return EvidenceField_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#EvidenceField'
    public baboonTypeIdentifier() {
        return EvidenceField_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EvidenceField_UEBACodec())
    public static get instance(): EvidenceField_UEBACodec {
        return EvidenceField_UEBACodec.lazyInstance.value
    }
}