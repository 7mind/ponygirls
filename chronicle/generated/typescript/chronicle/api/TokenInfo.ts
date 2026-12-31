import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Scope, Scope_JsonCodec, Scope_UEBACodec} from './Scope.js'

export class TokenInfo implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _name: string;
    private readonly _scopes: Array<Scope>;
    private readonly _createdAt: string;
    private readonly _revoked: boolean;

    constructor(id: string, name: string, scopes: Array<Scope>, createdAt: string, revoked: boolean) {
        this._id = id
        this._name = name
        this._scopes = scopes
        this._createdAt = createdAt
        this._revoked = revoked
    }

    public get id(): string {
        return this._id;
    }
    public get name(): string {
        return this._name;
    }
    public get scopes(): Array<Scope> {
        return this._scopes;
    }
    public get createdAt(): string {
        return this._createdAt;
    }
    public get revoked(): boolean {
        return this._revoked;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            name: this._name,
            scopes: this._scopes,
            createdAt: this._createdAt,
            revoked: this._revoked
        };
    }

    public with(overrides: {id?: string; name?: string; scopes?: Array<Scope>; createdAt?: string; revoked?: boolean}): TokenInfo {
        return new TokenInfo(
            'id' in overrides ? overrides.id! : this._id,
            'name' in overrides ? overrides.name! : this._name,
            'scopes' in overrides ? overrides.scopes! : this._scopes,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'revoked' in overrides ? overrides.revoked! : this._revoked
        );
    }

    public static fromPlain(obj: {id: string; name: string; scopes: Array<Scope>; createdAt: string; revoked: boolean}): TokenInfo {
        return new TokenInfo(
            obj.id,
            obj.name,
            obj.scopes,
            obj.createdAt,
            obj.revoked
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenInfo'
    public baboonTypeIdentifier() {
        return TokenInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return TokenInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return TokenInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return TokenInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): TokenInfo_JsonCodec {
        return TokenInfo_JsonCodec.instance
    }
    public static binCodec(): TokenInfo_UEBACodec {
        return TokenInfo_UEBACodec.instance
    }
}

export class TokenInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TokenInfo): unknown {
        if (this !== TokenInfo_JsonCodec.lazyInstance.value) {
          return TokenInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "name": value.name,
            "scopes": Array.from(value.scopes).map(item => Scope_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "createdAt": value.createdAt,
            "revoked": value.revoked,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TokenInfo {
        if (this !== TokenInfo_JsonCodec .lazyInstance.value) {
            return TokenInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new TokenInfo (
            obj["id"] as string,
            obj["name"] as string,
            (obj["scopes"] as unknown[]).map(item => Scope_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["createdAt"] as string,
            obj["revoked"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenInfo'
    public baboonTypeIdentifier() {
        return TokenInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenInfo_JsonCodec())
    public static get instance(): TokenInfo_JsonCodec {
        return TokenInfo_JsonCodec.lazyInstance.value
    }
}

export class TokenInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TokenInfo, writer: BaboonBinWriter): void {
        if (this !== TokenInfo_UEBACodec.lazyInstance.value) {
            TokenInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.name);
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
                BinTools.writeI32(buffer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                Scope_UEBACodec.instance.encode(ctx, item, buffer);
            }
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
                BinTools.writeString(buffer, value.createdAt);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.revoked);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.id);
            BinTools.writeString(writer, value.name);
            BinTools.writeI32(writer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                Scope_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeString(writer, value.createdAt);
            BinTools.writeBool(writer, value.revoked);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TokenInfo {
        if (this !== TokenInfo_UEBACodec .lazyInstance.value) {
            return TokenInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const name = BinTools.readString(reader);
        const scopes = Array.from({ length: BinTools.readCount(reader) }, () => Scope_UEBACodec.instance.decode(ctx, reader));
        const createdAt = BinTools.readString(reader);
        const revoked = BinTools.readBool(reader);
        return new TokenInfo(
            id,
            name,
            scopes,
            createdAt,
            revoked,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenInfo'
    public baboonTypeIdentifier() {
        return TokenInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenInfo_UEBACodec())
    public static get instance(): TokenInfo_UEBACodec {
        return TokenInfo_UEBACodec.lazyInstance.value
    }
}