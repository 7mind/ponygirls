import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum AdoptionOrigin {
    Interpretation = "Interpretation",
    CapturedAction = "CapturedAction"
}

export const AdoptionOrigin_values: ReadonlyArray<AdoptionOrigin> = [
    AdoptionOrigin.Interpretation,
    AdoptionOrigin.CapturedAction
] as const;

export function AdoptionOrigin_parse(s: string): AdoptionOrigin {
    const found = AdoptionOrigin_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown AdoptionOrigin variant: " + s);
    }
    return found;
}

export class AdoptionOrigin_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: AdoptionOrigin): unknown {
        if (this !== AdoptionOrigin_JsonCodec.lazyInstance.value) {
          return AdoptionOrigin_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): AdoptionOrigin {
        if (this !== AdoptionOrigin_JsonCodec .lazyInstance.value) {
            return AdoptionOrigin_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return AdoptionOrigin_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AdoptionOrigin_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return AdoptionOrigin_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#AdoptionOrigin'
    public baboonTypeIdentifier() {
        return AdoptionOrigin_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AdoptionOrigin_JsonCodec())
    public static get instance(): AdoptionOrigin_JsonCodec {
        return AdoptionOrigin_JsonCodec.lazyInstance.value
    }
}

export class AdoptionOrigin_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: AdoptionOrigin, writer: BaboonBinWriter): void {
        if (this !== AdoptionOrigin_UEBACodec.lazyInstance.value) {
            AdoptionOrigin_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Interpretation": BinTools.writeByte(writer, 0); break;
                case "CapturedAction": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): AdoptionOrigin {
        if (this !== AdoptionOrigin_UEBACodec .lazyInstance.value) {
            return AdoptionOrigin_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Interpretation" as AdoptionOrigin;
                case 1: return "CapturedAction" as AdoptionOrigin;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return AdoptionOrigin_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return AdoptionOrigin_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#AdoptionOrigin'
    public baboonTypeIdentifier() {
        return AdoptionOrigin_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new AdoptionOrigin_UEBACodec())
    public static get instance(): AdoptionOrigin_UEBACodec {
        return AdoptionOrigin_UEBACodec.lazyInstance.value
    }
}