import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum Outlook {
    Busy = "Busy",
    Idle = "Idle",
    IdleNoWake = "IdleNoWake",
    BudgetSpent = "BudgetSpent",
    BudgetRestored = "BudgetRestored",
    Held = "Held",
    BlockedOnUser = "BlockedOnUser",
    Away = "Away",
    NotAccepting = "NotAccepting",
    Present = "Present",
    Unknown = "Unknown"
}

export const Outlook_values: ReadonlyArray<Outlook> = [
    Outlook.Busy,
    Outlook.Idle,
    Outlook.IdleNoWake,
    Outlook.BudgetSpent,
    Outlook.BudgetRestored,
    Outlook.Held,
    Outlook.BlockedOnUser,
    Outlook.Away,
    Outlook.NotAccepting,
    Outlook.Present,
    Outlook.Unknown
] as const;

export function Outlook_parse(s: string): Outlook {
    const found = Outlook_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Outlook variant: " + s);
    }
    return found;
}

export class Outlook_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Outlook): unknown {
        if (this !== Outlook_JsonCodec.lazyInstance.value) {
          return Outlook_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Outlook {
        if (this !== Outlook_JsonCodec .lazyInstance.value) {
            return Outlook_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Outlook_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Outlook_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Outlook_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Outlook'
    public baboonTypeIdentifier() {
        return Outlook_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Outlook_JsonCodec())
    public static get instance(): Outlook_JsonCodec {
        return Outlook_JsonCodec.lazyInstance.value
    }
}