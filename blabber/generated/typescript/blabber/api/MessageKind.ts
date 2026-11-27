import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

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