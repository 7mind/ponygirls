import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { ErrorCode_JsonCodec, ErrorCode_UEBACodec } from './ErrorCode.js';
export class Failure {
    _code;
    _message;
    _retryAfterSeconds;
    constructor(code, message, retryAfterSeconds) {
        this._code = code;
        this._message = message;
        this._retryAfterSeconds = retryAfterSeconds;
    }
    get code() {
        return this._code;
    }
    get message() {
        return this._message;
    }
    get retryAfterSeconds() {
        return this._retryAfterSeconds;
    }
    toJSON() {
        return {
            code: this._code,
            message: this._message,
            retryAfterSeconds: this._retryAfterSeconds !== undefined ? this._retryAfterSeconds : undefined
        };
    }
    with(overrides) {
        return new Failure('code' in overrides ? overrides.code : this._code, 'message' in overrides ? overrides.message : this._message, 'retryAfterSeconds' in overrides ? overrides.retryAfterSeconds : this._retryAfterSeconds);
    }
    static fromPlain(obj) {
        return new Failure(obj.code, obj.message, obj.retryAfterSeconds);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Failure.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Failure.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Failure';
    baboonTypeIdentifier() {
        return Failure.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Failure.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Failure.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Failure.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return Failure_JsonCodec.instance;
    }
    static binCodec() {
        return Failure_UEBACodec.instance;
    }
}
export class Failure_JsonCodec {
    encode(ctx, value) {
        if (this !== Failure_JsonCodec.lazyInstance.value) {
            return Failure_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "code": ErrorCode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.code),
            "message": value.message,
            "retryAfterSeconds": value.retryAfterSeconds === undefined ? null : value.retryAfterSeconds,
        };
    }
    decode(ctx, json) {
        if (this !== Failure_JsonCodec.lazyInstance.value) {
            return Failure_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Failure(ErrorCode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["code"]), obj["message"], obj["retryAfterSeconds"] === undefined || obj["retryAfterSeconds"] === null ? undefined : obj["retryAfterSeconds"] === undefined || obj["retryAfterSeconds"] === null ? undefined : BaboonJsonDecode.i32(obj["retryAfterSeconds"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Failure_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Failure_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Failure';
    baboonTypeIdentifier() {
        return Failure_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Failure_JsonCodec());
    static get instance() {
        return Failure_JsonCodec.lazyInstance.value;
    }
}
export class Failure_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Failure_UEBACodec.lazyInstance.value) {
            Failure_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                ErrorCode_UEBACodec.instance.encode(ctx, value.code, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.message);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                if (value.retryAfterSeconds === undefined) {
                    BinTools.writeByte(buffer, 0);
                }
                else {
                    BinTools.writeByte(buffer, 1);
                    BinTools.writeI32(buffer, value.retryAfterSeconds);
                }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length)))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            ErrorCode_UEBACodec.instance.encode(ctx, value.code, writer);
            BinTools.writeString(writer, value.message);
            if (value.retryAfterSeconds === undefined) {
                BinTools.writeByte(writer, 0);
            }
            else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.retryAfterSeconds);
            }
        }
    }
    decode(ctx, reader) {
        if (this !== Failure_UEBACodec.lazyInstance.value) {
            return Failure_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const code = ErrorCode_UEBACodec.instance.decode(ctx, reader);
        const message = BinTools.readString(reader);
        const retryAfterSeconds = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new Failure(code, message, retryAfterSeconds);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Failure_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Failure_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Failure';
    baboonTypeIdentifier() {
        return Failure_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Failure_UEBACodec());
    static get instance() {
        return Failure_UEBACodec.lazyInstance.value;
    }
}
