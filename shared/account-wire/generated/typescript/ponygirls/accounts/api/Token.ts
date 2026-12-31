import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'

export class Token implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _name: string;
    private readonly _source: string;
    private readonly _createdAt: string | undefined;
    private readonly _revoked: boolean;
    private readonly _scopes: Array<string>;

    constructor(id: string, name: string, source: string, createdAt: string | undefined, revoked: boolean, scopes: Array<string>) {
        this._id = id
        this._name = name
        this._source = source
        this._createdAt = createdAt
        this._revoked = revoked
        this._scopes = scopes
    }

    public get id(): string {
        return this._id;
    }
    public get name(): string {
        return this._name;
    }
    public get source(): string {
        return this._source;
    }
    public get createdAt(): string | undefined {
        return this._createdAt;
    }
    public get revoked(): boolean {
        return this._revoked;
    }
    public get scopes(): Array<string> {
        return this._scopes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            name: this._name,
            source: this._source,
            createdAt: this._createdAt !== undefined ? this._createdAt : undefined,
            revoked: this._revoked,
            scopes: this._scopes
        };
    }

    public with(overrides: {id?: string; name?: string; source?: string; createdAt?: string | undefined; revoked?: boolean; scopes?: Array<string>}): Token {
        return new Token(
            'id' in overrides ? overrides.id! : this._id,
            'name' in overrides ? overrides.name! : this._name,
            'source' in overrides ? overrides.source! : this._source,
            'createdAt' in overrides ? overrides.createdAt! : this._createdAt,
            'revoked' in overrides ? overrides.revoked! : this._revoked,
            'scopes' in overrides ? overrides.scopes! : this._scopes
        );
    }

    public static fromPlain(obj: {id: string; name: string; source: string; createdAt: string | undefined; revoked: boolean; scopes: Array<string>}): Token {
        return new Token(
            obj.id,
            obj.name,
            obj.source,
            obj.createdAt,
            obj.revoked,
            obj.scopes
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Token.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Token.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Token'
    public baboonTypeIdentifier() {
        return Token.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Token.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Token.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Token.BaboonMinReaderVersions
    }
    public static jsonCodec(): Token_JsonCodec {
        return Token_JsonCodec.instance
    }
    public static binCodec(): Token_UEBACodec {
        return Token_UEBACodec.instance
    }
}

export class Token_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Token): unknown {
        if (this !== Token_JsonCodec.lazyInstance.value) {
          return Token_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "name": value.name,
            "source": value.source,
            "createdAt": value.createdAt === undefined ? null : value.createdAt,
            "revoked": value.revoked,
            "scopes": Array.from(value.scopes),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Token {
        if (this !== Token_JsonCodec .lazyInstance.value) {
            return Token_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Token (
            obj["id"] as string,
            obj["name"] as string,
            obj["source"] as string,
            obj["createdAt"] === undefined || obj["createdAt"] === null ? undefined : obj["createdAt"] === undefined || obj["createdAt"] === null ? undefined : obj["createdAt"] as string,
            obj["revoked"] as boolean,
            (obj["scopes"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Token_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Token_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Token'
    public baboonTypeIdentifier() {
        return Token_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Token_JsonCodec())
    public static get instance(): Token_JsonCodec {
        return Token_JsonCodec.lazyInstance.value
    }
}

export class Token_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Token, writer: BaboonBinWriter): void {
        if (this !== Token_UEBACodec.lazyInstance.value) {
            Token_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.id);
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
                BinTools.writeString(buffer, value.source);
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
                if (value.createdAt === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.createdAt);
            }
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                BinTools.writeString(buffer, item);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.id);
            BinTools.writeString(writer, value.name);
            BinTools.writeString(writer, value.source);
            if (value.createdAt === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.createdAt);
            }
            BinTools.writeBool(writer, value.revoked);
            BinTools.writeI32(writer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Token {
        if (this !== Token_UEBACodec .lazyInstance.value) {
            return Token_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 5);
        if (ctx.useIndices && indexCount !== 5) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readString(reader);
        const name = BinTools.readString(reader);
        const source = BinTools.readString(reader);
        const createdAt = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const revoked = BinTools.readBool(reader);
        const scopes = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new Token(
            id,
            name,
            source,
            createdAt,
            revoked,
            scopes,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Token_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Token_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Token'
    public baboonTypeIdentifier() {
        return Token_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Token_UEBACodec())
    public static get instance(): Token_UEBACodec {
        return Token_UEBACodec.lazyInstance.value
    }
}