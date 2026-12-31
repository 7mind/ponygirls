import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Assessment {
    Unassessed = "Unassessed",
    Supported = "Supported",
    Contradicted = "Contradicted",
    Mixed = "Mixed"
}

export const Assessment_values: ReadonlyArray<Assessment> = [
    Assessment.Unassessed,
    Assessment.Supported,
    Assessment.Contradicted,
    Assessment.Mixed
] as const;

export function Assessment_parse(s: string): Assessment {
    const found = Assessment_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Assessment variant: " + s);
    }
    return found;
}

export class Assessment_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Assessment): unknown {
        if (this !== Assessment_JsonCodec.lazyInstance.value) {
          return Assessment_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Assessment {
        if (this !== Assessment_JsonCodec .lazyInstance.value) {
            return Assessment_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Assessment_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Assessment_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Assessment_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Assessment'
    public baboonTypeIdentifier() {
        return Assessment_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Assessment_JsonCodec())
    public static get instance(): Assessment_JsonCodec {
        return Assessment_JsonCodec.lazyInstance.value
    }
}

export class Assessment_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Assessment, writer: BaboonBinWriter): void {
        if (this !== Assessment_UEBACodec.lazyInstance.value) {
            Assessment_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Unassessed": BinTools.writeByte(writer, 0); break;
                case "Supported": BinTools.writeByte(writer, 1); break;
                case "Contradicted": BinTools.writeByte(writer, 2); break;
                case "Mixed": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Assessment {
        if (this !== Assessment_UEBACodec .lazyInstance.value) {
            return Assessment_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Unassessed" as Assessment;
                case 1: return "Supported" as Assessment;
                case 2: return "Contradicted" as Assessment;
                case 3: return "Mixed" as Assessment;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Assessment_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Assessment_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Assessment'
    public baboonTypeIdentifier() {
        return Assessment_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Assessment_UEBACodec())
    public static get instance(): Assessment_UEBACodec {
        return Assessment_UEBACodec.lazyInstance.value
    }
}