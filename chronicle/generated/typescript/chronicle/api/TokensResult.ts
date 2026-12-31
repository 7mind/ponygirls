import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ListedToken, ListedToken_JsonCodec, ListedToken_UEBACodec} from './ListedToken.js'

export class TokensResult implements BaboonGeneratedLatest {
    private readonly _tokens: Array<ListedToken>;

    constructor(tokens: Array<ListedToken>) {
        this._tokens = tokens
    }

    public get tokens(): Array<ListedToken> {
        return this._tokens;
    }

    public toJSON(): Record<string, unknown> {
        return {
            tokens: this._tokens
        };
    }

    public with(overrides: {tokens?: Array<ListedToken>}): TokensResult {
        return new TokensResult(
            'tokens' in overrides ? overrides.tokens! : this._tokens
        );
    }

    public static fromPlain(obj: {tokens: Array<ListedToken>}): TokensResult {
        return new TokensResult(
            obj.tokens
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokensResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokensResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokensResult'
    public baboonTypeIdentifier() {
        return TokensResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return TokensResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return TokensResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return TokensResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): TokensResult_JsonCodec {
        return TokensResult_JsonCodec.instance
    }
    public static binCodec(): TokensResult_UEBACodec {
        return TokensResult_UEBACodec.instance
    }
}

export class TokensResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TokensResult): unknown {
        if (this !== TokensResult_JsonCodec.lazyInstance.value) {
          return TokensResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "tokens": Array.from(value.tokens).map(item => ListedToken_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TokensResult {
        if (this !== TokensResult_JsonCodec .lazyInstance.value) {
            return TokensResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new TokensResult (
            (obj["tokens"] as unknown[]).map(item => ListedToken_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokensResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokensResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokensResult'
    public baboonTypeIdentifier() {
        return TokensResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokensResult_JsonCodec())
    public static get instance(): TokensResult_JsonCodec {
        return TokensResult_JsonCodec.lazyInstance.value
    }
}

export class TokensResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TokensResult, writer: BaboonBinWriter): void {
        if (this !== TokensResult_UEBACodec.lazyInstance.value) {
            TokensResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.tokens).length);
            for (const item of value.tokens) {
                ListedToken_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeI32(writer, Array.from(value.tokens).length);
            for (const item of value.tokens) {
                ListedToken_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TokensResult {
        if (this !== TokensResult_UEBACodec .lazyInstance.value) {
            return TokensResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const tokens = Array.from({ length: BinTools.readCount(reader) }, () => ListedToken_UEBACodec.instance.decode(ctx, reader));
        return new TokensResult(
            tokens,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokensResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokensResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokensResult'
    public baboonTypeIdentifier() {
        return TokensResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokensResult_UEBACodec())
    public static get instance(): TokensResult_UEBACodec {
        return TokensResult_UEBACodec.lazyInstance.value
    }
}