import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Presence {
    Online = "Online",
    Away = "Away",
    Left = "Left"
}

export const Presence_values: ReadonlyArray<Presence> = [
    Presence.Online,
    Presence.Away,
    Presence.Left
] as const;

export function Presence_parse(s: string): Presence {
    const found = Presence_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Presence variant: " + s);
    }
    return found;
}

export class Presence_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Presence): unknown {
        if (this !== Presence_JsonCodec.lazyInstance.value) {
          return Presence_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Presence {
        if (this !== Presence_JsonCodec .lazyInstance.value) {
            return Presence_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Presence_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Presence_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Presence_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Presence'
    public baboonTypeIdentifier() {
        return Presence_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Presence_JsonCodec())
    public static get instance(): Presence_JsonCodec {
        return Presence_JsonCodec.lazyInstance.value
    }
}

export class Presence_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Presence, writer: BaboonBinWriter): void {
        if (this !== Presence_UEBACodec.lazyInstance.value) {
            Presence_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Online": BinTools.writeByte(writer, 0); break;
                case "Away": BinTools.writeByte(writer, 1); break;
                case "Left": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Presence {
        if (this !== Presence_UEBACodec .lazyInstance.value) {
            return Presence_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Online" as Presence;
                case 1: return "Away" as Presence;
                case 2: return "Left" as Presence;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Presence_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Presence_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Presence'
    public baboonTypeIdentifier() {
        return Presence_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Presence_UEBACodec())
    public static get instance(): Presence_UEBACodec {
        return Presence_UEBACodec.lazyInstance.value
    }
}