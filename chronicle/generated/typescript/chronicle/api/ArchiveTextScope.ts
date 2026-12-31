import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ArchiveTextScope {
    ExactLexical = "ExactLexical",
    BoundedCandidateSets = "BoundedCandidateSets"
}

export const ArchiveTextScope_values: ReadonlyArray<ArchiveTextScope> = [
    ArchiveTextScope.ExactLexical,
    ArchiveTextScope.BoundedCandidateSets
] as const;

export function ArchiveTextScope_parse(s: string): ArchiveTextScope {
    const found = ArchiveTextScope_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ArchiveTextScope variant: " + s);
    }
    return found;
}

export class ArchiveTextScope_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveTextScope): unknown {
        if (this !== ArchiveTextScope_JsonCodec.lazyInstance.value) {
          return ArchiveTextScope_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveTextScope {
        if (this !== ArchiveTextScope_JsonCodec .lazyInstance.value) {
            return ArchiveTextScope_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ArchiveTextScope_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveTextScope_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveTextScope_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveTextScope'
    public baboonTypeIdentifier() {
        return ArchiveTextScope_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveTextScope_JsonCodec())
    public static get instance(): ArchiveTextScope_JsonCodec {
        return ArchiveTextScope_JsonCodec.lazyInstance.value
    }
}

export class ArchiveTextScope_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveTextScope, writer: BaboonBinWriter): void {
        if (this !== ArchiveTextScope_UEBACodec.lazyInstance.value) {
            ArchiveTextScope_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "ExactLexical": BinTools.writeByte(writer, 0); break;
                case "BoundedCandidateSets": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveTextScope {
        if (this !== ArchiveTextScope_UEBACodec .lazyInstance.value) {
            return ArchiveTextScope_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "ExactLexical" as ArchiveTextScope;
                case 1: return "BoundedCandidateSets" as ArchiveTextScope;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveTextScope_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveTextScope_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveTextScope'
    public baboonTypeIdentifier() {
        return ArchiveTextScope_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveTextScope_UEBACodec())
    public static get instance(): ArchiveTextScope_UEBACodec {
        return ArchiveTextScope_UEBACodec.lazyInstance.value
    }
}