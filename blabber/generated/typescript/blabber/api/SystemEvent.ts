import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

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

export class SystemEvent_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SystemEvent, writer: BaboonBinWriter): void {
        if (this !== SystemEvent_UEBACodec.lazyInstance.value) {
            SystemEvent_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Topic": BinTools.writeByte(writer, 0); break;
                case "Archived": BinTools.writeByte(writer, 1); break;
                case "Unarchived": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SystemEvent {
        if (this !== SystemEvent_UEBACodec .lazyInstance.value) {
            return SystemEvent_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Topic" as SystemEvent;
                case 1: return "Archived" as SystemEvent;
                case 2: return "Unarchived" as SystemEvent;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SystemEvent_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SystemEvent_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SystemEvent'
    public baboonTypeIdentifier() {
        return SystemEvent_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SystemEvent_UEBACodec())
    public static get instance(): SystemEvent_UEBACodec {
        return SystemEvent_UEBACodec.lazyInstance.value
    }
}