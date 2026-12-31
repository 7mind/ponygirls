import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Failure {
    Offline = "Offline",
    Conflict = "Conflict",
    Invalid = "Invalid",
    Unavailable = "Unavailable",
    Uncertain = "Uncertain",
    NotFound = "NotFound",
    Busy = "Busy"
}

export const Failure_values: ReadonlyArray<Failure> = [
    Failure.Offline,
    Failure.Conflict,
    Failure.Invalid,
    Failure.Unavailable,
    Failure.Uncertain,
    Failure.NotFound,
    Failure.Busy
] as const;

export function Failure_parse(s: string): Failure {
    const found = Failure_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Failure variant: " + s);
    }
    return found;
}

export class Failure_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure): unknown {
        if (this !== Failure_JsonCodec.lazyInstance.value) {
          return Failure_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure {
        if (this !== Failure_JsonCodec .lazyInstance.value) {
            return Failure_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Failure_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Failure_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Failure_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_JsonCodec())
    public static get instance(): Failure_JsonCodec {
        return Failure_JsonCodec.lazyInstance.value
    }
}

export class Failure_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Failure, writer: BaboonBinWriter): void {
        if (this !== Failure_UEBACodec.lazyInstance.value) {
            Failure_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Offline": BinTools.writeByte(writer, 0); break;
                case "Conflict": BinTools.writeByte(writer, 1); break;
                case "Invalid": BinTools.writeByte(writer, 2); break;
                case "Unavailable": BinTools.writeByte(writer, 3); break;
                case "Uncertain": BinTools.writeByte(writer, 4); break;
                case "NotFound": BinTools.writeByte(writer, 5); break;
                case "Busy": BinTools.writeByte(writer, 6); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Failure {
        if (this !== Failure_UEBACodec .lazyInstance.value) {
            return Failure_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Offline" as Failure;
                case 1: return "Conflict" as Failure;
                case 2: return "Invalid" as Failure;
                case 3: return "Unavailable" as Failure;
                case 4: return "Uncertain" as Failure;
                case 5: return "NotFound" as Failure;
                case 6: return "Busy" as Failure;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Failure_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Failure_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_UEBACodec())
    public static get instance(): Failure_UEBACodec {
        return Failure_UEBACodec.lazyInstance.value
    }
}