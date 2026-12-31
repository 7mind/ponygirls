import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Standing {
    Active = "Active",
    Superseded = "Superseded",
    Withdrawn = "Withdrawn"
}

export const Standing_values: ReadonlyArray<Standing> = [
    Standing.Active,
    Standing.Superseded,
    Standing.Withdrawn
] as const;

export function Standing_parse(s: string): Standing {
    const found = Standing_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Standing variant: " + s);
    }
    return found;
}

export class Standing_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Standing): unknown {
        if (this !== Standing_JsonCodec.lazyInstance.value) {
          return Standing_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Standing {
        if (this !== Standing_JsonCodec .lazyInstance.value) {
            return Standing_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Standing_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Standing_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Standing_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Standing'
    public baboonTypeIdentifier() {
        return Standing_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Standing_JsonCodec())
    public static get instance(): Standing_JsonCodec {
        return Standing_JsonCodec.lazyInstance.value
    }
}

export class Standing_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Standing, writer: BaboonBinWriter): void {
        if (this !== Standing_UEBACodec.lazyInstance.value) {
            Standing_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Active": BinTools.writeByte(writer, 0); break;
                case "Superseded": BinTools.writeByte(writer, 1); break;
                case "Withdrawn": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Standing {
        if (this !== Standing_UEBACodec .lazyInstance.value) {
            return Standing_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Active" as Standing;
                case 1: return "Superseded" as Standing;
                case 2: return "Withdrawn" as Standing;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Standing_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Standing_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Standing'
    public baboonTypeIdentifier() {
        return Standing_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Standing_UEBACodec())
    public static get instance(): Standing_UEBACodec {
        return Standing_UEBACodec.lazyInstance.value
    }
}