import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {TokenInfo, TokenInfo_JsonCodec, TokenInfo_UEBACodec} from './TokenInfo.js'
import {TokenSource, TokenSource_JsonCodec, TokenSource_UEBACodec} from './TokenSource.js'

export class ListedToken implements BaboonGeneratedLatest {
    private readonly _info: TokenInfo;
    private readonly _source: TokenSource;

    constructor(info: TokenInfo, source: TokenSource) {
        this._info = info
        this._source = source
    }

    public get info(): TokenInfo {
        return this._info;
    }
    public get source(): TokenSource {
        return this._source;
    }

    public toJSON(): Record<string, unknown> {
        return {
            info: this._info,
            source: this._source
        };
    }

    public with(overrides: {info?: TokenInfo; source?: TokenSource}): ListedToken {
        return new ListedToken(
            'info' in overrides ? overrides.info! : this._info,
            'source' in overrides ? overrides.source! : this._source
        );
    }

    public static fromPlain(obj: {info: TokenInfo; source: TokenSource}): ListedToken {
        return new ListedToken(
            obj.info,
            obj.source
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ListedToken.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ListedToken.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ListedToken'
    public baboonTypeIdentifier() {
        return ListedToken.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ListedToken.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ListedToken.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ListedToken.BaboonMinReaderVersions
    }
    public static jsonCodec(): ListedToken_JsonCodec {
        return ListedToken_JsonCodec.instance
    }
    public static binCodec(): ListedToken_UEBACodec {
        return ListedToken_UEBACodec.instance
    }
}

export class ListedToken_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ListedToken): unknown {
        if (this !== ListedToken_JsonCodec.lazyInstance.value) {
          return ListedToken_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "info": TokenInfo_JsonCodec.instance.encode(BaboonCodecContext.Default, value.info),
            "source": TokenSource_JsonCodec.instance.encode(BaboonCodecContext.Default, value.source),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ListedToken {
        if (this !== ListedToken_JsonCodec .lazyInstance.value) {
            return ListedToken_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ListedToken (
            TokenInfo_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["info"]),
            TokenSource_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["source"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ListedToken_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ListedToken_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ListedToken'
    public baboonTypeIdentifier() {
        return ListedToken_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ListedToken_JsonCodec())
    public static get instance(): ListedToken_JsonCodec {
        return ListedToken_JsonCodec.lazyInstance.value
    }
}

export class ListedToken_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ListedToken, writer: BaboonBinWriter): void {
        if (this !== ListedToken_UEBACodec.lazyInstance.value) {
            ListedToken_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                TokenInfo_UEBACodec.instance.encode(ctx, value.info, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                TokenSource_UEBACodec.instance.encode(ctx, value.source, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            TokenInfo_UEBACodec.instance.encode(ctx, value.info, writer);
            TokenSource_UEBACodec.instance.encode(ctx, value.source, writer);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ListedToken {
        if (this !== ListedToken_UEBACodec .lazyInstance.value) {
            return ListedToken_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const info = TokenInfo_UEBACodec.instance.decode(ctx, reader);
        const source = TokenSource_UEBACodec.instance.decode(ctx, reader);
        return new ListedToken(
            info,
            source,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ListedToken_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ListedToken_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ListedToken'
    public baboonTypeIdentifier() {
        return ListedToken_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ListedToken_UEBACodec())
    public static get instance(): ListedToken_UEBACodec {
        return ListedToken_UEBACodec.lazyInstance.value
    }
}