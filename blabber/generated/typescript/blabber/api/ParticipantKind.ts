import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum ParticipantKind {
    Agent = "Agent",
    Human = "Human"
}

export const ParticipantKind_values: ReadonlyArray<ParticipantKind> = [
    ParticipantKind.Agent,
    ParticipantKind.Human
] as const;

export function ParticipantKind_parse(s: string): ParticipantKind {
    const found = ParticipantKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ParticipantKind variant: " + s);
    }
    return found;
}

export class ParticipantKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ParticipantKind): unknown {
        if (this !== ParticipantKind_JsonCodec.lazyInstance.value) {
          return ParticipantKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ParticipantKind {
        if (this !== ParticipantKind_JsonCodec .lazyInstance.value) {
            return ParticipantKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ParticipantKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ParticipantKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return ParticipantKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#ParticipantKind'
    public baboonTypeIdentifier() {
        return ParticipantKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ParticipantKind_JsonCodec())
    public static get instance(): ParticipantKind_JsonCodec {
        return ParticipantKind_JsonCodec.lazyInstance.value
    }
}