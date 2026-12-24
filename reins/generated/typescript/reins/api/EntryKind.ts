import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum EntryKind {
    User = "User",
    Assistant = "Assistant",
    Thinking = "Thinking",
    Call = "Call",
    Output = "Output",
    Note = "Note"
}

export const EntryKind_values: ReadonlyArray<EntryKind> = [
    EntryKind.User,
    EntryKind.Assistant,
    EntryKind.Thinking,
    EntryKind.Call,
    EntryKind.Output,
    EntryKind.Note
] as const;

export function EntryKind_parse(s: string): EntryKind {
    const found = EntryKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown EntryKind variant: " + s);
    }
    return found;
}

export class EntryKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: EntryKind): unknown {
        if (this !== EntryKind_JsonCodec.lazyInstance.value) {
          return EntryKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): EntryKind {
        if (this !== EntryKind_JsonCodec .lazyInstance.value) {
            return EntryKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return EntryKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return EntryKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return EntryKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#EntryKind'
    public baboonTypeIdentifier() {
        return EntryKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EntryKind_JsonCodec())
    public static get instance(): EntryKind_JsonCodec {
        return EntryKind_JsonCodec.lazyInstance.value
    }
}