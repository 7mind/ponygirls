import {BaboonCodecContext, BaboonDecoderFailure, Lazy} from '../../BaboonSharedRuntime.js'

export enum FindEvidenceKind {
    Words = "Words",
    Meaning = "Meaning"
}

export const FindEvidenceKind_values: ReadonlyArray<FindEvidenceKind> = [
    FindEvidenceKind.Words,
    FindEvidenceKind.Meaning
] as const;

export function FindEvidenceKind_parse(s: string): FindEvidenceKind {
    const found = FindEvidenceKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown FindEvidenceKind variant: " + s);
    }
    return found;
}

export class FindEvidenceKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindEvidenceKind): unknown {
        if (this !== FindEvidenceKind_JsonCodec.lazyInstance.value) {
          return FindEvidenceKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindEvidenceKind {
        if (this !== FindEvidenceKind_JsonCodec .lazyInstance.value) {
            return FindEvidenceKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return FindEvidenceKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindEvidenceKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindEvidenceKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindEvidenceKind'
    public baboonTypeIdentifier() {
        return FindEvidenceKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindEvidenceKind_JsonCodec())
    public static get instance(): FindEvidenceKind_JsonCodec {
        return FindEvidenceKind_JsonCodec.lazyInstance.value
    }
}