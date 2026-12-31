import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ForgeKind {
    Github = "Github",
    Gitlab = "Gitlab"
}

export const ForgeKind_values: ReadonlyArray<ForgeKind> = [
    ForgeKind.Github,
    ForgeKind.Gitlab
] as const;

export function ForgeKind_parse(s: string): ForgeKind {
    const found = ForgeKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ForgeKind variant: " + s);
    }
    return found;
}

export class ForgeKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ForgeKind): unknown {
        if (this !== ForgeKind_JsonCodec.lazyInstance.value) {
          return ForgeKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ForgeKind {
        if (this !== ForgeKind_JsonCodec .lazyInstance.value) {
            return ForgeKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ForgeKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ForgeKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return ForgeKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#ForgeKind'
    public baboonTypeIdentifier() {
        return ForgeKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ForgeKind_JsonCodec())
    public static get instance(): ForgeKind_JsonCodec {
        return ForgeKind_JsonCodec.lazyInstance.value
    }
}

export class ForgeKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ForgeKind, writer: BaboonBinWriter): void {
        if (this !== ForgeKind_UEBACodec.lazyInstance.value) {
            ForgeKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Github": BinTools.writeByte(writer, 0); break;
                case "Gitlab": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ForgeKind {
        if (this !== ForgeKind_UEBACodec .lazyInstance.value) {
            return ForgeKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Github" as ForgeKind;
                case 1: return "Gitlab" as ForgeKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return ForgeKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return ForgeKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#ForgeKind'
    public baboonTypeIdentifier() {
        return ForgeKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ForgeKind_UEBACodec())
    public static get instance(): ForgeKind_UEBACodec {
        return ForgeKind_UEBACodec.lazyInstance.value
    }
}