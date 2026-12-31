import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var CatalogueSort;
(function (CatalogueSort) {
    CatalogueSort["Name"] = "Name";
    CatalogueSort["CreatedAt"] = "CreatedAt";
    CatalogueSort["ExpiresAt"] = "ExpiresAt";
    CatalogueSort["TotalBytes"] = "TotalBytes";
    CatalogueSort["FileCount"] = "FileCount";
    CatalogueSort["Visibility"] = "Visibility";
    CatalogueSort["State"] = "State";
    CatalogueSort["Kind"] = "Kind";
    CatalogueSort["CreatedByUser"] = "CreatedByUser";
})(CatalogueSort || (CatalogueSort = {}));
export const CatalogueSort_values = [
    CatalogueSort.Name,
    CatalogueSort.CreatedAt,
    CatalogueSort.ExpiresAt,
    CatalogueSort.TotalBytes,
    CatalogueSort.FileCount,
    CatalogueSort.Visibility,
    CatalogueSort.State,
    CatalogueSort.Kind,
    CatalogueSort.CreatedByUser
];
export function CatalogueSort_parse(s) {
    const found = CatalogueSort_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CatalogueSort variant: " + s);
    }
    return found;
}
export class CatalogueSort_JsonCodec {
    encode(ctx, value) {
        if (this !== CatalogueSort_JsonCodec.lazyInstance.value) {
            return CatalogueSort_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== CatalogueSort_JsonCodec.lazyInstance.value) {
            return CatalogueSort_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return CatalogueSort_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CatalogueSort_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CatalogueSort_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CatalogueSort';
    baboonTypeIdentifier() {
        return CatalogueSort_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new CatalogueSort_JsonCodec());
    static get instance() {
        return CatalogueSort_JsonCodec.lazyInstance.value;
    }
}
export class CatalogueSort_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== CatalogueSort_UEBACodec.lazyInstance.value) {
            CatalogueSort_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "Name":
                BinTools.writeByte(writer, 0);
                break;
            case "CreatedAt":
                BinTools.writeByte(writer, 1);
                break;
            case "ExpiresAt":
                BinTools.writeByte(writer, 2);
                break;
            case "TotalBytes":
                BinTools.writeByte(writer, 3);
                break;
            case "FileCount":
                BinTools.writeByte(writer, 4);
                break;
            case "Visibility":
                BinTools.writeByte(writer, 5);
                break;
            case "State":
                BinTools.writeByte(writer, 6);
                break;
            case "Kind":
                BinTools.writeByte(writer, 7);
                break;
            case "CreatedByUser":
                BinTools.writeByte(writer, 8);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== CatalogueSort_UEBACodec.lazyInstance.value) {
            return CatalogueSort_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Name";
            case 1: return "CreatedAt";
            case 2: return "ExpiresAt";
            case 3: return "TotalBytes";
            case 4: return "FileCount";
            case 5: return "Visibility";
            case 6: return "State";
            case 7: return "Kind";
            case 8: return "CreatedByUser";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return CatalogueSort_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return CatalogueSort_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#CatalogueSort';
    baboonTypeIdentifier() {
        return CatalogueSort_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new CatalogueSort_UEBACodec());
    static get instance() {
        return CatalogueSort_UEBACodec.lazyInstance.value;
    }
}
