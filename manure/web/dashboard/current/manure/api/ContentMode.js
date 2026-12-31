import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var ContentMode;
(function (ContentMode) {
    ContentMode["Subdomain"] = "Subdomain";
    ContentMode["Path"] = "Path";
})(ContentMode || (ContentMode = {}));
export const ContentMode_values = [
    ContentMode.Subdomain,
    ContentMode.Path
];
export function ContentMode_parse(s) {
    const found = ContentMode_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ContentMode variant: " + s);
    }
    return found;
}
export class ContentMode_JsonCodec {
    encode(ctx, value) {
        if (this !== ContentMode_JsonCodec.lazyInstance.value) {
            return ContentMode_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== ContentMode_JsonCodec.lazyInstance.value) {
            return ContentMode_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return ContentMode_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ContentMode_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ContentMode_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ContentMode';
    baboonTypeIdentifier() {
        return ContentMode_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ContentMode_JsonCodec());
    static get instance() {
        return ContentMode_JsonCodec.lazyInstance.value;
    }
}
export class ContentMode_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ContentMode_UEBACodec.lazyInstance.value) {
            ContentMode_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "Subdomain":
                BinTools.writeByte(writer, 0);
                break;
            case "Path":
                BinTools.writeByte(writer, 1);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== ContentMode_UEBACodec.lazyInstance.value) {
            return ContentMode_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Subdomain";
            case 1: return "Path";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ContentMode_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ContentMode_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ContentMode';
    baboonTypeIdentifier() {
        return ContentMode_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ContentMode_UEBACodec());
    static get instance() {
        return ContentMode_UEBACodec.lazyInstance.value;
    }
}
