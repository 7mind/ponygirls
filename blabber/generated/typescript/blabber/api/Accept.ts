import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum Accept {
    Room = "Room",
    Own = "Own"
}

export const Accept_values: ReadonlyArray<Accept> = [
    Accept.Room,
    Accept.Own
] as const;

export function Accept_parse(s: string): Accept {
    const found = Accept_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Accept variant: " + s);
    }
    return found;
}

export class Accept_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Accept): unknown {
        if (this !== Accept_JsonCodec.lazyInstance.value) {
          return Accept_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Accept {
        if (this !== Accept_JsonCodec .lazyInstance.value) {
            return Accept_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Accept_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Accept_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Accept_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Accept'
    public baboonTypeIdentifier() {
        return Accept_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Accept_JsonCodec())
    public static get instance(): Accept_JsonCodec {
        return Accept_JsonCodec.lazyInstance.value
    }
}

export class Accept_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Accept, writer: BaboonBinWriter): void {
        if (this !== Accept_UEBACodec.lazyInstance.value) {
            Accept_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Room": BinTools.writeByte(writer, 0); break;
                case "Own": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Accept {
        if (this !== Accept_UEBACodec .lazyInstance.value) {
            return Accept_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Room" as Accept;
                case 1: return "Own" as Accept;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return Accept_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return Accept_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#Accept'
    public baboonTypeIdentifier() {
        return Accept_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Accept_UEBACodec())
    public static get instance(): Accept_UEBACodec {
        return Accept_UEBACodec.lazyInstance.value
    }
}