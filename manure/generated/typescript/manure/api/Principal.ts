import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {PrincipalType, PrincipalType_JsonCodec, PrincipalType_UEBACodec} from './PrincipalType.js'

export class Principal implements BaboonGeneratedLatest {
    private readonly _userId: string;
    private readonly _tokenId: string;
    private readonly _principalType: PrincipalType;

    constructor(userId: string, tokenId: string, principalType: PrincipalType) {
        this._userId = userId
        this._tokenId = tokenId
        this._principalType = principalType
    }

    public get userId(): string {
        return this._userId;
    }
    public get tokenId(): string {
        return this._tokenId;
    }
    public get principalType(): PrincipalType {
        return this._principalType;
    }

    public toJSON(): Record<string, unknown> {
        return {
            userId: this._userId,
            tokenId: this._tokenId,
            principalType: this._principalType
        };
    }

    public with(overrides: {userId?: string; tokenId?: string; principalType?: PrincipalType}): Principal {
        return new Principal(
            'userId' in overrides ? overrides.userId! : this._userId,
            'tokenId' in overrides ? overrides.tokenId! : this._tokenId,
            'principalType' in overrides ? overrides.principalType! : this._principalType
        );
    }

    public static fromPlain(obj: {userId: string; tokenId: string; principalType: PrincipalType}): Principal {
        return new Principal(
            obj.userId,
            obj.tokenId,
            obj.principalType
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Principal.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Principal.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Principal'
    public baboonTypeIdentifier() {
        return Principal.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Principal.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Principal.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Principal.BaboonMinReaderVersions
    }
    public static jsonCodec(): Principal_JsonCodec {
        return Principal_JsonCodec.instance
    }
    public static binCodec(): Principal_UEBACodec {
        return Principal_UEBACodec.instance
    }
}

export class Principal_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Principal): unknown {
        if (this !== Principal_JsonCodec.lazyInstance.value) {
          return Principal_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "userId": value.userId,
            "tokenId": value.tokenId,
            "principalType": PrincipalType_JsonCodec.instance.encode(BaboonCodecContext.Default, value.principalType),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Principal {
        if (this !== Principal_JsonCodec .lazyInstance.value) {
            return Principal_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Principal (
            obj["userId"] as string,
            obj["tokenId"] as string,
            PrincipalType_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["principalType"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Principal_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Principal_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Principal'
    public baboonTypeIdentifier() {
        return Principal_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Principal_JsonCodec())
    public static get instance(): Principal_JsonCodec {
        return Principal_JsonCodec.lazyInstance.value
    }
}

export class Principal_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Principal, writer: BaboonBinWriter): void {
        if (this !== Principal_UEBACodec.lazyInstance.value) {
            Principal_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                BinTools.writeString(buffer, value.tokenId);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                PrincipalType_UEBACodec.instance.encode(ctx, value.principalType, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.userId);
            BinTools.writeString(writer, value.tokenId);
            PrincipalType_UEBACodec.instance.encode(ctx, value.principalType, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Principal {
        if (this !== Principal_UEBACodec .lazyInstance.value) {
            return Principal_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const userId = BinTools.readString(reader);
        const tokenId = BinTools.readString(reader);
        const principalType = PrincipalType_UEBACodec.instance.decode(ctx, reader);
        return new Principal(
            userId,
            tokenId,
            principalType,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Principal_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return Principal_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#Principal'
    public baboonTypeIdentifier() {
        return Principal_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Principal_UEBACodec())
    public static get instance(): Principal_UEBACodec {
        return Principal_UEBACodec.lazyInstance.value
    }
}