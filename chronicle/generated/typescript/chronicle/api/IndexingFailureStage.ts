import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum IndexingFailureStage {
    Annotation = "Annotation",
    Embedding = "Embedding",
    Publication = "Publication"
}

export const IndexingFailureStage_values: ReadonlyArray<IndexingFailureStage> = [
    IndexingFailureStage.Annotation,
    IndexingFailureStage.Embedding,
    IndexingFailureStage.Publication
] as const;

export function IndexingFailureStage_parse(s: string): IndexingFailureStage {
    const found = IndexingFailureStage_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown IndexingFailureStage variant: " + s);
    }
    return found;
}

export class IndexingFailureStage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingFailureStage): unknown {
        if (this !== IndexingFailureStage_JsonCodec.lazyInstance.value) {
          return IndexingFailureStage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingFailureStage {
        if (this !== IndexingFailureStage_JsonCodec .lazyInstance.value) {
            return IndexingFailureStage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return IndexingFailureStage_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingFailureStage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingFailureStage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingFailureStage'
    public baboonTypeIdentifier() {
        return IndexingFailureStage_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingFailureStage_JsonCodec())
    public static get instance(): IndexingFailureStage_JsonCodec {
        return IndexingFailureStage_JsonCodec.lazyInstance.value
    }
}

export class IndexingFailureStage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingFailureStage, writer: BaboonBinWriter): void {
        if (this !== IndexingFailureStage_UEBACodec.lazyInstance.value) {
            IndexingFailureStage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Annotation": BinTools.writeByte(writer, 0); break;
                case "Embedding": BinTools.writeByte(writer, 1); break;
                case "Publication": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingFailureStage {
        if (this !== IndexingFailureStage_UEBACodec .lazyInstance.value) {
            return IndexingFailureStage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Annotation" as IndexingFailureStage;
                case 1: return "Embedding" as IndexingFailureStage;
                case 2: return "Publication" as IndexingFailureStage;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingFailureStage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingFailureStage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingFailureStage'
    public baboonTypeIdentifier() {
        return IndexingFailureStage_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingFailureStage_UEBACodec())
    public static get instance(): IndexingFailureStage_UEBACodec {
        return IndexingFailureStage_UEBACodec.lazyInstance.value
    }
}