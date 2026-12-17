import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum Failure {
    Offline = "Offline",
    Conflict = "Conflict",
    Invalid = "Invalid",
    Unavailable = "Unavailable",
    Uncertain = "Uncertain",
    NotFound = "NotFound",
    Busy = "Busy"
}

export const Failure_values: ReadonlyArray<Failure> = [
    Failure.Offline,
    Failure.Conflict,
    Failure.Invalid,
    Failure.Unavailable,
    Failure.Uncertain,
    Failure.NotFound,
    Failure.Busy
] as const;

export function Failure_parse(s: string): Failure {
    const found = Failure_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown Failure variant: " + s);
    }
    return found;
}

export class Failure_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Failure): unknown {
        if (this !== Failure_JsonCodec.lazyInstance.value) {
          return Failure_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Failure {
        if (this !== Failure_JsonCodec .lazyInstance.value) {
            return Failure_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return Failure_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return Failure_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return Failure_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#Failure'
    public baboonTypeIdentifier() {
        return Failure_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Failure_JsonCodec())
    public static get instance(): Failure_JsonCodec {
        return Failure_JsonCodec.lazyInstance.value
    }
}