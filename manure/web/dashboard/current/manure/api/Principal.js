import { BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy } from '../../BaboonSharedRuntime.js';
import { PrincipalType_JsonCodec, PrincipalType_UEBACodec } from './PrincipalType.js';
export class Principal {
    _userId;
    _tokenId;
    _principalType;
    constructor(userId, tokenId, principalType) {
        this._userId = userId;
        this._tokenId = tokenId;
        this._principalType = principalType;
    }
    get userId() {
        return this._userId;
    }
    get tokenId() {
        return this._tokenId;
    }
    get principalType() {
        return this._principalType;
    }
    toJSON() {
        return {
            userId: this._userId,
            tokenId: this._tokenId,
            principalType: this._principalType
        };
    }
    with(overrides) {
        return new Principal('userId' in overrides ? overrides.userId : this._userId, 'tokenId' in overrides ? overrides.tokenId : this._tokenId, 'principalType' in overrides ? overrides.principalType : this._principalType);
    }
    static fromPlain(obj) {
        return new Principal(obj.userId, obj.tokenId, obj.principalType);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Principal.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Principal.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Principal';
    baboonTypeIdentifier() {
        return Principal.BaboonTypeIdentifier;
    }
    static BaboonSameInVersions = ["1.0.0"];
    baboonSameInVersions() {
        return Principal.BaboonSameInVersions;
    }
    static BaboonForwardReadable = { "1.0.0": "identical" };
    baboonForwardReadable() {
        return Principal.BaboonForwardReadable;
    }
    static BaboonMinReaderVersions = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" };
    baboonMinReaderVersions() {
        return Principal.BaboonMinReaderVersions;
    }
    static jsonCodec() {
        return Principal_JsonCodec.instance;
    }
    static binCodec() {
        return Principal_UEBACodec.instance;
    }
}
export class Principal_JsonCodec {
    encode(ctx, value) {
        if (this !== Principal_JsonCodec.lazyInstance.value) {
            return Principal_JsonCodec.lazyInstance.value.encode(ctx, value);
        }
        return {
            "userId": value.userId,
            "tokenId": value.tokenId,
            "principalType": PrincipalType_JsonCodec.instance.encode(BaboonCodecContext.Default, value.principalType),
        };
    }
    decode(ctx, json) {
        if (this !== Principal_JsonCodec.lazyInstance.value) {
            return Principal_JsonCodec.lazyInstance.value.decode(ctx, json);
        }
        const obj = json;
        return new Principal(obj["userId"], obj["tokenId"], PrincipalType_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["principalType"]));
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Principal_JsonCodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Principal_JsonCodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Principal';
    baboonTypeIdentifier() {
        return Principal_JsonCodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Principal_JsonCodec());
    static get instance() {
        return Principal_JsonCodec.lazyInstance.value;
    }
}
export class Principal_UEBACodec {
    encode(ctx, value, writer) {
        if (this !== Principal_UEBACodec.lazyInstance.value) {
            Principal_UEBACodec.lazyInstance.value.encode(ctx, value, writer);
            return;
        }
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647)
                    throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
                BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.userId);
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
                BinTools.writeString(buffer, value.tokenId);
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
                PrincipalType_UEBACodec.instance.encode(ctx, value.principalType, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1))
                    throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
            }
            writer.writeAll(buffer.toBytes());
        }
        else {
            BinTools.writeByte(writer, 0x00);
            BinTools.writeString(writer, value.userId);
            BinTools.writeString(writer, value.tokenId);
            PrincipalType_UEBACodec.instance.encode(ctx, value.principalType, writer);
        }
    }
    decode(ctx, reader) {
        if (this !== Principal_UEBACodec.lazyInstance.value) {
            return Principal_UEBACodec.lazyInstance.value.decode(ctx, reader);
        }
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2)
            throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const userId = BinTools.readString(reader);
        const tokenId = BinTools.readString(reader);
        const principalType = PrincipalType_UEBACodec.instance.decode(ctx, reader);
        return new Principal(userId, tokenId, principalType);
    }
    static BaboonDomainVersion = '1.0.0';
    baboonDomainVersion() {
        return Principal_UEBACodec.BaboonDomainVersion;
    }
    static BaboonDomainIdentifier = 'manure.api';
    baboonDomainIdentifier() {
        return Principal_UEBACodec.BaboonDomainIdentifier;
    }
    static BaboonTypeIdentifier = 'manure.api/:#Principal';
    baboonTypeIdentifier() {
        return Principal_UEBACodec.BaboonTypeIdentifier;
    }
    static lazyInstance = new Lazy(() => new Principal_UEBACodec());
    static get instance() {
        return Principal_UEBACodec.lazyInstance.value;
    }
}
