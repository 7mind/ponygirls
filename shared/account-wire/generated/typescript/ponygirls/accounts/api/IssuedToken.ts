import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Token, Token_JsonCodec, Token_UEBACodec} from './Token.js'

export class IssuedToken implements BaboonGeneratedLatest {
    private readonly _token: Token;
    private readonly _secret: string;

    constructor(token: Token, secret: string) {
        this._token = token
        this._secret = secret
    }

    public get token(): Token {
        return this._token;
    }
    public get secret(): string {
        return this._secret;
    }

    public toJSON(): Record<string, unknown> {
        return {
            token: this._token,
            secret: this._secret
        };
    }

    public with(overrides: {token?: Token; secret?: string}): IssuedToken {
        return new IssuedToken(
            'token' in overrides ? overrides.token! : this._token,
            'secret' in overrides ? overrides.secret! : this._secret
        );
    }

    public static fromPlain(obj: {token: Token; secret: string}): IssuedToken {
        return new IssuedToken(
            obj.token,
            obj.secret
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssuedToken.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssuedToken.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssuedToken'
    public baboonTypeIdentifier() {
        return IssuedToken.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return IssuedToken.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return IssuedToken.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return IssuedToken.BaboonMinReaderVersions
    }
    public static jsonCodec(): IssuedToken_JsonCodec {
        return IssuedToken_JsonCodec.instance
    }
    public static binCodec(): IssuedToken_UEBACodec {
        return IssuedToken_UEBACodec.instance
    }
}

export class IssuedToken_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IssuedToken): unknown {
        if (this !== IssuedToken_JsonCodec.lazyInstance.value) {
          return IssuedToken_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "token": Token_JsonCodec.instance.encode(BaboonCodecContext.Default, value.token),
            "secret": value.secret,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IssuedToken {
        if (this !== IssuedToken_JsonCodec .lazyInstance.value) {
            return IssuedToken_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IssuedToken (
            Token_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["token"]),
            obj["secret"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssuedToken_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssuedToken_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssuedToken'
    public baboonTypeIdentifier() {
        return IssuedToken_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssuedToken_JsonCodec())
    public static get instance(): IssuedToken_JsonCodec {
        return IssuedToken_JsonCodec.lazyInstance.value
    }
}

export class IssuedToken_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IssuedToken, writer: BaboonBinWriter): void {
        if (this !== IssuedToken_UEBACodec.lazyInstance.value) {
            IssuedToken_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Token_UEBACodec.instance.encode(ctx, value.token, buffer);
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
                BinTools.writeString(buffer, value.secret);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            Token_UEBACodec.instance.encode(ctx, value.token, writer);
            BinTools.writeString(writer, value.secret);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IssuedToken {
        if (this !== IssuedToken_UEBACodec .lazyInstance.value) {
            return IssuedToken_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const token = Token_UEBACodec.instance.decode(ctx, reader);
        const secret = BinTools.readString(reader);
        return new IssuedToken(
            token,
            secret,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return IssuedToken_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.accounts.api'
    public baboonDomainIdentifier() {
        return IssuedToken_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.accounts.api/:#IssuedToken'
    public baboonTypeIdentifier() {
        return IssuedToken_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IssuedToken_UEBACodec())
    public static get instance(): IssuedToken_UEBACodec {
        return IssuedToken_UEBACodec.lazyInstance.value
    }
}