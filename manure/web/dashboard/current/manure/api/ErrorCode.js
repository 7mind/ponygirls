import { BaboonDecoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
export var ErrorCode;
(function (ErrorCode) {
    ErrorCode["BadEnvelope"] = "BadEnvelope";
    ErrorCode["InvalidPath"] = "InvalidPath";
    ErrorCode["InvalidManifest"] = "InvalidManifest";
    ErrorCode["InvalidRange"] = "InvalidRange";
    ErrorCode["InvalidTtl"] = "InvalidTtl";
    ErrorCode["InvalidVisibility"] = "InvalidVisibility";
    ErrorCode["BadHost"] = "BadHost";
    ErrorCode["AmbiguousCredentials"] = "AmbiguousCredentials";
    ErrorCode["Unauthorized"] = "Unauthorized";
    ErrorCode["PasswordRequired"] = "PasswordRequired";
    ErrorCode["PasswordInvalid"] = "PasswordInvalid";
    ErrorCode["GrantRequired"] = "GrantRequired";
    ErrorCode["GrantInvalid"] = "GrantInvalid";
    ErrorCode["GrantExpired"] = "GrantExpired";
    ErrorCode["SessionNotOwned"] = "SessionNotOwned";
    ErrorCode["Forbidden"] = "Forbidden";
    ErrorCode["TlsRequired"] = "TlsRequired";
    ErrorCode["NotFound"] = "NotFound";
    ErrorCode["DashboardDisabled"] = "DashboardDisabled";
    ErrorCode["ChunkConflict"] = "ChunkConflict";
    ErrorCode["StateConflict"] = "StateConflict";
    ErrorCode["HashMismatch"] = "HashMismatch";
    ErrorCode["IncompleteUpload"] = "IncompleteUpload";
    ErrorCode["Expired"] = "Expired";
    ErrorCode["TooLarge"] = "TooLarge";
    ErrorCode["QuotaExceeded"] = "QuotaExceeded";
    ErrorCode["SessionLimit"] = "SessionLimit";
    ErrorCode["RateLimited"] = "RateLimited";
    ErrorCode["Unavailable"] = "Unavailable";
    ErrorCode["UnsupportedVersion"] = "UnsupportedVersion";
    ErrorCode["SearchUnavailable"] = "SearchUnavailable";
    ErrorCode["SearchNotReady"] = "SearchNotReady";
    ErrorCode["NotEditable"] = "NotEditable";
})(ErrorCode || (ErrorCode = {}));
export const ErrorCode_values = [
    ErrorCode.BadEnvelope,
    ErrorCode.InvalidPath,
    ErrorCode.InvalidManifest,
    ErrorCode.InvalidRange,
    ErrorCode.InvalidTtl,
    ErrorCode.InvalidVisibility,
    ErrorCode.BadHost,
    ErrorCode.AmbiguousCredentials,
    ErrorCode.Unauthorized,
    ErrorCode.PasswordRequired,
    ErrorCode.PasswordInvalid,
    ErrorCode.GrantRequired,
    ErrorCode.GrantInvalid,
    ErrorCode.GrantExpired,
    ErrorCode.SessionNotOwned,
    ErrorCode.Forbidden,
    ErrorCode.TlsRequired,
    ErrorCode.NotFound,
    ErrorCode.DashboardDisabled,
    ErrorCode.ChunkConflict,
    ErrorCode.StateConflict,
    ErrorCode.HashMismatch,
    ErrorCode.IncompleteUpload,
    ErrorCode.Expired,
    ErrorCode.TooLarge,
    ErrorCode.QuotaExceeded,
    ErrorCode.SessionLimit,
    ErrorCode.RateLimited,
    ErrorCode.Unavailable,
    ErrorCode.UnsupportedVersion,
    ErrorCode.SearchUnavailable,
    ErrorCode.SearchNotReady,
    ErrorCode.NotEditable
];
export function ErrorCode_parse(s) {
    const found = ErrorCode_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ErrorCode variant: " + s);
    }
    return found;
}
export class ErrorCode_JsonCodec {
    encode(ctx, value) {
        if (this !== ErrorCode_JsonCodec.lazyInstance.value) {
            return ErrorCode_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return value;
    }
    decode(ctx, json) {
        if (this !== ErrorCode_JsonCodec.lazyInstance.value) {
            return ErrorCode_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        return ErrorCode_parse(json);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ErrorCode_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ErrorCode_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ErrorCode';
    baboonTypeIdentifier() {
        return ErrorCode_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ErrorCode_JsonCodec());
    static get instance() {
        return ErrorCode_JsonCodec.lazyInstance.value;
    }
}
export class ErrorCode_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== ErrorCode_UEBACodec.lazyInstance.value) {
            ErrorCode_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        switch (value) {
            case "BadEnvelope":
                BinTools.writeByte(writer, 0);
                break;
            case "InvalidPath":
                BinTools.writeByte(writer, 1);
                break;
            case "InvalidManifest":
                BinTools.writeByte(writer, 2);
                break;
            case "InvalidRange":
                BinTools.writeByte(writer, 3);
                break;
            case "InvalidTtl":
                BinTools.writeByte(writer, 4);
                break;
            case "InvalidVisibility":
                BinTools.writeByte(writer, 5);
                break;
            case "BadHost":
                BinTools.writeByte(writer, 6);
                break;
            case "AmbiguousCredentials":
                BinTools.writeByte(writer, 7);
                break;
            case "Unauthorized":
                BinTools.writeByte(writer, 8);
                break;
            case "PasswordRequired":
                BinTools.writeByte(writer, 9);
                break;
            case "PasswordInvalid":
                BinTools.writeByte(writer, 10);
                break;
            case "GrantRequired":
                BinTools.writeByte(writer, 11);
                break;
            case "GrantInvalid":
                BinTools.writeByte(writer, 12);
                break;
            case "GrantExpired":
                BinTools.writeByte(writer, 13);
                break;
            case "SessionNotOwned":
                BinTools.writeByte(writer, 14);
                break;
            case "Forbidden":
                BinTools.writeByte(writer, 15);
                break;
            case "TlsRequired":
                BinTools.writeByte(writer, 16);
                break;
            case "NotFound":
                BinTools.writeByte(writer, 17);
                break;
            case "DashboardDisabled":
                BinTools.writeByte(writer, 18);
                break;
            case "ChunkConflict":
                BinTools.writeByte(writer, 19);
                break;
            case "StateConflict":
                BinTools.writeByte(writer, 20);
                break;
            case "HashMismatch":
                BinTools.writeByte(writer, 21);
                break;
            case "IncompleteUpload":
                BinTools.writeByte(writer, 22);
                break;
            case "Expired":
                BinTools.writeByte(writer, 23);
                break;
            case "TooLarge":
                BinTools.writeByte(writer, 24);
                break;
            case "QuotaExceeded":
                BinTools.writeByte(writer, 25);
                break;
            case "SessionLimit":
                BinTools.writeByte(writer, 26);
                break;
            case "RateLimited":
                BinTools.writeByte(writer, 27);
                break;
            case "Unavailable":
                BinTools.writeByte(writer, 28);
                break;
            case "UnsupportedVersion":
                BinTools.writeByte(writer, 29);
                break;
            case "SearchUnavailable":
                BinTools.writeByte(writer, 30);
                break;
            case "SearchNotReady":
                BinTools.writeByte(writer, 31);
                break;
            case "NotEditable":
                BinTools.writeByte(writer, 32);
                break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    decode(ctx, reader) {
        if (this !== ErrorCode_UEBACodec.lazyInstance.value) {
            return ErrorCode_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "BadEnvelope";
            case 1: return "InvalidPath";
            case 2: return "InvalidManifest";
            case 3: return "InvalidRange";
            case 4: return "InvalidTtl";
            case 5: return "InvalidVisibility";
            case 6: return "BadHost";
            case 7: return "AmbiguousCredentials";
            case 8: return "Unauthorized";
            case 9: return "PasswordRequired";
            case 10: return "PasswordInvalid";
            case 11: return "GrantRequired";
            case 12: return "GrantInvalid";
            case 13: return "GrantExpired";
            case 14: return "SessionNotOwned";
            case 15: return "Forbidden";
            case 16: return "TlsRequired";
            case 17: return "NotFound";
            case 18: return "DashboardDisabled";
            case 19: return "ChunkConflict";
            case 20: return "StateConflict";
            case 21: return "HashMismatch";
            case 22: return "IncompleteUpload";
            case 23: return "Expired";
            case 24: return "TooLarge";
            case 25: return "QuotaExceeded";
            case 26: return "SessionLimit";
            case 27: return "RateLimited";
            case 28: return "Unavailable";
            case 29: return "UnsupportedVersion";
            case 30: return "SearchUnavailable";
            case 31: return "SearchNotReady";
            case 32: return "NotEditable";
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return ErrorCode_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return ErrorCode_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#ErrorCode';
    baboonTypeIdentifier() {
        return ErrorCode_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new ErrorCode_UEBACodec());
    static get instance() {
        return ErrorCode_UEBACodec.lazyInstance.value;
    }
}
