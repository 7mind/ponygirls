import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Activity {
    Unknown = "Unknown",
    Busy = "Busy",
    Idle = "Idle",
    IdleNoWake = "IdleNoWake",
    IdleBudgetSpent = "IdleBudgetSpent",
    IdleHeld = "IdleHeld",
    BlockedOnUser = "BlockedOnUser"
}

export const Activity_values: ReadonlyArray<Activity> = [
    Activity.Unknown,
    Activity.Busy,
    Activity.Idle,
    Activity.IdleNoWake,
    Activity.IdleBudgetSpent,
    Activity.IdleHeld,
    Activity.BlockedOnUser
] as const;

export function Activity_parse(s: string): Activity {
    const found = Activity_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Activity variant: " + s);
    }
    return found;
}

export class Activity_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Activity): unknown {
        if (this !== Activity_JsonCodec.lazyInstance.value) {
          return Activity_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Activity {
        if (this !== Activity_JsonCodec .lazyInstance.value) {
            return Activity_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Activity_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Activity_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Activity_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Activity'
    public baboonTypeIdentifier() {
        return Activity_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Activity_JsonCodec())
    public static get instance(): Activity_JsonCodec {
        return Activity_JsonCodec.lazyInstance.value
    }
}

export class Activity_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Activity, writer: BaboonBinWriter): void {
        if (this !== Activity_UEBACodec.lazyInstance.value) {
            Activity_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Unknown": BinTools.writeByte(writer, 0); break;
                case "Busy": BinTools.writeByte(writer, 1); break;
                case "Idle": BinTools.writeByte(writer, 2); break;
                case "IdleNoWake": BinTools.writeByte(writer, 3); break;
                case "IdleBudgetSpent": BinTools.writeByte(writer, 4); break;
                case "IdleHeld": BinTools.writeByte(writer, 5); break;
                case "BlockedOnUser": BinTools.writeByte(writer, 6); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Activity {
        if (this !== Activity_UEBACodec .lazyInstance.value) {
            return Activity_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Unknown" as Activity;
                case 1: return "Busy" as Activity;
                case 2: return "Idle" as Activity;
                case 3: return "IdleNoWake" as Activity;
                case 4: return "IdleBudgetSpent" as Activity;
                case 5: return "IdleHeld" as Activity;
                case 6: return "BlockedOnUser" as Activity;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Activity_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Activity_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Activity'
    public baboonTypeIdentifier() {
        return Activity_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Activity_UEBACodec())
    public static get instance(): Activity_UEBACodec {
        return Activity_UEBACodec.lazyInstance.value
    }
}