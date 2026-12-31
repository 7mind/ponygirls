import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ModelPurpose {
    Annotation = "Annotation",
    DocumentEmbedding = "DocumentEmbedding",
    QueryEmbedding = "QueryEmbedding",
    McpTest = "McpTest"
}

export const ModelPurpose_values: ReadonlyArray<ModelPurpose> = [
    ModelPurpose.Annotation,
    ModelPurpose.DocumentEmbedding,
    ModelPurpose.QueryEmbedding,
    ModelPurpose.McpTest
] as const;

export function ModelPurpose_parse(s: string): ModelPurpose {
    const found = ModelPurpose_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ModelPurpose variant: " + s);
    }
    return found;
}

export class ModelPurpose_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ModelPurpose): unknown {
        if (this !== ModelPurpose_JsonCodec.lazyInstance.value) {
          return ModelPurpose_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ModelPurpose {
        if (this !== ModelPurpose_JsonCodec .lazyInstance.value) {
            return ModelPurpose_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ModelPurpose_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelPurpose_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelPurpose_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelPurpose'
    public baboonTypeIdentifier() {
        return ModelPurpose_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ModelPurpose_JsonCodec())
    public static get instance(): ModelPurpose_JsonCodec {
        return ModelPurpose_JsonCodec.lazyInstance.value
    }
}

export class ModelPurpose_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ModelPurpose, writer: BaboonBinWriter): void {
        if (this !== ModelPurpose_UEBACodec.lazyInstance.value) {
            ModelPurpose_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Annotation": BinTools.writeByte(writer, 0); break;
                case "DocumentEmbedding": BinTools.writeByte(writer, 1); break;
                case "QueryEmbedding": BinTools.writeByte(writer, 2); break;
                case "McpTest": BinTools.writeByte(writer, 3); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ModelPurpose {
        if (this !== ModelPurpose_UEBACodec .lazyInstance.value) {
            return ModelPurpose_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Annotation" as ModelPurpose;
                case 1: return "DocumentEmbedding" as ModelPurpose;
                case 2: return "QueryEmbedding" as ModelPurpose;
                case 3: return "McpTest" as ModelPurpose;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ModelPurpose_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ModelPurpose_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ModelPurpose'
    public baboonTypeIdentifier() {
        return ModelPurpose_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ModelPurpose_UEBACodec())
    public static get instance(): ModelPurpose_UEBACodec {
        return ModelPurpose_UEBACodec.lazyInstance.value
    }
}