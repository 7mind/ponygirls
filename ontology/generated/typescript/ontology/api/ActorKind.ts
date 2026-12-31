import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ActorKind {
    Human = "Human",
    Agent = "Agent",
    Collector = "Collector",
    Service = "Service",
    Unknown = "Unknown"
}

export const ActorKind_values: ReadonlyArray<ActorKind> = [
    ActorKind.Human,
    ActorKind.Agent,
    ActorKind.Collector,
    ActorKind.Service,
    ActorKind.Unknown
] as const;

export function ActorKind_parse(s: string): ActorKind {
    const found = ActorKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ActorKind variant: " + s);
    }
    return found;
}

export class ActorKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActorKind): unknown {
        if (this !== ActorKind_JsonCodec.lazyInstance.value) {
          return ActorKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActorKind {
        if (this !== ActorKind_JsonCodec .lazyInstance.value) {
            return ActorKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ActorKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ActorKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ActorKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ActorKind'
    public baboonTypeIdentifier() {
        return ActorKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActorKind_JsonCodec())
    public static get instance(): ActorKind_JsonCodec {
        return ActorKind_JsonCodec.lazyInstance.value
    }
}

export class ActorKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActorKind, writer: BaboonBinWriter): void {
        if (this !== ActorKind_UEBACodec.lazyInstance.value) {
            ActorKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Human": BinTools.writeByte(writer, 0); break;
                case "Agent": BinTools.writeByte(writer, 1); break;
                case "Collector": BinTools.writeByte(writer, 2); break;
                case "Service": BinTools.writeByte(writer, 3); break;
                case "Unknown": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActorKind {
        if (this !== ActorKind_UEBACodec .lazyInstance.value) {
            return ActorKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Human" as ActorKind;
                case 1: return "Agent" as ActorKind;
                case 2: return "Collector" as ActorKind;
                case 3: return "Service" as ActorKind;
                case 4: return "Unknown" as ActorKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ActorKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ActorKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ActorKind'
    public baboonTypeIdentifier() {
        return ActorKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActorKind_UEBACodec())
    public static get instance(): ActorKind_UEBACodec {
        return ActorKind_UEBACodec.lazyInstance.value
    }
}