import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var EvidenceField;
(function (EvidenceField) {
    EvidenceField["Name"] = "Name";
    EvidenceField["ManifestPath"] = "ManifestPath";
    EvidenceField["Tag"] = "Tag";
    EvidenceField["Hostname"] = "Hostname";
    EvidenceField["ProjectPath"] = "ProjectPath";
})(EvidenceField || (EvidenceField = {}));
export const EvidenceField_values = [
    EvidenceField.Name,
    EvidenceField.ManifestPath,
    EvidenceField.Tag,
    EvidenceField.Hostname,
    EvidenceField.ProjectPath
];
export function EvidenceField_parse(s) {
    const found = EvidenceField_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown EvidenceField variant: " + s);
    }
    return found;
}
export class EvidenceField_JsonCodec {
    encode(ctx, value) {
        if (this !== EvidenceField_JsonCodec.lazyInstance.value) {
            return EvidenceField_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== EvidenceField_JsonCodec.lazyInstance.value) {
            return EvidenceField_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return EvidenceField_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return EvidenceField_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return EvidenceField_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#EvidenceField';
    baboonTypeIdentifier() {
        return EvidenceField_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new EvidenceField_JsonCodec());
    static get instance() {
        return EvidenceField_JsonCodec.lazyInstance.value;
    }
}
export class EvidenceField_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== EvidenceField_UEBACodec.lazyInstance.value) {
            EvidenceField_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "Name":
                BinTools.writeByte(writer, 0);
                break;
            case "ManifestPath":
                BinTools.writeByte(writer, 1);
                break;
            case "Tag":
                BinTools.writeByte(writer, 2);
                break;
            case "Hostname":
                BinTools.writeByte(writer, 3);
                break;
            case "ProjectPath":
                BinTools.writeByte(writer, 4);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== EvidenceField_UEBACodec.lazyInstance.value) {
            return EvidenceField_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Name";
            case 1: return "ManifestPath";
            case 2: return "Tag";
            case 3: return "Hostname";
            case 4: return "ProjectPath";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return EvidenceField_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return EvidenceField_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#EvidenceField';
    baboonTypeIdentifier() {
        return EvidenceField_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new EvidenceField_UEBACodec());
    static get instance() {
        return EvidenceField_UEBACodec.lazyInstance.value;
    }
}
