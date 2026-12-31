import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum EventOrigin {
    UserMessage = "UserMessage",
    WorkerMessage = "WorkerMessage",
    ToolOutput = "ToolOutput",
    GraphCommand = "GraphCommand"
}

export const EventOrigin_values: ReadonlyArray<EventOrigin> = [
    EventOrigin.UserMessage,
    EventOrigin.WorkerMessage,
    EventOrigin.ToolOutput,
    EventOrigin.GraphCommand
] as const;

export function EventOrigin_parse(s: string): EventOrigin {
    const found = EventOrigin_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown EventOrigin variant: " + s);
    }
    return found;
}

export class EventOrigin_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: EventOrigin): unknown {
        if (this !== EventOrigin_JsonCodec.lazyInstance.value) {
          return EventOrigin_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): EventOrigin {
        if (this !== EventOrigin_JsonCodec .lazyInstance.value) {
            return EventOrigin_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return EventOrigin_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return EventOrigin_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return EventOrigin_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#EventOrigin'
    public baboonTypeIdentifier() {
        return EventOrigin_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EventOrigin_JsonCodec())
    public static get instance(): EventOrigin_JsonCodec {
        return EventOrigin_JsonCodec.lazyInstance.value
    }
}

export class EventOrigin_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: EventOrigin, writer: BaboonBinWriter): void {
        if (this !== EventOrigin_UEBACodec.lazyInstance.value) {
            EventOrigin_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "UserMessage": BinTools.writeByte(writer, 0); break;
                case "WorkerMessage": BinTools.writeByte(writer, 1); break;
                case "ToolOutput": BinTools.writeByte(writer, 2); break;
                case "GraphCommand": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): EventOrigin {
        if (this !== EventOrigin_UEBACodec .lazyInstance.value) {
            return EventOrigin_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "UserMessage" as EventOrigin;
                case 1: return "WorkerMessage" as EventOrigin;
                case 2: return "ToolOutput" as EventOrigin;
                case 3: return "GraphCommand" as EventOrigin;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return EventOrigin_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return EventOrigin_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#EventOrigin'
    public baboonTypeIdentifier() {
        return EventOrigin_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EventOrigin_UEBACodec())
    public static get instance(): EventOrigin_UEBACodec {
        return EventOrigin_UEBACodec.lazyInstance.value
    }
}