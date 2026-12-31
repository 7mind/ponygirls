import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum DeliveryCutComparison {
    SameGraphAndCoverage = "SameGraphAndCoverage",
    ChangedGraphOrCoverage = "ChangedGraphOrCoverage"
}

export const DeliveryCutComparison_values: ReadonlyArray<DeliveryCutComparison> = [
    DeliveryCutComparison.SameGraphAndCoverage,
    DeliveryCutComparison.ChangedGraphOrCoverage
] as const;

export function DeliveryCutComparison_parse(s: string): DeliveryCutComparison {
    const found = DeliveryCutComparison_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown DeliveryCutComparison variant: " + s);
    }
    return found;
}

export class DeliveryCutComparison_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: DeliveryCutComparison): unknown {
        if (this !== DeliveryCutComparison_JsonCodec.lazyInstance.value) {
          return DeliveryCutComparison_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): DeliveryCutComparison {
        if (this !== DeliveryCutComparison_JsonCodec .lazyInstance.value) {
            return DeliveryCutComparison_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return DeliveryCutComparison_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DeliveryCutComparison_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DeliveryCutComparison_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DeliveryCutComparison'
    public baboonTypeIdentifier() {
        return DeliveryCutComparison_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeliveryCutComparison_JsonCodec())
    public static get instance(): DeliveryCutComparison_JsonCodec {
        return DeliveryCutComparison_JsonCodec.lazyInstance.value
    }
}

export class DeliveryCutComparison_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: DeliveryCutComparison, writer: BaboonBinWriter): void {
        if (this !== DeliveryCutComparison_UEBACodec.lazyInstance.value) {
            DeliveryCutComparison_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "SameGraphAndCoverage": BinTools.writeByte(writer, 0); break;
                case "ChangedGraphOrCoverage": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): DeliveryCutComparison {
        if (this !== DeliveryCutComparison_UEBACodec .lazyInstance.value) {
            return DeliveryCutComparison_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "SameGraphAndCoverage" as DeliveryCutComparison;
                case 1: return "ChangedGraphOrCoverage" as DeliveryCutComparison;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return DeliveryCutComparison_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return DeliveryCutComparison_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#DeliveryCutComparison'
    public baboonTypeIdentifier() {
        return DeliveryCutComparison_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new DeliveryCutComparison_UEBACodec())
    public static get instance(): DeliveryCutComparison_UEBACodec {
        return DeliveryCutComparison_UEBACodec.lazyInstance.value
    }
}