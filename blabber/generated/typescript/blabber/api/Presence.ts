import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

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