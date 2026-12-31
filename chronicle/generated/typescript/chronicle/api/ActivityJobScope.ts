import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ActivityJobScope {
    Current = "Current",
    Historical = "Historical",
    All = "All"
}

export const ActivityJobScope_values: ReadonlyArray<ActivityJobScope> = [
    ActivityJobScope.Current,
    ActivityJobScope.Historical,
    ActivityJobScope.All
] as const;

export function ActivityJobScope_parse(s: string): ActivityJobScope {
    const found = ActivityJobScope_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ActivityJobScope variant: " + s);
    }
    return found;
}

export class ActivityJobScope_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobScope): unknown {
        if (this !== ActivityJobScope_JsonCodec.lazyInstance.value) {
          return ActivityJobScope_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityJobScope {
        if (this !== ActivityJobScope_JsonCodec .lazyInstance.value) {
            return ActivityJobScope_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ActivityJobScope_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobScope_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobScope_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobScope'
    public baboonTypeIdentifier() {
        return ActivityJobScope_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobScope_JsonCodec())
    public static get instance(): ActivityJobScope_JsonCodec {
        return ActivityJobScope_JsonCodec.lazyInstance.value
    }
}

export class ActivityJobScope_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobScope, writer: BaboonBinWriter): void {
        if (this !== ActivityJobScope_UEBACodec.lazyInstance.value) {
            ActivityJobScope_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Current": BinTools.writeByte(writer, 0); break;
                case "Historical": BinTools.writeByte(writer, 1); break;
                case "All": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityJobScope {
        if (this !== ActivityJobScope_UEBACodec .lazyInstance.value) {
            return ActivityJobScope_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Current" as ActivityJobScope;
                case 1: return "Historical" as ActivityJobScope;
                case 2: return "All" as ActivityJobScope;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobScope_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobScope_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobScope'
    public baboonTypeIdentifier() {
        return ActivityJobScope_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobScope_UEBACodec())
    public static get instance(): ActivityJobScope_UEBACodec {
        return ActivityJobScope_UEBACodec.lazyInstance.value
    }
}