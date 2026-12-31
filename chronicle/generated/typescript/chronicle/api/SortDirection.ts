import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum SortDirection {
    Asc = "Asc",
    Desc = "Desc"
}

export const SortDirection_values: ReadonlyArray<SortDirection> = [
    SortDirection.Asc,
    SortDirection.Desc
] as const;

export function SortDirection_parse(s: string): SortDirection {
    const found = SortDirection_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown SortDirection variant: " + s);
    }
    return found;
}

export class SortDirection_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SortDirection): unknown {
        if (this !== SortDirection_JsonCodec.lazyInstance.value) {
          return SortDirection_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SortDirection {
        if (this !== SortDirection_JsonCodec .lazyInstance.value) {
            return SortDirection_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return SortDirection_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SortDirection_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SortDirection_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SortDirection'
    public baboonTypeIdentifier() {
        return SortDirection_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SortDirection_JsonCodec())
    public static get instance(): SortDirection_JsonCodec {
        return SortDirection_JsonCodec.lazyInstance.value
    }
}

export class SortDirection_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SortDirection, writer: BaboonBinWriter): void {
        if (this !== SortDirection_UEBACodec.lazyInstance.value) {
            SortDirection_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Asc": BinTools.writeByte(writer, 0); break;
                case "Desc": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SortDirection {
        if (this !== SortDirection_UEBACodec .lazyInstance.value) {
            return SortDirection_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Asc" as SortDirection;
                case 1: return "Desc" as SortDirection;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SortDirection_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SortDirection_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SortDirection'
    public baboonTypeIdentifier() {
        return SortDirection_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SortDirection_UEBACodec())
    public static get instance(): SortDirection_UEBACodec {
        return SortDirection_UEBACodec.lazyInstance.value
    }
}