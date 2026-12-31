import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {TokenInfo, TokenInfo_JsonCodec, TokenInfo_UEBACodec} from './TokenInfo.js'

export class TokenResult implements BaboonGeneratedLatest {
    private readonly _token: TokenInfo;
    private readonly _secret: string | undefined;

    constructor(token: TokenInfo, secret: string | undefined) {
        this._token = token
        this._secret = secret
    }

    public get token(): TokenInfo {
        return this._token;
    }
    public get secret(): string | undefined {
        return this._secret;
    }

    public toJSON(): Record<string, unknown> {
        return {
            token: this._token,
            secret: this._secret !== undefined ? this._secret : undefined
        };
    }

    public with(overrides: {token?: TokenInfo; secret?: string | undefined}): TokenResult {
        return new TokenResult(
            'token' in overrides ? overrides.token! : this._token,
            'secret' in overrides ? overrides.secret! : this._secret
        );
    }

    public static fromPlain(obj: {token: TokenInfo; secret: string | undefined}): TokenResult {
        return new TokenResult(
            obj.token,
            obj.secret
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenResult'
    public baboonTypeIdentifier() {
        return TokenResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return TokenResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return TokenResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return TokenResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): TokenResult_JsonCodec {
        return TokenResult_JsonCodec.instance
    }
    public static binCodec(): TokenResult_UEBACodec {
        return TokenResult_UEBACodec.instance
    }
}

export class TokenResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TokenResult): unknown {
        if (this !== TokenResult_JsonCodec.lazyInstance.value) {
          return TokenResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "token": TokenInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.token),
            "secret": value.secret === undefined ? null : value.secret,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TokenResult {
        if (this !== TokenResult_JsonCodec .lazyInstance.value) {
            return TokenResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new TokenResult (
            TokenInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["token"]),
            obj["secret"] === undefined || obj["secret"] === null ? undefined : obj["secret"] === undefined || obj["secret"] === null ? undefined : obj["secret"] as string,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenResult'
    public baboonTypeIdentifier() {
        return TokenResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenResult_JsonCodec())
    public static get instance(): TokenResult_JsonCodec {
        return TokenResult_JsonCodec.lazyInstance.value
    }
}

export class TokenResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TokenResult, writer: BaboonBinWriter): void {
        if (this !== TokenResult_UEBACodec.lazyInstance.value) {
            TokenResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                TokenInfo_UEBACodec.instance.encode(ctx, value.token, buffer);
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
                if (value.secret === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.secret);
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
            TokenInfo_UEBACodec.instance.encode(ctx, value.token, writer);
            if (value.secret === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.secret);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TokenResult {
        if (this !== TokenResult_UEBACodec .lazyInstance.value) {
            return TokenResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const token = TokenInfo_UEBACodec.instance.decode(ctx, reader);
        const secret = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        return new TokenResult(
            token,
            secret,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenResult'
    public baboonTypeIdentifier() {
        return TokenResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenResult_UEBACodec())
    public static get instance(): TokenResult_UEBACodec {
        return TokenResult_UEBACodec.lazyInstance.value
    }
}