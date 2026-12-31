import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum InputKind {
    GraphMutation = "GraphMutation",
    Capture = "Capture",
    Curation = "Curation",
    PresentationPublication = "PresentationPublication",
    Judgment = "Judgment"
}

export const InputKind_values: ReadonlyArray<InputKind> = [
    InputKind.GraphMutation,
    InputKind.Capture,
    InputKind.Curation,
    InputKind.PresentationPublication,
    InputKind.Judgment
] as const;

export function InputKind_parse(s: string): InputKind {
    const found = InputKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown InputKind variant: " + s);
    }
    return found;
}

export class InputKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: InputKind): unknown {
        if (this !== InputKind_JsonCodec.lazyInstance.value) {
          return InputKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): InputKind {
        if (this !== InputKind_JsonCodec .lazyInstance.value) {
            return InputKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return InputKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InputKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InputKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#InputKind'
    public baboonTypeIdentifier() {
        return InputKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InputKind_JsonCodec())
    public static get instance(): InputKind_JsonCodec {
        return InputKind_JsonCodec.lazyInstance.value
    }
}

export class InputKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: InputKind, writer: BaboonBinWriter): void {
        if (this !== InputKind_UEBACodec.lazyInstance.value) {
            InputKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "GraphMutation": BinTools.writeByte(writer, 0); break;
                case "Capture": BinTools.writeByte(writer, 1); break;
                case "Curation": BinTools.writeByte(writer, 2); break;
                case "PresentationPublication": BinTools.writeByte(writer, 3); break;
                case "Judgment": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): InputKind {
        if (this !== InputKind_UEBACodec .lazyInstance.value) {
            return InputKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "GraphMutation" as InputKind;
                case 1: return "Capture" as InputKind;
                case 2: return "Curation" as InputKind;
                case 3: return "PresentationPublication" as InputKind;
                case 4: return "Judgment" as InputKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return InputKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return InputKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#InputKind'
    public baboonTypeIdentifier() {
        return InputKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new InputKind_UEBACodec())
    public static get instance(): InputKind_UEBACodec {
        return InputKind_UEBACodec.lazyInstance.value
    }
}