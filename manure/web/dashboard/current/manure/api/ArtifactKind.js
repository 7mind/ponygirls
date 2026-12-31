import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var ArtifactKind;
(function (ArtifactKind) {
    ArtifactKind["File"] = "File";
    ArtifactKind["Directory"] = "Directory";
})(ArtifactKind || (ArtifactKind = {}));
export const ArtifactKind_values = [
    ArtifactKind.File,
    ArtifactKind.Directory
];
export function ArtifactKind_parse(s) {
    const found = ArtifactKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ArtifactKind variant: " + s);
    }
    return found;
}
export class ArtifactKind_JsonCodec {
    encode(ctx, value) {
        if (this !== ArtifactKind_JsonCodec.lazyInstance.value) {
            return ArtifactKind_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== ArtifactKind_JsonCodec.lazyInstance.value) {
            return ArtifactKind_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return ArtifactKind_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactKind_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactKind_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactKind';
    baboonTypeIdentifier() {
        return ArtifactKind_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactKind_JsonCodec());
    static get instance() {
        return ArtifactKind_JsonCodec.lazyInstance.value;
    }
}
export class ArtifactKind_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ArtifactKind_UEBACodec.lazyInstance.value) {
            ArtifactKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "File":
                BinTools.writeByte(writer, 0);
                break;
            case "Directory":
                BinTools.writeByte(writer, 1);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== ArtifactKind_UEBACodec.lazyInstance.value) {
            return ArtifactKind_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "File";
            case 1: return "Directory";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactKind_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactKind_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactKind';
    baboonTypeIdentifier() {
        return ArtifactKind_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactKind_UEBACodec());
    static get instance() {
        return ArtifactKind_UEBACodec.lazyInstance.value;
    }
}
