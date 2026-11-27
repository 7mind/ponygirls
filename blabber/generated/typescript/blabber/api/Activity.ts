import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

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