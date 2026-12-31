import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var SortDirection;
(function (SortDirection) {
    SortDirection["Asc"] = "Asc";
    SortDirection["Desc"] = "Desc";
})(SortDirection || (SortDirection = {}));
export const SortDirection_values = [
    SortDirection.Asc,
    SortDirection.Desc
];
export function SortDirection_parse(s) {
    const found = SortDirection_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown SortDirection variant: " + s);
    }
    return found;
}
export class SortDirection_JsonCodec {
    encode(ctx, value) {
        if (this !== SortDirection_JsonCodec.lazyInstance.value) {
            return SortDirection_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== SortDirection_JsonCodec.lazyInstance.value) {
            return SortDirection_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return SortDirection_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SortDirection_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SortDirection_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SortDirection';
    baboonTypeIdentifier() {
        return SortDirection_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SortDirection_JsonCodec());
    static get instance() {
        return SortDirection_JsonCodec.lazyInstance.value;
    }
}
export class SortDirection_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== SortDirection_UEBACodec.lazyInstance.value) {
            SortDirection_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "Asc":
                BinTools.writeByte(writer, 0);
                break;
            case "Desc":
                BinTools.writeByte(writer, 1);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== SortDirection_UEBACodec.lazyInstance.value) {
            return SortDirection_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Asc";
            case 1: return "Desc";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return SortDirection_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return SortDirection_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#SortDirection';
    baboonTypeIdentifier() {
        return SortDirection_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new SortDirection_UEBACodec());
    static get instance() {
        return SortDirection_UEBACodec.lazyInstance.value;
    }
}
