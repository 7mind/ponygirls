import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ArchiveMatchKind {
    Literal = "Literal",
    Semantic = "Semantic"
}

export const ArchiveMatchKind_values: ReadonlyArray<ArchiveMatchKind> = [
    ArchiveMatchKind.Literal,
    ArchiveMatchKind.Semantic
] as const;

export function ArchiveMatchKind_parse(s: string): ArchiveMatchKind {
    const found = ArchiveMatchKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ArchiveMatchKind variant: " + s);
    }
    return found;
}

export class ArchiveMatchKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveMatchKind): unknown {
        if (this !== ArchiveMatchKind_JsonCodec.lazyInstance.value) {
          return ArchiveMatchKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveMatchKind {
        if (this !== ArchiveMatchKind_JsonCodec .lazyInstance.value) {
            return ArchiveMatchKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ArchiveMatchKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveMatchKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveMatchKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveMatchKind'
    public baboonTypeIdentifier() {
        return ArchiveMatchKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveMatchKind_JsonCodec())
    public static get instance(): ArchiveMatchKind_JsonCodec {
        return ArchiveMatchKind_JsonCodec.lazyInstance.value
    }
}

export class ArchiveMatchKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveMatchKind, writer: BaboonBinWriter): void {
        if (this !== ArchiveMatchKind_UEBACodec.lazyInstance.value) {
            ArchiveMatchKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Literal": BinTools.writeByte(writer, 0); break;
                case "Semantic": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveMatchKind {
        if (this !== ArchiveMatchKind_UEBACodec .lazyInstance.value) {
            return ArchiveMatchKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Literal" as ArchiveMatchKind;
                case 1: return "Semantic" as ArchiveMatchKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveMatchKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveMatchKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveMatchKind'
    public baboonTypeIdentifier() {
        return ArchiveMatchKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveMatchKind_UEBACodec())
    public static get instance(): ArchiveMatchKind_UEBACodec {
        return ArchiveMatchKind_UEBACodec.lazyInstance.value
    }
}