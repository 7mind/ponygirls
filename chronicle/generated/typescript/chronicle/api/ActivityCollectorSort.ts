import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ActivityCollectorSort {
    CollectorId = "CollectorId",
    Phase = "Phase",
    Freshness = "Freshness",
    ReceivedAt = "ReceivedAt",
    ArchiveHeads = "ArchiveHeads",
    HeadsWithoutTargetJob = "HeadsWithoutTargetJob",
    CurrentTotal = "CurrentTotal",
    CurrentQueued = "CurrentQueued",
    CurrentRunning = "CurrentRunning",
    CurrentFailed = "CurrentFailed",
    CurrentComplete = "CurrentComplete",
    CurrentActiveRunning = "CurrentActiveRunning",
    CurrentExpiredRunning = "CurrentExpiredRunning",
    CurrentUnleasedRunning = "CurrentUnleasedRunning",
    HistoricalTotal = "HistoricalTotal",
    HistoricalQueued = "HistoricalQueued",
    HistoricalRunning = "HistoricalRunning",
    HistoricalFailed = "HistoricalFailed",
    HistoricalComplete = "HistoricalComplete",
    HistoricalActiveRunning = "HistoricalActiveRunning",
    HistoricalExpiredRunning = "HistoricalExpiredRunning",
    HistoricalUnleasedRunning = "HistoricalUnleasedRunning"
}

export const ActivityCollectorSort_values: ReadonlyArray<ActivityCollectorSort> = [
    ActivityCollectorSort.CollectorId,
    ActivityCollectorSort.Phase,
    ActivityCollectorSort.Freshness,
    ActivityCollectorSort.ReceivedAt,
    ActivityCollectorSort.ArchiveHeads,
    ActivityCollectorSort.HeadsWithoutTargetJob,
    ActivityCollectorSort.CurrentTotal,
    ActivityCollectorSort.CurrentQueued,
    ActivityCollectorSort.CurrentRunning,
    ActivityCollectorSort.CurrentFailed,
    ActivityCollectorSort.CurrentComplete,
    ActivityCollectorSort.CurrentActiveRunning,
    ActivityCollectorSort.CurrentExpiredRunning,
    ActivityCollectorSort.CurrentUnleasedRunning,
    ActivityCollectorSort.HistoricalTotal,
    ActivityCollectorSort.HistoricalQueued,
    ActivityCollectorSort.HistoricalRunning,
    ActivityCollectorSort.HistoricalFailed,
    ActivityCollectorSort.HistoricalComplete,
    ActivityCollectorSort.HistoricalActiveRunning,
    ActivityCollectorSort.HistoricalExpiredRunning,
    ActivityCollectorSort.HistoricalUnleasedRunning
] as const;

export function ActivityCollectorSort_parse(s: string): ActivityCollectorSort {
    const found = ActivityCollectorSort_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ActivityCollectorSort variant: " + s);
    }
    return found;
}

export class ActivityCollectorSort_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityCollectorSort): unknown {
        if (this !== ActivityCollectorSort_JsonCodec.lazyInstance.value) {
          return ActivityCollectorSort_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityCollectorSort {
        if (this !== ActivityCollectorSort_JsonCodec .lazyInstance.value) {
            return ActivityCollectorSort_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ActivityCollectorSort_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityCollectorSort_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityCollectorSort_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityCollectorSort'
    public baboonTypeIdentifier() {
        return ActivityCollectorSort_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityCollectorSort_JsonCodec())
    public static get instance(): ActivityCollectorSort_JsonCodec {
        return ActivityCollectorSort_JsonCodec.lazyInstance.value
    }
}

export class ActivityCollectorSort_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityCollectorSort, writer: BaboonBinWriter): void {
        if (this !== ActivityCollectorSort_UEBACodec.lazyInstance.value) {
            ActivityCollectorSort_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "CollectorId": BinTools.writeByte(writer, 0); break;
                case "Phase": BinTools.writeByte(writer, 1); break;
                case "Freshness": BinTools.writeByte(writer, 2); break;
                case "ReceivedAt": BinTools.writeByte(writer, 3); break;
                case "ArchiveHeads": BinTools.writeByte(writer, 4); break;
                case "HeadsWithoutTargetJob": BinTools.writeByte(writer, 5); break;
                case "CurrentTotal": BinTools.writeByte(writer, 6); break;
                case "CurrentQueued": BinTools.writeByte(writer, 7); break;
                case "CurrentRunning": BinTools.writeByte(writer, 8); break;
                case "CurrentFailed": BinTools.writeByte(writer, 9); break;
                case "CurrentComplete": BinTools.writeByte(writer, 10); break;
                case "CurrentActiveRunning": BinTools.writeByte(writer, 11); break;
                case "CurrentExpiredRunning": BinTools.writeByte(writer, 12); break;
                case "CurrentUnleasedRunning": BinTools.writeByte(writer, 13); break;
                case "HistoricalTotal": BinTools.writeByte(writer, 14); break;
                case "HistoricalQueued": BinTools.writeByte(writer, 15); break;
                case "HistoricalRunning": BinTools.writeByte(writer, 16); break;
                case "HistoricalFailed": BinTools.writeByte(writer, 17); break;
                case "HistoricalComplete": BinTools.writeByte(writer, 18); break;
                case "HistoricalActiveRunning": BinTools.writeByte(writer, 19); break;
                case "HistoricalExpiredRunning": BinTools.writeByte(writer, 20); break;
                case "HistoricalUnleasedRunning": BinTools.writeByte(writer, 21); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityCollectorSort {
        if (this !== ActivityCollectorSort_UEBACodec .lazyInstance.value) {
            return ActivityCollectorSort_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "CollectorId" as ActivityCollectorSort;
                case 1: return "Phase" as ActivityCollectorSort;
                case 2: return "Freshness" as ActivityCollectorSort;
                case 3: return "ReceivedAt" as ActivityCollectorSort;
                case 4: return "ArchiveHeads" as ActivityCollectorSort;
                case 5: return "HeadsWithoutTargetJob" as ActivityCollectorSort;
                case 6: return "CurrentTotal" as ActivityCollectorSort;
                case 7: return "CurrentQueued" as ActivityCollectorSort;
                case 8: return "CurrentRunning" as ActivityCollectorSort;
                case 9: return "CurrentFailed" as ActivityCollectorSort;
                case 10: return "CurrentComplete" as ActivityCollectorSort;
                case 11: return "CurrentActiveRunning" as ActivityCollectorSort;
                case 12: return "CurrentExpiredRunning" as ActivityCollectorSort;
                case 13: return "CurrentUnleasedRunning" as ActivityCollectorSort;
                case 14: return "HistoricalTotal" as ActivityCollectorSort;
                case 15: return "HistoricalQueued" as ActivityCollectorSort;
                case 16: return "HistoricalRunning" as ActivityCollectorSort;
                case 17: return "HistoricalFailed" as ActivityCollectorSort;
                case 18: return "HistoricalComplete" as ActivityCollectorSort;
                case 19: return "HistoricalActiveRunning" as ActivityCollectorSort;
                case 20: return "HistoricalExpiredRunning" as ActivityCollectorSort;
                case 21: return "HistoricalUnleasedRunning" as ActivityCollectorSort;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityCollectorSort_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityCollectorSort_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityCollectorSort'
    public baboonTypeIdentifier() {
        return ActivityCollectorSort_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityCollectorSort_UEBACodec())
    public static get instance(): ActivityCollectorSort_UEBACodec {
        return ActivityCollectorSort_UEBACodec.lazyInstance.value
    }
}