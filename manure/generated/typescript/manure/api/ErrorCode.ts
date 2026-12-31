import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ErrorCode {
    BadEnvelope = "BadEnvelope",
    InvalidPath = "InvalidPath",
    InvalidManifest = "InvalidManifest",
    InvalidRange = "InvalidRange",
    InvalidTtl = "InvalidTtl",
    InvalidVisibility = "InvalidVisibility",
    BadHost = "BadHost",
    AmbiguousCredentials = "AmbiguousCredentials",
    Unauthorized = "Unauthorized",
    PasswordRequired = "PasswordRequired",
    PasswordInvalid = "PasswordInvalid",
    GrantRequired = "GrantRequired",
    GrantInvalid = "GrantInvalid",
    GrantExpired = "GrantExpired",
    SessionNotOwned = "SessionNotOwned",
    Forbidden = "Forbidden",
    TlsRequired = "TlsRequired",
    NotFound = "NotFound",
    DashboardDisabled = "DashboardDisabled",
    ChunkConflict = "ChunkConflict",
    StateConflict = "StateConflict",
    HashMismatch = "HashMismatch",
    IncompleteUpload = "IncompleteUpload",
    Expired = "Expired",
    TooLarge = "TooLarge",
    QuotaExceeded = "QuotaExceeded",
    SessionLimit = "SessionLimit",
    RateLimited = "RateLimited",
    Unavailable = "Unavailable",
    UnsupportedVersion = "UnsupportedVersion",
    SearchUnavailable = "SearchUnavailable",
    SearchNotReady = "SearchNotReady",
    NotEditable = "NotEditable"
}

export const ErrorCode_values: ReadonlyArray<ErrorCode> = [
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
] as const;

export function ErrorCode_parse(s: string): ErrorCode {
    const found = ErrorCode_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ErrorCode variant: " + s);
    }
    return found;
}

export class ErrorCode_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ErrorCode): unknown {
        if (this !== ErrorCode_JsonCodec.lazyInstance.value) {
          return ErrorCode_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ErrorCode {
        if (this !== ErrorCode_JsonCodec .lazyInstance.value) {
            return ErrorCode_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ErrorCode_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ErrorCode_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ErrorCode_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ErrorCode'
    public baboonTypeIdentifier() {
        return ErrorCode_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ErrorCode_JsonCodec())
    public static get instance(): ErrorCode_JsonCodec {
        return ErrorCode_JsonCodec.lazyInstance.value
    }
}

export class ErrorCode_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ErrorCode, writer: BaboonBinWriter): void {
        if (this !== ErrorCode_UEBACodec.lazyInstance.value) {
            ErrorCode_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "BadEnvelope": BinTools.writeByte(writer, 0); break;
                case "InvalidPath": BinTools.writeByte(writer, 1); break;
                case "InvalidManifest": BinTools.writeByte(writer, 2); break;
                case "InvalidRange": BinTools.writeByte(writer, 3); break;
                case "InvalidTtl": BinTools.writeByte(writer, 4); break;
                case "InvalidVisibility": BinTools.writeByte(writer, 5); break;
                case "BadHost": BinTools.writeByte(writer, 6); break;
                case "AmbiguousCredentials": BinTools.writeByte(writer, 7); break;
                case "Unauthorized": BinTools.writeByte(writer, 8); break;
                case "PasswordRequired": BinTools.writeByte(writer, 9); break;
                case "PasswordInvalid": BinTools.writeByte(writer, 10); break;
                case "GrantRequired": BinTools.writeByte(writer, 11); break;
                case "GrantInvalid": BinTools.writeByte(writer, 12); break;
                case "GrantExpired": BinTools.writeByte(writer, 13); break;
                case "SessionNotOwned": BinTools.writeByte(writer, 14); break;
                case "Forbidden": BinTools.writeByte(writer, 15); break;
                case "TlsRequired": BinTools.writeByte(writer, 16); break;
                case "NotFound": BinTools.writeByte(writer, 17); break;
                case "DashboardDisabled": BinTools.writeByte(writer, 18); break;
                case "ChunkConflict": BinTools.writeByte(writer, 19); break;
                case "StateConflict": BinTools.writeByte(writer, 20); break;
                case "HashMismatch": BinTools.writeByte(writer, 21); break;
                case "IncompleteUpload": BinTools.writeByte(writer, 22); break;
                case "Expired": BinTools.writeByte(writer, 23); break;
                case "TooLarge": BinTools.writeByte(writer, 24); break;
                case "QuotaExceeded": BinTools.writeByte(writer, 25); break;
                case "SessionLimit": BinTools.writeByte(writer, 26); break;
                case "RateLimited": BinTools.writeByte(writer, 27); break;
                case "Unavailable": BinTools.writeByte(writer, 28); break;
                case "UnsupportedVersion": BinTools.writeByte(writer, 29); break;
                case "SearchUnavailable": BinTools.writeByte(writer, 30); break;
                case "SearchNotReady": BinTools.writeByte(writer, 31); break;
                case "NotEditable": BinTools.writeByte(writer, 32); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ErrorCode {
        if (this !== ErrorCode_UEBACodec .lazyInstance.value) {
            return ErrorCode_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "BadEnvelope" as ErrorCode;
                case 1: return "InvalidPath" as ErrorCode;
                case 2: return "InvalidManifest" as ErrorCode;
                case 3: return "InvalidRange" as ErrorCode;
                case 4: return "InvalidTtl" as ErrorCode;
                case 5: return "InvalidVisibility" as ErrorCode;
                case 6: return "BadHost" as ErrorCode;
                case 7: return "AmbiguousCredentials" as ErrorCode;
                case 8: return "Unauthorized" as ErrorCode;
                case 9: return "PasswordRequired" as ErrorCode;
                case 10: return "PasswordInvalid" as ErrorCode;
                case 11: return "GrantRequired" as ErrorCode;
                case 12: return "GrantInvalid" as ErrorCode;
                case 13: return "GrantExpired" as ErrorCode;
                case 14: return "SessionNotOwned" as ErrorCode;
                case 15: return "Forbidden" as ErrorCode;
                case 16: return "TlsRequired" as ErrorCode;
                case 17: return "NotFound" as ErrorCode;
                case 18: return "DashboardDisabled" as ErrorCode;
                case 19: return "ChunkConflict" as ErrorCode;
                case 20: return "StateConflict" as ErrorCode;
                case 21: return "HashMismatch" as ErrorCode;
                case 22: return "IncompleteUpload" as ErrorCode;
                case 23: return "Expired" as ErrorCode;
                case 24: return "TooLarge" as ErrorCode;
                case 25: return "QuotaExceeded" as ErrorCode;
                case 26: return "SessionLimit" as ErrorCode;
                case 27: return "RateLimited" as ErrorCode;
                case 28: return "Unavailable" as ErrorCode;
                case 29: return "UnsupportedVersion" as ErrorCode;
                case 30: return "SearchUnavailable" as ErrorCode;
                case 31: return "SearchNotReady" as ErrorCode;
                case 32: return "NotEditable" as ErrorCode;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ErrorCode_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ErrorCode_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ErrorCode'
    public baboonTypeIdentifier() {
        return ErrorCode_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ErrorCode_UEBACodec())
    public static get instance(): ErrorCode_UEBACodec {
        return ErrorCode_UEBACodec.lazyInstance.value
    }
}