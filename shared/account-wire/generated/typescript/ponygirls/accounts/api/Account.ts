import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Token, Token_JsonCodec, Token_UEBACodec} from './Token.js'
import {User, User_JsonCodec, User_UEBACodec} from './User.js'

export class Account implements BaboonGeneratedLatest {
    private readonly _user: User;
    private readonly _tokens: Array<Token>;
    private readonly _scopes: Array<string>;

    constructor(user: User, tokens: Array<Token>, scopes: Array<string>) {
        this._user = user
        this._tokens = tokens
        this._scopes = scopes
    }

    public get user(): User {
        return this._user;
    }
    public get tokens(): Array<Token> {
        return this._tokens;
    }
    public get scopes(): Array<string> {
        return this._scopes;
    }

    public toJSON(): Record<string, unknown> {
        return {
            user: this._user,
            tokens: this._tokens,
            scopes: this._scopes
        };
    }

    public with(overrides: {user?: User; tokens?: Array<Token>; scopes?: Array<string>}): Account {
        return new Account(
            'user' in overrides ? overrides.user! : this._user,
            'tokens' in overrides ? overrides.tokens! : this._tokens,
            'scopes' in overrides ? overrides.scopes! : this._scopes
        );
    }

    public static fromPlain(obj: {user: User; tokens: Array<Token>; scopes: Array<string>}): Account {
        return new Account(
            obj.user,
            obj.tokens,
            obj.scopes
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Account.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Account.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Account'
    public baboonTypeIdentifier() {
        return Account.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Account.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Account.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Account.BaboonMinReaderVersions
    }
    public static jsonCodec(): Account_JsonCodec {
        return Account_JsonCodec.instance
    }
    public static binCodec(): Account_UEBACodec {
        return Account_UEBACodec.instance
    }
}

export class Account_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Account): unknown {
        if (this !== Account_JsonCodec.lazyInstance.value) {
          return Account_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "user": User_JsonCodec.instance.encode(BaboonCodecContext.Default, value.user),
            "tokens": Array.from(value.tokens).map(item => Token_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "scopes": Array.from(value.scopes),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Account {
        if (this !== Account_JsonCodec .lazyInstance.value) {
            return Account_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Account (
            User_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["user"]),
            (obj["tokens"] as unknown[]).map(item => Token_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["scopes"] as unknown[]).map(item => item as string),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Account_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Account_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Account'
    public baboonTypeIdentifier() {
        return Account_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Account_JsonCodec())
    public static get instance(): Account_JsonCodec {
        return Account_JsonCodec.lazyInstance.value
    }
}

export class Account_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Account, writer: BaboonBinWriter): void {
        if (this !== Account_UEBACodec.lazyInstance.value) {
            Account_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                User_UEBACodec.instance.encode(ctx, value.user, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.tokens).length);
            for (const item of value.tokens) {
                Token_UEBACodec.instance.encode(ctx, item, buffer);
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
            User_UEBACodec.instance.encode(ctx, value.user, writer);
            BinTools.writeI32(writer, Array.from(value.tokens).length);
            for (const item of value.tokens) {
                Token_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.scopes).length);
            for (const item of value.scopes) {
                BinTools.writeString(writer, item);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Account {
        if (this !== Account_UEBACodec .lazyInstance.value) {
            return Account_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const user = User_UEBACodec.instance.decode(ctx, reader);
        const tokens = Array.from({ length: BinTools.readCount(reader) }, () => Token_UEBACodec.instance.decode(ctx, reader));
        const scopes = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        return new Account(
            user,
            tokens,
            scopes,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Account_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return Account_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#Account'
    public baboonTypeIdentifier() {
        return Account_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Account_UEBACodec())
    public static get instance(): Account_UEBACodec {
        return Account_UEBACodec.lazyInstance.value
    }
}