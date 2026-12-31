import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ActivityJobClass {
    Current = "Current",
    SupersededRevision = "SupersededRevision",
    ObsoleteProfile = "ObsoleteProfile",
    SupersededRevisionAndProfile = "SupersededRevisionAndProfile"
}

export const ActivityJobClass_values: ReadonlyArray<ActivityJobClass> = [
    ActivityJobClass.Current,
    ActivityJobClass.SupersededRevision,
    ActivityJobClass.ObsoleteProfile,
    ActivityJobClass.SupersededRevisionAndProfile
] as const;

export function ActivityJobClass_parse(s: string): ActivityJobClass {
    const found = ActivityJobClass_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ActivityJobClass variant: " + s);
    }
    return found;
}

export class ActivityJobClass_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobClass): unknown {
        if (this !== ActivityJobClass_JsonCodec.lazyInstance.value) {
          return ActivityJobClass_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityJobClass {
        if (this !== ActivityJobClass_JsonCodec .lazyInstance.value) {
            return ActivityJobClass_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ActivityJobClass_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobClass_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobClass_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobClass'
    public baboonTypeIdentifier() {
        return ActivityJobClass_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobClass_JsonCodec())
    public static get instance(): ActivityJobClass_JsonCodec {
        return ActivityJobClass_JsonCodec.lazyInstance.value
    }
}

export class ActivityJobClass_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobClass, writer: BaboonBinWriter): void {
        if (this !== ActivityJobClass_UEBACodec.lazyInstance.value) {
            ActivityJobClass_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Current": BinTools.writeByte(writer, 0); break;
                case "SupersededRevision": BinTools.writeByte(writer, 1); break;
                case "ObsoleteProfile": BinTools.writeByte(writer, 2); break;
                case "SupersededRevisionAndProfile": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityJobClass {
        if (this !== ActivityJobClass_UEBACodec .lazyInstance.value) {
            return ActivityJobClass_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Current" as ActivityJobClass;
                case 1: return "SupersededRevision" as ActivityJobClass;
                case 2: return "ObsoleteProfile" as ActivityJobClass;
                case 3: return "SupersededRevisionAndProfile" as ActivityJobClass;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobClass_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobClass_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobClass'
    public baboonTypeIdentifier() {
        return ActivityJobClass_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobClass_UEBACodec())
    public static get instance(): ActivityJobClass_UEBACodec {
        return ActivityJobClass_UEBACodec.lazyInstance.value
    }
}