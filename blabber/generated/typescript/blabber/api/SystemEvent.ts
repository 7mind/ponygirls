import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum SystemEvent {
    Topic = "Topic",
    Archived = "Archived",
    Unarchived = "Unarchived"
}

export const SystemEvent_values: ReadonlyArray<SystemEvent> = [
    SystemEvent.Topic,
    SystemEvent.Archived,
    SystemEvent.Unarchived
] as const;

export function SystemEvent_parse(s: string): SystemEvent {
    const found = SystemEvent_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown SystemEvent variant: " + s);
    }
    return found;
}

export class SystemEvent_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SystemEvent): unknown {
        if (this !== SystemEvent_JsonCodec.lazyInstance.value) {
          return SystemEvent_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SystemEvent {
        if (this !== SystemEvent_JsonCodec .lazyInstance.value) {
            return SystemEvent_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return SystemEvent_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SystemEvent_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SystemEvent_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SystemEvent'
    public baboonTypeIdentifier() {
        return SystemEvent_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SystemEvent_JsonCodec())
    public static get instance(): SystemEvent_JsonCodec {
        return SystemEvent_JsonCodec.lazyInstance.value
    }
}