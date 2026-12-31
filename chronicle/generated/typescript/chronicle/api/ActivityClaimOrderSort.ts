import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ActivityClaimOrderSort {
    WaitingSince = "WaitingSince",
    JobClass = "JobClass",
    WaitingReason = "WaitingReason"
}

export const ActivityClaimOrderSort_values: ReadonlyArray<ActivityClaimOrderSort> = [
    ActivityClaimOrderSort.WaitingSince,
    ActivityClaimOrderSort.JobClass,
    ActivityClaimOrderSort.WaitingReason
] as const;

export function ActivityClaimOrderSort_parse(s: string): ActivityClaimOrderSort {
    const found = ActivityClaimOrderSort_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ActivityClaimOrderSort variant: " + s);
    }
    return found;
}

export class ActivityClaimOrderSort_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityClaimOrderSort): unknown {
        if (this !== ActivityClaimOrderSort_JsonCodec.lazyInstance.value) {
          return ActivityClaimOrderSort_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityClaimOrderSort {
        if (this !== ActivityClaimOrderSort_JsonCodec .lazyInstance.value) {
            return ActivityClaimOrderSort_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ActivityClaimOrderSort_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityClaimOrderSort_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityClaimOrderSort_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityClaimOrderSort'
    public baboonTypeIdentifier() {
        return ActivityClaimOrderSort_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityClaimOrderSort_JsonCodec())
    public static get instance(): ActivityClaimOrderSort_JsonCodec {
        return ActivityClaimOrderSort_JsonCodec.lazyInstance.value
    }
}

export class ActivityClaimOrderSort_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityClaimOrderSort, writer: BaboonBinWriter): void {
        if (this !== ActivityClaimOrderSort_UEBACodec.lazyInstance.value) {
            ActivityClaimOrderSort_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "WaitingSince": BinTools.writeByte(writer, 0); break;
                case "JobClass": BinTools.writeByte(writer, 1); break;
                case "WaitingReason": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityClaimOrderSort {
        if (this !== ActivityClaimOrderSort_UEBACodec .lazyInstance.value) {
            return ActivityClaimOrderSort_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "WaitingSince" as ActivityClaimOrderSort;
                case 1: return "JobClass" as ActivityClaimOrderSort;
                case 2: return "WaitingReason" as ActivityClaimOrderSort;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityClaimOrderSort_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityClaimOrderSort_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityClaimOrderSort'
    public baboonTypeIdentifier() {
        return ActivityClaimOrderSort_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityClaimOrderSort_UEBACodec())
    public static get instance(): ActivityClaimOrderSort_UEBACodec {
        return ActivityClaimOrderSort_UEBACodec.lazyInstance.value
    }
}