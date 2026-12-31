import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum JobState {
    Queued = "Queued",
    Running = "Running",
    Failed = "Failed",
    Complete = "Complete"
}

export const JobState_values: ReadonlyArray<JobState> = [
    JobState.Queued,
    JobState.Running,
    JobState.Failed,
    JobState.Complete
] as const;

export function JobState_parse(s: string): JobState {
    const found = JobState_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown JobState variant: " + s);
    }
    return found;
}

export class JobState_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JobState): unknown {
        if (this !== JobState_JsonCodec.lazyInstance.value) {
          return JobState_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JobState {
        if (this !== JobState_JsonCodec .lazyInstance.value) {
            return JobState_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return JobState_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobState_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobState_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobState'
    public baboonTypeIdentifier() {
        return JobState_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JobState_JsonCodec())
    public static get instance(): JobState_JsonCodec {
        return JobState_JsonCodec.lazyInstance.value
    }
}

export class JobState_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: JobState, writer: BaboonBinWriter): void {
        if (this !== JobState_UEBACodec.lazyInstance.value) {
            JobState_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Queued": BinTools.writeByte(writer, 0); break;
                case "Running": BinTools.writeByte(writer, 1); break;
                case "Failed": BinTools.writeByte(writer, 2); break;
                case "Complete": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): JobState {
        if (this !== JobState_UEBACodec .lazyInstance.value) {
            return JobState_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Queued" as JobState;
                case 1: return "Running" as JobState;
                case 2: return "Failed" as JobState;
                case 3: return "Complete" as JobState;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return JobState_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return JobState_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#JobState'
    public baboonTypeIdentifier() {
        return JobState_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JobState_UEBACodec())
    public static get instance(): JobState_UEBACodec {
        return JobState_UEBACodec.lazyInstance.value
    }
}