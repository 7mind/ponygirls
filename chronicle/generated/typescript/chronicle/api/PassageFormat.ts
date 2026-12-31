import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum PassageFormat {
    Unindexed = "Unindexed",
    LegacyAnnotations = "LegacyAnnotations",
    ContiguousProblems = "ContiguousProblems",
    ContextAwareProblems = "ContextAwareProblems"
}

export const PassageFormat_values: ReadonlyArray<PassageFormat> = [
    PassageFormat.Unindexed,
    PassageFormat.LegacyAnnotations,
    PassageFormat.ContiguousProblems,
    PassageFormat.ContextAwareProblems
] as const;

export function PassageFormat_parse(s: string): PassageFormat {
    const found = PassageFormat_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown PassageFormat variant: " + s);
    }
    return found;
}

export class PassageFormat_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PassageFormat): unknown {
        if (this !== PassageFormat_JsonCodec.lazyInstance.value) {
          return PassageFormat_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PassageFormat {
        if (this !== PassageFormat_JsonCodec .lazyInstance.value) {
            return PassageFormat_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return PassageFormat_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageFormat_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageFormat_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageFormat'
    public baboonTypeIdentifier() {
        return PassageFormat_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageFormat_JsonCodec())
    public static get instance(): PassageFormat_JsonCodec {
        return PassageFormat_JsonCodec.lazyInstance.value
    }
}

export class PassageFormat_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PassageFormat, writer: BaboonBinWriter): void {
        if (this !== PassageFormat_UEBACodec.lazyInstance.value) {
            PassageFormat_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Unindexed": BinTools.writeByte(writer, 0); break;
                case "LegacyAnnotations": BinTools.writeByte(writer, 1); break;
                case "ContiguousProblems": BinTools.writeByte(writer, 2); break;
                case "ContextAwareProblems": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PassageFormat {
        if (this !== PassageFormat_UEBACodec .lazyInstance.value) {
            return PassageFormat_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Unindexed" as PassageFormat;
                case 1: return "LegacyAnnotations" as PassageFormat;
                case 2: return "ContiguousProblems" as PassageFormat;
                case 3: return "ContextAwareProblems" as PassageFormat;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageFormat_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageFormat_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageFormat'
    public baboonTypeIdentifier() {
        return PassageFormat_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageFormat_UEBACodec())
    public static get instance(): PassageFormat_UEBACodec {
        return PassageFormat_UEBACodec.lazyInstance.value
    }
}