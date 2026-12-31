import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Capability {
    Read = "Read",
    Mutate = "Mutate",
    Capture = "Capture",
    Review = "Review",
    HostCapture = "HostCapture"
}

export const Capability_values: ReadonlyArray<Capability> = [
    Capability.Read,
    Capability.Mutate,
    Capability.Capture,
    Capability.Review,
    Capability.HostCapture
] as const;

export function Capability_parse(s: string): Capability {
    const found = Capability_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Capability variant: " + s);
    }
    return found;
}

export class Capability_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Capability): unknown {
        if (this !== Capability_JsonCodec.lazyInstance.value) {
          return Capability_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Capability {
        if (this !== Capability_JsonCodec .lazyInstance.value) {
            return Capability_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Capability_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Capability_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Capability_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Capability'
    public baboonTypeIdentifier() {
        return Capability_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Capability_JsonCodec())
    public static get instance(): Capability_JsonCodec {
        return Capability_JsonCodec.lazyInstance.value
    }
}

export class Capability_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Capability, writer: BaboonBinWriter): void {
        if (this !== Capability_UEBACodec.lazyInstance.value) {
            Capability_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Read": BinTools.writeByte(writer, 0); break;
                case "Mutate": BinTools.writeByte(writer, 1); break;
                case "Capture": BinTools.writeByte(writer, 2); break;
                case "Review": BinTools.writeByte(writer, 3); break;
                case "HostCapture": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Capability {
        if (this !== Capability_UEBACodec .lazyInstance.value) {
            return Capability_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Read" as Capability;
                case 1: return "Mutate" as Capability;
                case 2: return "Capture" as Capability;
                case 3: return "Review" as Capability;
                case 4: return "HostCapture" as Capability;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Capability_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return Capability_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#Capability'
    public baboonTypeIdentifier() {
        return Capability_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Capability_UEBACodec())
    public static get instance(): Capability_UEBACodec {
        return Capability_UEBACodec.lazyInstance.value
    }
}