import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum TruncationLimit {
    Lines = "Lines",
    Bytes = "Bytes"
}

export const TruncationLimit_values: ReadonlyArray<TruncationLimit> = [
    TruncationLimit.Lines,
    TruncationLimit.Bytes
] as const;

export function TruncationLimit_parse(s: string): TruncationLimit {
    const found = TruncationLimit_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown TruncationLimit variant: " + s);
    }
    return found;
}

export class TruncationLimit_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: TruncationLimit): unknown {
        if (this !== TruncationLimit_JsonCodec.lazyInstance.value) {
          return TruncationLimit_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): TruncationLimit {
        if (this !== TruncationLimit_JsonCodec .lazyInstance.value) {
            return TruncationLimit_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return TruncationLimit_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return TruncationLimit_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return TruncationLimit_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#TruncationLimit'
    public baboonTypeIdentifier() {
        return TruncationLimit_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TruncationLimit_JsonCodec())
    public static get instance(): TruncationLimit_JsonCodec {
        return TruncationLimit_JsonCodec.lazyInstance.value
    }
}

export class TruncationLimit_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: TruncationLimit, writer: BaboonBinWriter): void {
        if (this !== TruncationLimit_UEBACodec.lazyInstance.value) {
            TruncationLimit_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Lines": BinTools.writeByte(writer, 0); break;
                case "Bytes": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): TruncationLimit {
        if (this !== TruncationLimit_UEBACodec .lazyInstance.value) {
            return TruncationLimit_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Lines" as TruncationLimit;
                case 1: return "Bytes" as TruncationLimit;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return TruncationLimit_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.tools'
    public baboonDomainIdentifier() {
        return TruncationLimit_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.tools/:#TruncationLimit'
    public baboonTypeIdentifier() {
        return TruncationLimit_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new TruncationLimit_UEBACodec())
    public static get instance(): TruncationLimit_UEBACodec {
        return TruncationLimit_UEBACodec.lazyInstance.value
    }
}