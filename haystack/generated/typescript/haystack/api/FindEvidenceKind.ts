import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum FindEvidenceKind {
    Words = "Words",
    Meaning = "Meaning"
}

export const FindEvidenceKind_values: ReadonlyArray<FindEvidenceKind> = [
    FindEvidenceKind.Words,
    FindEvidenceKind.Meaning
] as const;

export function FindEvidenceKind_parse(s: string): FindEvidenceKind {
    const found = FindEvidenceKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown FindEvidenceKind variant: " + s);
    }
    return found;
}

export class FindEvidenceKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindEvidenceKind): unknown {
        if (this !== FindEvidenceKind_JsonCodec.lazyInstance.value) {
          return FindEvidenceKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindEvidenceKind {
        if (this !== FindEvidenceKind_JsonCodec .lazyInstance.value) {
            return FindEvidenceKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return FindEvidenceKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindEvidenceKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindEvidenceKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindEvidenceKind'
    public baboonTypeIdentifier() {
        return FindEvidenceKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindEvidenceKind_JsonCodec())
    public static get instance(): FindEvidenceKind_JsonCodec {
        return FindEvidenceKind_JsonCodec.lazyInstance.value
    }
}

export class FindEvidenceKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: FindEvidenceKind, writer: BaboonBinWriter): void {
        if (this !== FindEvidenceKind_UEBACodec.lazyInstance.value) {
            FindEvidenceKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Words": BinTools.writeByte(writer, 0); break;
                case "Meaning": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): FindEvidenceKind {
        if (this !== FindEvidenceKind_UEBACodec .lazyInstance.value) {
            return FindEvidenceKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Words" as FindEvidenceKind;
                case 1: return "Meaning" as FindEvidenceKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindEvidenceKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindEvidenceKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindEvidenceKind'
    public baboonTypeIdentifier() {
        return FindEvidenceKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindEvidenceKind_UEBACodec())
    public static get instance(): FindEvidenceKind_UEBACodec {
        return FindEvidenceKind_UEBACodec.lazyInstance.value
    }
}