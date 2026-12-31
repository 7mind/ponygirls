import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Visibility {
    Internal = "Internal",
    External = "External",
    Public = "Public"
}

export const Visibility_values: ReadonlyArray<Visibility> = [
    Visibility.Internal,
    Visibility.External,
    Visibility.Public
] as const;

export function Visibility_parse(s: string): Visibility {
    const found = Visibility_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Visibility variant: " + s);
    }
    return found;
}

export class Visibility_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Visibility): unknown {
        if (this !== Visibility_JsonCodec.lazyInstance.value) {
          return Visibility_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Visibility {
        if (this !== Visibility_JsonCodec .lazyInstance.value) {
            return Visibility_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Visibility_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Visibility_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Visibility_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Visibility'
    public baboonTypeIdentifier() {
        return Visibility_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Visibility_JsonCodec())
    public static get instance(): Visibility_JsonCodec {
        return Visibility_JsonCodec.lazyInstance.value
    }
}

export class Visibility_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Visibility, writer: BaboonBinWriter): void {
        if (this !== Visibility_UEBACodec.lazyInstance.value) {
            Visibility_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Internal": BinTools.writeByte(writer, 0); break;
                case "External": BinTools.writeByte(writer, 1); break;
                case "Public": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Visibility {
        if (this !== Visibility_UEBACodec .lazyInstance.value) {
            return Visibility_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Internal" as Visibility;
                case 1: return "External" as Visibility;
                case 2: return "Public" as Visibility;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Visibility_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Visibility_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Visibility'
    public baboonTypeIdentifier() {
        return Visibility_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Visibility_UEBACodec())
    public static get instance(): Visibility_UEBACodec {
        return Visibility_UEBACodec.lazyInstance.value
    }
}