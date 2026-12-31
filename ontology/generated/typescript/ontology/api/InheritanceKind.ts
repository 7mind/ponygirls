import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum InheritanceKind {
    Fork = "Fork",
    Import = "Import"
}

export const InheritanceKind_values: ReadonlyArray<InheritanceKind> = [
    InheritanceKind.Fork,
    InheritanceKind.Import
] as const;

export function InheritanceKind_parse(s: string): InheritanceKind {
    const found = InheritanceKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown InheritanceKind variant: " + s);
    }
    return found;
}

export class InheritanceKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceKind): unknown {
        if (this !== InheritanceKind_JsonCodec.lazyInstance.value) {
          return InheritanceKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InheritanceKind {
        if (this !== InheritanceKind_JsonCodec .lazyInstance.value) {
            return InheritanceKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return InheritanceKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#InheritanceKind'
    public baboonTypeIdentifier() {
        return InheritanceKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceKind_JsonCodec())
    public static get instance(): InheritanceKind_JsonCodec {
        return InheritanceKind_JsonCodec.lazyInstance.value
    }
}

export class InheritanceKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InheritanceKind, writer: BaboonBinWriter): void {
        if (this !== InheritanceKind_UEBACodec.lazyInstance.value) {
            InheritanceKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Fork": BinTools.writeByte(writer, 0); break;
                case "Import": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InheritanceKind {
        if (this !== InheritanceKind_UEBACodec .lazyInstance.value) {
            return InheritanceKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Fork" as InheritanceKind;
                case 1: return "Import" as InheritanceKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InheritanceKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InheritanceKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#InheritanceKind'
    public baboonTypeIdentifier() {
        return InheritanceKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InheritanceKind_UEBACodec())
    public static get instance(): InheritanceKind_UEBACodec {
        return InheritanceKind_UEBACodec.lazyInstance.value
    }
}