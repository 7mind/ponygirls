import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ActivityJobSort {
    LastTimestamp = "LastTimestamp",
    Title = "Title",
    Collector = "Collector",
    State = "State",
    Revision = "Revision",
    Profile = "Profile",
    Attempts = "Attempts",
    CompletedWindows = "CompletedWindows",
    TotalWindows = "TotalWindows",
    LeaseExpiresAt = "LeaseExpiresAt",
    LeaseState = "LeaseState",
    Reason = "Reason",
    Classification = "Classification",
    JobId = "JobId",
    SessionId = "SessionId"
}

export const ActivityJobSort_values: ReadonlyArray<ActivityJobSort> = [
    ActivityJobSort.LastTimestamp,
    ActivityJobSort.Title,
    ActivityJobSort.Collector,
    ActivityJobSort.State,
    ActivityJobSort.Revision,
    ActivityJobSort.Profile,
    ActivityJobSort.Attempts,
    ActivityJobSort.CompletedWindows,
    ActivityJobSort.TotalWindows,
    ActivityJobSort.LeaseExpiresAt,
    ActivityJobSort.LeaseState,
    ActivityJobSort.Reason,
    ActivityJobSort.Classification,
    ActivityJobSort.JobId,
    ActivityJobSort.SessionId
] as const;

export function ActivityJobSort_parse(s: string): ActivityJobSort {
    const found = ActivityJobSort_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ActivityJobSort variant: " + s);
    }
    return found;
}

export class ActivityJobSort_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobSort): unknown {
        if (this !== ActivityJobSort_JsonCodec.lazyInstance.value) {
          return ActivityJobSort_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityJobSort {
        if (this !== ActivityJobSort_JsonCodec .lazyInstance.value) {
            return ActivityJobSort_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ActivityJobSort_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobSort_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobSort_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobSort'
    public baboonTypeIdentifier() {
        return ActivityJobSort_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobSort_JsonCodec())
    public static get instance(): ActivityJobSort_JsonCodec {
        return ActivityJobSort_JsonCodec.lazyInstance.value
    }
}

export class ActivityJobSort_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobSort, writer: BaboonBinWriter): void {
        if (this !== ActivityJobSort_UEBACodec.lazyInstance.value) {
            ActivityJobSort_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "LastTimestamp": BinTools.writeByte(writer, 0); break;
                case "Title": BinTools.writeByte(writer, 1); break;
                case "Collector": BinTools.writeByte(writer, 2); break;
                case "State": BinTools.writeByte(writer, 3); break;
                case "Revision": BinTools.writeByte(writer, 4); break;
                case "Profile": BinTools.writeByte(writer, 5); break;
                case "Attempts": BinTools.writeByte(writer, 6); break;
                case "CompletedWindows": BinTools.writeByte(writer, 7); break;
                case "TotalWindows": BinTools.writeByte(writer, 8); break;
                case "LeaseExpiresAt": BinTools.writeByte(writer, 9); break;
                case "LeaseState": BinTools.writeByte(writer, 10); break;
                case "Reason": BinTools.writeByte(writer, 11); break;
                case "Classification": BinTools.writeByte(writer, 12); break;
                case "JobId": BinTools.writeByte(writer, 13); break;
                case "SessionId": BinTools.writeByte(writer, 14); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityJobSort {
        if (this !== ActivityJobSort_UEBACodec .lazyInstance.value) {
            return ActivityJobSort_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "LastTimestamp" as ActivityJobSort;
                case 1: return "Title" as ActivityJobSort;
                case 2: return "Collector" as ActivityJobSort;
                case 3: return "State" as ActivityJobSort;
                case 4: return "Revision" as ActivityJobSort;
                case 5: return "Profile" as ActivityJobSort;
                case 6: return "Attempts" as ActivityJobSort;
                case 7: return "CompletedWindows" as ActivityJobSort;
                case 8: return "TotalWindows" as ActivityJobSort;
                case 9: return "LeaseExpiresAt" as ActivityJobSort;
                case 10: return "LeaseState" as ActivityJobSort;
                case 11: return "Reason" as ActivityJobSort;
                case 12: return "Classification" as ActivityJobSort;
                case 13: return "JobId" as ActivityJobSort;
                case 14: return "SessionId" as ActivityJobSort;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobSort_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobSort_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobSort'
    public baboonTypeIdentifier() {
        return ActivityJobSort_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobSort_UEBACodec())
    public static get instance(): ActivityJobSort_UEBACodec {
        return ActivityJobSort_UEBACodec.lazyInstance.value
    }
}