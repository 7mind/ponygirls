import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ReadView {
    Current = "Current",
    History = "History",
    BindingContext = "BindingContext"
}

export const ReadView_values: ReadonlyArray<ReadView> = [
    ReadView.Current,
    ReadView.History,
    ReadView.BindingContext
] as const;

export function ReadView_parse(s: string): ReadView {
    const found = ReadView_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ReadView variant: " + s);
    }
    return found;
}

export class ReadView_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ReadView): unknown {
        if (this !== ReadView_JsonCodec.lazyInstance.value) {
          return ReadView_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ReadView {
        if (this !== ReadView_JsonCodec .lazyInstance.value) {
            return ReadView_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ReadView_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadView_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadView_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadView'
    public baboonTypeIdentifier() {
        return ReadView_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReadView_JsonCodec())
    public static get instance(): ReadView_JsonCodec {
        return ReadView_JsonCodec.lazyInstance.value
    }
}

export class ReadView_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ReadView, writer: BaboonBinWriter): void {
        if (this !== ReadView_UEBACodec.lazyInstance.value) {
            ReadView_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Current": BinTools.writeByte(writer, 0); break;
                case "History": BinTools.writeByte(writer, 1); break;
                case "BindingContext": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ReadView {
        if (this !== ReadView_UEBACodec .lazyInstance.value) {
            return ReadView_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Current" as ReadView;
                case 1: return "History" as ReadView;
                case 2: return "BindingContext" as ReadView;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return ReadView_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return ReadView_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#ReadView'
    public baboonTypeIdentifier() {
        return ReadView_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ReadView_UEBACodec())
    public static get instance(): ReadView_UEBACodec {
        return ReadView_UEBACodec.lazyInstance.value
    }
}