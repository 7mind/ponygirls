import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Resolution {
    Fulfilled = "Fulfilled",
    NotFulfilled = "NotFulfilled",
    Inconclusive = "Inconclusive"
}

export const Resolution_values: ReadonlyArray<Resolution> = [
    Resolution.Fulfilled,
    Resolution.NotFulfilled,
    Resolution.Inconclusive
] as const;

export function Resolution_parse(s: string): Resolution {
    const found = Resolution_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Resolution variant: " + s);
    }
    return found;
}

export class Resolution_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Resolution): unknown {
        if (this !== Resolution_JsonCodec.lazyInstance.value) {
          return Resolution_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Resolution {
        if (this !== Resolution_JsonCodec .lazyInstance.value) {
            return Resolution_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Resolution_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Resolution_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Resolution_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Resolution'
    public baboonTypeIdentifier() {
        return Resolution_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Resolution_JsonCodec())
    public static get instance(): Resolution_JsonCodec {
        return Resolution_JsonCodec.lazyInstance.value
    }
}

export class Resolution_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Resolution, writer: BaboonBinWriter): void {
        if (this !== Resolution_UEBACodec.lazyInstance.value) {
            Resolution_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Fulfilled": BinTools.writeByte(writer, 0); break;
                case "NotFulfilled": BinTools.writeByte(writer, 1); break;
                case "Inconclusive": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Resolution {
        if (this !== Resolution_UEBACodec .lazyInstance.value) {
            return Resolution_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Fulfilled" as Resolution;
                case 1: return "NotFulfilled" as Resolution;
                case 2: return "Inconclusive" as Resolution;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Resolution_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Resolution_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Resolution'
    public baboonTypeIdentifier() {
        return Resolution_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Resolution_UEBACodec())
    public static get instance(): Resolution_UEBACodec {
        return Resolution_UEBACodec.lazyInstance.value
    }
}