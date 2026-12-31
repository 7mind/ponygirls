import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum RefreshHealth {
    Healthy = "Healthy",
    Due = "Due",
    Uncertain = "Uncertain",
    Failed = "Failed"
}

export const RefreshHealth_values: ReadonlyArray<RefreshHealth> = [
    RefreshHealth.Healthy,
    RefreshHealth.Due,
    RefreshHealth.Uncertain,
    RefreshHealth.Failed
] as const;

export function RefreshHealth_parse(s: string): RefreshHealth {
    const found = RefreshHealth_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown RefreshHealth variant: " + s);
    }
    return found;
}

export class RefreshHealth_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RefreshHealth): unknown {
        if (this !== RefreshHealth_JsonCodec.lazyInstance.value) {
          return RefreshHealth_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RefreshHealth {
        if (this !== RefreshHealth_JsonCodec .lazyInstance.value) {
            return RefreshHealth_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return RefreshHealth_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RefreshHealth_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RefreshHealth_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RefreshHealth'
    public baboonTypeIdentifier() {
        return RefreshHealth_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RefreshHealth_JsonCodec())
    public static get instance(): RefreshHealth_JsonCodec {
        return RefreshHealth_JsonCodec.lazyInstance.value
    }
}

export class RefreshHealth_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RefreshHealth, writer: BaboonBinWriter): void {
        if (this !== RefreshHealth_UEBACodec.lazyInstance.value) {
            RefreshHealth_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Healthy": BinTools.writeByte(writer, 0); break;
                case "Due": BinTools.writeByte(writer, 1); break;
                case "Uncertain": BinTools.writeByte(writer, 2); break;
                case "Failed": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RefreshHealth {
        if (this !== RefreshHealth_UEBACodec .lazyInstance.value) {
            return RefreshHealth_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Healthy" as RefreshHealth;
                case 1: return "Due" as RefreshHealth;
                case 2: return "Uncertain" as RefreshHealth;
                case 3: return "Failed" as RefreshHealth;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return RefreshHealth_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'rites.api'
    public baboonDomainIdentifier() {
        return RefreshHealth_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'rites.api/:#RefreshHealth'
    public baboonTypeIdentifier() {
        return RefreshHealth_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RefreshHealth_UEBACodec())
    public static get instance(): RefreshHealth_UEBACodec {
        return RefreshHealth_UEBACodec.lazyInstance.value
    }
}