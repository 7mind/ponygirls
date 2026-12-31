import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var ArtifactState;
(function (ArtifactState) {
    ArtifactState["Uploading"] = "Uploading";
    ArtifactState["Publishing"] = "Publishing";
    ArtifactState["Ready"] = "Ready";
})(ArtifactState || (ArtifactState = {}));
export const ArtifactState_values = [
    ArtifactState.Uploading,
    ArtifactState.Publishing,
    ArtifactState.Ready
];
export function ArtifactState_parse(s) {
    const found = ArtifactState_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ArtifactState variant: " + s);
    }
    return found;
}
export class ArtifactState_JsonCodec {
    encode(ctx, value) {
        if (this !== ArtifactState_JsonCodec.lazyInstance.value) {
            return ArtifactState_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== ArtifactState_JsonCodec.lazyInstance.value) {
            return ArtifactState_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return ArtifactState_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactState_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactState_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactState';
    baboonTypeIdentifier() {
        return ArtifactState_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactState_JsonCodec());
    static get instance() {
        return ArtifactState_JsonCodec.lazyInstance.value;
    }
}
export class ArtifactState_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ArtifactState_UEBACodec.lazyInstance.value) {
            ArtifactState_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "Uploading":
                BinTools.writeByte(writer, 0);
                break;
            case "Publishing":
                BinTools.writeByte(writer, 1);
                break;
            case "Ready":
                BinTools.writeByte(writer, 2);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== ArtifactState_UEBACodec.lazyInstance.value) {
            return ArtifactState_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Uploading";
            case 1: return "Publishing";
            case 2: return "Ready";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ArtifactState_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ArtifactState_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ArtifactState';
    baboonTypeIdentifier() {
        return ArtifactState_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ArtifactState_UEBACodec());
    static get instance() {
        return ArtifactState_UEBACodec.lazyInstance.value;
    }
}
