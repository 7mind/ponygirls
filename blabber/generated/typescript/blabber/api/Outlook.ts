import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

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

export class Outlook_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Outlook, writer: BaboonBinWriter): void {
        if (this !== Outlook_UEBACodec.lazyInstance.value) {
            Outlook_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Busy": BinTools.writeByte(writer, 0); break;
                case "Idle": BinTools.writeByte(writer, 1); break;
                case "IdleNoWake": BinTools.writeByte(writer, 2); break;
                case "BudgetSpent": BinTools.writeByte(writer, 3); break;
                case "BudgetRestored": BinTools.writeByte(writer, 4); break;
                case "Held": BinTools.writeByte(writer, 5); break;
                case "BlockedOnUser": BinTools.writeByte(writer, 6); break;
                case "Away": BinTools.writeByte(writer, 7); break;
                case "NotAccepting": BinTools.writeByte(writer, 8); break;
                case "Present": BinTools.writeByte(writer, 9); break;
                case "Unknown": BinTools.writeByte(writer, 10); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Outlook {
        if (this !== Outlook_UEBACodec .lazyInstance.value) {
            return Outlook_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Busy" as Outlook;
                case 1: return "Idle" as Outlook;
                case 2: return "IdleNoWake" as Outlook;
                case 3: return "BudgetSpent" as Outlook;
                case 4: return "BudgetRestored" as Outlook;
                case 5: return "Held" as Outlook;
                case 6: return "BlockedOnUser" as Outlook;
                case 7: return "Away" as Outlook;
                case 8: return "NotAccepting" as Outlook;
                case 9: return "Present" as Outlook;
                case 10: return "Unknown" as Outlook;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Outlook_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Outlook_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Outlook'
    public baboonTypeIdentifier() {
        return Outlook_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Outlook_UEBACodec())
    public static get instance(): Outlook_UEBACodec {
        return Outlook_UEBACodec.lazyInstance.value
    }
}