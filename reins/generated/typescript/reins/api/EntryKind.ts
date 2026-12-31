import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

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

export class EntryKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: EntryKind, writer: BaboonBinWriter): void {
        if (this !== EntryKind_UEBACodec.lazyInstance.value) {
            EntryKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "User": BinTools.writeByte(writer, 0); break;
                case "Assistant": BinTools.writeByte(writer, 1); break;
                case "Thinking": BinTools.writeByte(writer, 2); break;
                case "Call": BinTools.writeByte(writer, 3); break;
                case "Output": BinTools.writeByte(writer, 4); break;
                case "Note": BinTools.writeByte(writer, 5); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): EntryKind {
        if (this !== EntryKind_UEBACodec .lazyInstance.value) {
            return EntryKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "User" as EntryKind;
                case 1: return "Assistant" as EntryKind;
                case 2: return "Thinking" as EntryKind;
                case 3: return "Call" as EntryKind;
                case 4: return "Output" as EntryKind;
                case 5: return "Note" as EntryKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return EntryKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'reins.api'
    public baboonDomainIdentifier() {
        return EntryKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'reins.api/:#EntryKind'
    public baboonTypeIdentifier() {
        return EntryKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new EntryKind_UEBACodec())
    public static get instance(): EntryKind_UEBACodec {
        return EntryKind_UEBACodec.lazyInstance.value
    }
}