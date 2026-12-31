import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var PrincipalType;
(function (PrincipalType) {
    PrincipalType["Human"] = "Human";
    PrincipalType["Agent"] = "Agent";
})(PrincipalType || (PrincipalType = {}));
export const PrincipalType_values = [
    PrincipalType.Human,
    PrincipalType.Agent
];
export function PrincipalType_parse(s) {
    const found = PrincipalType_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown PrincipalType variant: " + s);
    }
    return found;
}
export class PrincipalType_JsonCodec {
    encode(ctx, value) {
        if (this !== PrincipalType_JsonCodec.lazyInstance.value) {
            return PrincipalType_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== PrincipalType_JsonCodec.lazyInstance.value) {
            return PrincipalType_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return PrincipalType_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return PrincipalType_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return PrincipalType_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#PrincipalType';
    baboonTypeIdentifier() {
        return PrincipalType_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new PrincipalType_JsonCodec());
    static get instance() {
        return PrincipalType_JsonCodec.lazyInstance.value;
    }
}
export class PrincipalType_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== PrincipalType_UEBACodec.lazyInstance.value) {
            PrincipalType_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "Human":
                BinTools.writeByte(writer, 0);
                break;
            case "Agent":
                BinTools.writeByte(writer, 1);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== PrincipalType_UEBACodec.lazyInstance.value) {
            return PrincipalType_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Human";
            case 1: return "Agent";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return PrincipalType_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return PrincipalType_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#PrincipalType';
    baboonTypeIdentifier() {
        return PrincipalType_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new PrincipalType_UEBACodec());
    static get instance() {
        return PrincipalType_UEBACodec.lazyInstance.value;
    }
}
