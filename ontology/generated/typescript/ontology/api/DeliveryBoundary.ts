import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum DeliveryBoundary {
    ClientContext = "ClientContext",
    ExtensionContext = "ExtensionContext"
}

export const DeliveryBoundary_values: ReadonlyArray<DeliveryBoundary> = [
    DeliveryBoundary.ClientContext,
    DeliveryBoundary.ExtensionContext
] as const;

export function DeliveryBoundary_parse(s: string): DeliveryBoundary {
    const found = DeliveryBoundary_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown DeliveryBoundary variant: " + s);
    }
    return found;
}

export class DeliveryBoundary_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DeliveryBoundary): unknown {
        if (this !== DeliveryBoundary_JsonCodec.lazyInstance.value) {
          return DeliveryBoundary_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DeliveryBoundary {
        if (this !== DeliveryBoundary_JsonCodec .lazyInstance.value) {
            return DeliveryBoundary_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return DeliveryBoundary_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DeliveryBoundary_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DeliveryBoundary_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DeliveryBoundary'
    public baboonTypeIdentifier() {
        return DeliveryBoundary_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeliveryBoundary_JsonCodec())
    public static get instance(): DeliveryBoundary_JsonCodec {
        return DeliveryBoundary_JsonCodec.lazyInstance.value
    }
}

export class DeliveryBoundary_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DeliveryBoundary, writer: BaboonBinWriter): void {
        if (this !== DeliveryBoundary_UEBACodec.lazyInstance.value) {
            DeliveryBoundary_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "ClientContext": BinTools.writeByte(writer, 0); break;
                case "ExtensionContext": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DeliveryBoundary {
        if (this !== DeliveryBoundary_UEBACodec .lazyInstance.value) {
            return DeliveryBoundary_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "ClientContext" as DeliveryBoundary;
                case 1: return "ExtensionContext" as DeliveryBoundary;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DeliveryBoundary_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DeliveryBoundary_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DeliveryBoundary'
    public baboonTypeIdentifier() {
        return DeliveryBoundary_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeliveryBoundary_UEBACodec())
    public static get instance(): DeliveryBoundary_UEBACodec {
        return DeliveryBoundary_UEBACodec.lazyInstance.value
    }
}