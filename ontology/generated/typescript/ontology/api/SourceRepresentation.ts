import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum SourceRepresentation {
    Text = "Text",
    PiTranscript = "PiTranscript",
    HostReceipt = "HostReceipt",
    GraphCommand = "GraphCommand",
    HumanJudgment = "HumanJudgment"
}

export const SourceRepresentation_values: ReadonlyArray<SourceRepresentation> = [
    SourceRepresentation.Text,
    SourceRepresentation.PiTranscript,
    SourceRepresentation.HostReceipt,
    SourceRepresentation.GraphCommand,
    SourceRepresentation.HumanJudgment
] as const;

export function SourceRepresentation_parse(s: string): SourceRepresentation {
    const found = SourceRepresentation_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown SourceRepresentation variant: " + s);
    }
    return found;
}

export class SourceRepresentation_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SourceRepresentation): unknown {
        if (this !== SourceRepresentation_JsonCodec.lazyInstance.value) {
          return SourceRepresentation_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SourceRepresentation {
        if (this !== SourceRepresentation_JsonCodec .lazyInstance.value) {
            return SourceRepresentation_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return SourceRepresentation_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceRepresentation_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceRepresentation_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceRepresentation'
    public baboonTypeIdentifier() {
        return SourceRepresentation_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceRepresentation_JsonCodec())
    public static get instance(): SourceRepresentation_JsonCodec {
        return SourceRepresentation_JsonCodec.lazyInstance.value
    }
}

export class SourceRepresentation_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SourceRepresentation, writer: BaboonBinWriter): void {
        if (this !== SourceRepresentation_UEBACodec.lazyInstance.value) {
            SourceRepresentation_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Text": BinTools.writeByte(writer, 0); break;
                case "PiTranscript": BinTools.writeByte(writer, 1); break;
                case "HostReceipt": BinTools.writeByte(writer, 2); break;
                case "GraphCommand": BinTools.writeByte(writer, 3); break;
                case "HumanJudgment": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SourceRepresentation {
        if (this !== SourceRepresentation_UEBACodec .lazyInstance.value) {
            return SourceRepresentation_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Text" as SourceRepresentation;
                case 1: return "PiTranscript" as SourceRepresentation;
                case 2: return "HostReceipt" as SourceRepresentation;
                case 3: return "GraphCommand" as SourceRepresentation;
                case 4: return "HumanJudgment" as SourceRepresentation;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return SourceRepresentation_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return SourceRepresentation_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#SourceRepresentation'
    public baboonTypeIdentifier() {
        return SourceRepresentation_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SourceRepresentation_UEBACodec())
    public static get instance(): SourceRepresentation_UEBACodec {
        return SourceRepresentation_UEBACodec.lazyInstance.value
    }
}