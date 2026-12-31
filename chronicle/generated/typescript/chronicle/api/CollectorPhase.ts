import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CollectorPhase {
    Discovering = "Discovering",
    Scanning = "Scanning",
    Uploading = "Uploading",
    Idle = "Idle",
    Failed = "Failed"
}

export const CollectorPhase_values: ReadonlyArray<CollectorPhase> = [
    CollectorPhase.Discovering,
    CollectorPhase.Scanning,
    CollectorPhase.Uploading,
    CollectorPhase.Idle,
    CollectorPhase.Failed
] as const;

export function CollectorPhase_parse(s: string): CollectorPhase {
    const found = CollectorPhase_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CollectorPhase variant: " + s);
    }
    return found;
}

export class CollectorPhase_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CollectorPhase): unknown {
        if (this !== CollectorPhase_JsonCodec.lazyInstance.value) {
          return CollectorPhase_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CollectorPhase {
        if (this !== CollectorPhase_JsonCodec .lazyInstance.value) {
            return CollectorPhase_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CollectorPhase_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorPhase_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorPhase_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorPhase'
    public baboonTypeIdentifier() {
        return CollectorPhase_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorPhase_JsonCodec())
    public static get instance(): CollectorPhase_JsonCodec {
        return CollectorPhase_JsonCodec.lazyInstance.value
    }
}

export class CollectorPhase_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CollectorPhase, writer: BaboonBinWriter): void {
        if (this !== CollectorPhase_UEBACodec.lazyInstance.value) {
            CollectorPhase_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Discovering": BinTools.writeByte(writer, 0); break;
                case "Scanning": BinTools.writeByte(writer, 1); break;
                case "Uploading": BinTools.writeByte(writer, 2); break;
                case "Idle": BinTools.writeByte(writer, 3); break;
                case "Failed": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CollectorPhase {
        if (this !== CollectorPhase_UEBACodec .lazyInstance.value) {
            return CollectorPhase_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Discovering" as CollectorPhase;
                case 1: return "Scanning" as CollectorPhase;
                case 2: return "Uploading" as CollectorPhase;
                case 3: return "Idle" as CollectorPhase;
                case 4: return "Failed" as CollectorPhase;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return CollectorPhase_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return CollectorPhase_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#CollectorPhase'
    public baboonTypeIdentifier() {
        return CollectorPhase_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CollectorPhase_UEBACodec())
    public static get instance(): CollectorPhase_UEBACodec {
        return CollectorPhase_UEBACodec.lazyInstance.value
    }
}