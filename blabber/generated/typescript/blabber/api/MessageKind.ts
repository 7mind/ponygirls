import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum MessageKind {
    Chat = "Chat",
    System = "System"
}

export const MessageKind_values: ReadonlyArray<MessageKind> = [
    MessageKind.Chat,
    MessageKind.System
] as const;

export function MessageKind_parse(s: string): MessageKind {
    const found = MessageKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown MessageKind variant: " + s);
    }
    return found;
}

export class MessageKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: MessageKind): unknown {
        if (this !== MessageKind_JsonCodec.lazyInstance.value) {
          return MessageKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): MessageKind {
        if (this !== MessageKind_JsonCodec .lazyInstance.value) {
            return MessageKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return MessageKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MessageKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MessageKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MessageKind'
    public baboonTypeIdentifier() {
        return MessageKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageKind_JsonCodec())
    public static get instance(): MessageKind_JsonCodec {
        return MessageKind_JsonCodec.lazyInstance.value
    }
}

export class MessageKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: MessageKind, writer: BaboonBinWriter): void {
        if (this !== MessageKind_UEBACodec.lazyInstance.value) {
            MessageKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Chat": BinTools.writeByte(writer, 0); break;
                case "System": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): MessageKind {
        if (this !== MessageKind_UEBACodec .lazyInstance.value) {
            return MessageKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Chat" as MessageKind;
                case 1: return "System" as MessageKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return MessageKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return MessageKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#MessageKind'
    public baboonTypeIdentifier() {
        return MessageKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new MessageKind_UEBACodec())
    public static get instance(): MessageKind_UEBACodec {
        return MessageKind_UEBACodec.lazyInstance.value
    }
}