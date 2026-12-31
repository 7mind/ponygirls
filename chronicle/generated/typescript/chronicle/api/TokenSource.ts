import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum TokenSource {
    Issued = "Issued",
    StaticConfig = "StaticConfig"
}

export const TokenSource_values: ReadonlyArray<TokenSource> = [
    TokenSource.Issued,
    TokenSource.StaticConfig
] as const;

export function TokenSource_parse(s: string): TokenSource {
    const found = TokenSource_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown TokenSource variant: " + s);
    }
    return found;
}

export class TokenSource_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TokenSource): unknown {
        if (this !== TokenSource_JsonCodec.lazyInstance.value) {
          return TokenSource_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TokenSource {
        if (this !== TokenSource_JsonCodec .lazyInstance.value) {
            return TokenSource_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return TokenSource_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenSource_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenSource_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenSource'
    public baboonTypeIdentifier() {
        return TokenSource_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenSource_JsonCodec())
    public static get instance(): TokenSource_JsonCodec {
        return TokenSource_JsonCodec.lazyInstance.value
    }
}

export class TokenSource_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TokenSource, writer: BaboonBinWriter): void {
        if (this !== TokenSource_UEBACodec.lazyInstance.value) {
            TokenSource_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Issued": BinTools.writeByte(writer, 0); break;
                case "StaticConfig": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TokenSource {
        if (this !== TokenSource_UEBACodec .lazyInstance.value) {
            return TokenSource_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Issued" as TokenSource;
                case 1: return "StaticConfig" as TokenSource;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return TokenSource_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return TokenSource_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#TokenSource'
    public baboonTypeIdentifier() {
        return TokenSource_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TokenSource_UEBACodec())
    public static get instance(): TokenSource_UEBACodec {
        return TokenSource_UEBACodec.lazyInstance.value
    }
}