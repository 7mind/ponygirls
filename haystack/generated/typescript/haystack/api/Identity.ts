import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class Identity implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _userType: string;
    private readonly _tokenId: string;
    private readonly _activityProjectId: string;

    constructor(userId: string, userType: string, tokenId: string, activityProjectId: string) {
        this._userId = userId
        this._userType = userType
        this._tokenId = tokenId
        this._activityProjectId = activityProjectId
    }

    public get userId(): string {
        return this._userId;
    }
    public get userType(): string {
        return this._userType;
    }
    public get tokenId(): string {
        return this._tokenId;
    }
    public get activityProjectId(): string {
        return this._activityProjectId;
    }

    public toJSON(): Record<string, unknown> {
        return {
            userId: this._userId,
            userType: this._userType,
            tokenId: this._tokenId,
            activityProjectId: this._activityProjectId
        };
    }

    public with(overrides: {userId?: string; userType?: string; tokenId?: string; activityProjectId?: string}): Identity {
        return new Identity(
            'userId' in overrides ? overrides.userId! : this._userId,
            'userType' in overrides ? overrides.userType! : this._userType,
            'tokenId' in overrides ? overrides.tokenId! : this._tokenId,
            'activityProjectId' in overrides ? overrides.activityProjectId! : this._activityProjectId
        );
    }

    public static fromPlain(obj: {userId: string; userType: string; tokenId: string; activityProjectId: string}): Identity {
        return new Identity(
            obj.userId,
            obj.userType,
            obj.tokenId,
            obj.activityProjectId
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return Identity.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Identity.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Identity.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Identity.BaboonMinReaderVersions
    }
    public static jsonCodec(): Identity_JsonCodec {
        return Identity_JsonCodec.instance
    }
    public static binCodec(): Identity_UEBACodec {
        return Identity_UEBACodec.instance
    }
}

export class Identity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Identity): unknown {
        if (this !== Identity_JsonCodec.lazyInstance.value) {
          return Identity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "userId": value.userId,
            "userType": value.userType,
            "tokenId": value.tokenId,
            "activityProjectId": value.activityProjectId,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Identity {
        if (this !== Identity_JsonCodec .lazyInstance.value) {
            return Identity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Identity (
            obj["userId"] as string,
            obj["userType"] as string,
            obj["tokenId"] as string,
            obj["activityProjectId"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return Identity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_JsonCodec())
    public static get instance(): Identity_JsonCodec {
        return Identity_JsonCodec.lazyInstance.value
    }
}

export class Identity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Identity, writer: BaboonBinWriter): void {
        if (this !== Identity_UEBACodec.lazyInstance.value) {
            Identity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.userId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.userType);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.tokenId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.activityProjectId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.userId);
            BinTools.writeString(writer, value.userType);
            BinTools.writeString(writer, value.tokenId);
            BinTools.writeString(writer, value.activityProjectId);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Identity {
        if (this !== Identity_UEBACodec .lazyInstance.value) {
            return Identity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const userId = BinTools.readString(reader);
        const userType = BinTools.readString(reader);
        const tokenId = BinTools.readString(reader);
        const activityProjectId = BinTools.readString(reader);
        return new Identity(
            userId,
            userType,
            tokenId,
            activityProjectId,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Identity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return Identity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#Identity'
    public baboonTypeIdentifier() {
        return Identity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Identity_UEBACodec())
    public static get instance(): Identity_UEBACodec {
        return Identity_UEBACodec.lazyInstance.value
    }
}