import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CatalogueSort {
    Name = "Name",
    CreatedAt = "CreatedAt",
    ExpiresAt = "ExpiresAt",
    TotalBytes = "TotalBytes",
    FileCount = "FileCount",
    Visibility = "Visibility",
    State = "State",
    Kind = "Kind",
    CreatedByUser = "CreatedByUser"
}

export const CatalogueSort_values: ReadonlyArray<CatalogueSort> = [
    CatalogueSort.Name,
    CatalogueSort.CreatedAt,
    CatalogueSort.ExpiresAt,
    CatalogueSort.TotalBytes,
    CatalogueSort.FileCount,
    CatalogueSort.Visibility,
    CatalogueSort.State,
    CatalogueSort.Kind,
    CatalogueSort.CreatedByUser
] as const;

export function CatalogueSort_parse(s: string): CatalogueSort {
    const found = CatalogueSort_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CatalogueSort variant: " + s);
    }
    return found;
}

export class CatalogueSort_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CatalogueSort): unknown {
        if (this !== CatalogueSort_JsonCodec.lazyInstance.value) {
          return CatalogueSort_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CatalogueSort {
        if (this !== CatalogueSort_JsonCodec .lazyInstance.value) {
            return CatalogueSort_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CatalogueSort_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return CatalogueSort_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return CatalogueSort_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#CatalogueSort'
    public baboonTypeIdentifier() {
        return CatalogueSort_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CatalogueSort_JsonCodec())
    public static get instance(): CatalogueSort_JsonCodec {
        return CatalogueSort_JsonCodec.lazyInstance.value
    }
}

export class CatalogueSort_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CatalogueSort, writer: BaboonBinWriter): void {
        if (this !== CatalogueSort_UEBACodec.lazyInstance.value) {
            CatalogueSort_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Name": BinTools.writeByte(writer, 0); break;
                case "CreatedAt": BinTools.writeByte(writer, 1); break;
                case "ExpiresAt": BinTools.writeByte(writer, 2); break;
                case "TotalBytes": BinTools.writeByte(writer, 3); break;
                case "FileCount": BinTools.writeByte(writer, 4); break;
                case "Visibility": BinTools.writeByte(writer, 5); break;
                case "State": BinTools.writeByte(writer, 6); break;
                case "Kind": BinTools.writeByte(writer, 7); break;
                case "CreatedByUser": BinTools.writeByte(writer, 8); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CatalogueSort {
        if (this !== CatalogueSort_UEBACodec .lazyInstance.value) {
            return CatalogueSort_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Name" as CatalogueSort;
                case 1: return "CreatedAt" as CatalogueSort;
                case 2: return "ExpiresAt" as CatalogueSort;
                case 3: return "TotalBytes" as CatalogueSort;
                case 4: return "FileCount" as CatalogueSort;
                case 5: return "Visibility" as CatalogueSort;
                case 6: return "State" as CatalogueSort;
                case 7: return "Kind" as CatalogueSort;
                case 8: return "CreatedByUser" as CatalogueSort;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return CatalogueSort_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return CatalogueSort_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#CatalogueSort'
    public baboonTypeIdentifier() {
        return CatalogueSort_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CatalogueSort_UEBACodec())
    public static get instance(): CatalogueSort_UEBACodec {
        return CatalogueSort_UEBACodec.lazyInstance.value
    }
}