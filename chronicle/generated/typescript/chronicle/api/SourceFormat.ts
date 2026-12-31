import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum SourceFormat {
    Claude = "Claude",
    Codex = "Codex",
    Pi = "Pi",
    Historian = "Historian",
    AntigravityCli = "AntigravityCli"
}

export const SourceFormat_values: ReadonlyArray<SourceFormat> = [
    SourceFormat.Claude,
    SourceFormat.Codex,
    SourceFormat.Pi,
    SourceFormat.Historian,
    SourceFormat.AntigravityCli
] as const;

export function SourceFormat_parse(s: string): SourceFormat {
    const found = SourceFormat_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown SourceFormat variant: " + s);
    }
    return found;
}

export class SourceFormat_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SourceFormat): unknown {
        if (this !== SourceFormat_JsonCodec.lazyInstance.value) {
          return SourceFormat_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SourceFormat {
        if (this !== SourceFormat_JsonCodec .lazyInstance.value) {
            return SourceFormat_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return SourceFormat_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SourceFormat_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SourceFormat_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SourceFormat'
    public baboonTypeIdentifier() {
        return SourceFormat_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceFormat_JsonCodec())
    public static get instance(): SourceFormat_JsonCodec {
        return SourceFormat_JsonCodec.lazyInstance.value
    }
}

export class SourceFormat_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SourceFormat, writer: BaboonBinWriter): void {
        if (this !== SourceFormat_UEBACodec.lazyInstance.value) {
            SourceFormat_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Claude": BinTools.writeByte(writer, 0); break;
                case "Codex": BinTools.writeByte(writer, 1); break;
                case "Pi": BinTools.writeByte(writer, 2); break;
                case "Historian": BinTools.writeByte(writer, 3); break;
                case "AntigravityCli": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SourceFormat {
        if (this !== SourceFormat_UEBACodec .lazyInstance.value) {
            return SourceFormat_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Claude" as SourceFormat;
                case 1: return "Codex" as SourceFormat;
                case 2: return "Pi" as SourceFormat;
                case 3: return "Historian" as SourceFormat;
                case 4: return "AntigravityCli" as SourceFormat;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SourceFormat_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SourceFormat_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SourceFormat'
    public baboonTypeIdentifier() {
        return SourceFormat_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceFormat_UEBACodec())
    public static get instance(): SourceFormat_UEBACodec {
        return SourceFormat_UEBACodec.lazyInstance.value
    }
}