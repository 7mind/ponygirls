import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum JudgmentKind {
    Accept = "Accept",
    RequestCorrection = "RequestCorrection",
    NeedEvidence = "NeedEvidence",
    ReviseIntent = "ReviseIntent"
}

export const JudgmentKind_values: ReadonlyArray<JudgmentKind> = [
    JudgmentKind.Accept,
    JudgmentKind.RequestCorrection,
    JudgmentKind.NeedEvidence,
    JudgmentKind.ReviseIntent
] as const;

export function JudgmentKind_parse(s: string): JudgmentKind {
    const found = JudgmentKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown JudgmentKind variant: " + s);
    }
    return found;
}

export class JudgmentKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: JudgmentKind): unknown {
        if (this !== JudgmentKind_JsonCodec.lazyInstance.value) {
          return JudgmentKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): JudgmentKind {
        if (this !== JudgmentKind_JsonCodec .lazyInstance.value) {
            return JudgmentKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return JudgmentKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentKind'
    public baboonTypeIdentifier() {
        return JudgmentKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JudgmentKind_JsonCodec())
    public static get instance(): JudgmentKind_JsonCodec {
        return JudgmentKind_JsonCodec.lazyInstance.value
    }
}

export class JudgmentKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: JudgmentKind, writer: BaboonBinWriter): void {
        if (this !== JudgmentKind_UEBACodec.lazyInstance.value) {
            JudgmentKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Accept": BinTools.writeByte(writer, 0); break;
                case "RequestCorrection": BinTools.writeByte(writer, 1); break;
                case "NeedEvidence": BinTools.writeByte(writer, 2); break;
                case "ReviseIntent": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): JudgmentKind {
        if (this !== JudgmentKind_UEBACodec .lazyInstance.value) {
            return JudgmentKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Accept" as JudgmentKind;
                case 1: return "RequestCorrection" as JudgmentKind;
                case 2: return "NeedEvidence" as JudgmentKind;
                case 3: return "ReviseIntent" as JudgmentKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return JudgmentKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return JudgmentKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#JudgmentKind'
    public baboonTypeIdentifier() {
        return JudgmentKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new JudgmentKind_UEBACodec())
    public static get instance(): JudgmentKind_UEBACodec {
        return JudgmentKind_UEBACodec.lazyInstance.value
    }
}