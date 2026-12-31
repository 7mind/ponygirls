import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ArchiveSort {
    LastTimestamp = "LastTimestamp",
    Title = "Title",
    Owner = "Owner",
    Project = "Project",
    Branch = "Branch",
    Producer = "Producer",
    Format = "Format",
    Model = "Model",
    Status = "Status",
    MessageCount = "MessageCount",
    Tags = "Tags"
}

export const ArchiveSort_values: ReadonlyArray<ArchiveSort> = [
    ArchiveSort.LastTimestamp,
    ArchiveSort.Title,
    ArchiveSort.Owner,
    ArchiveSort.Project,
    ArchiveSort.Branch,
    ArchiveSort.Producer,
    ArchiveSort.Format,
    ArchiveSort.Model,
    ArchiveSort.Status,
    ArchiveSort.MessageCount,
    ArchiveSort.Tags
] as const;

export function ArchiveSort_parse(s: string): ArchiveSort {
    const found = ArchiveSort_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ArchiveSort variant: " + s);
    }
    return found;
}

export class ArchiveSort_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSort): unknown {
        if (this !== ArchiveSort_JsonCodec.lazyInstance.value) {
          return ArchiveSort_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveSort {
        if (this !== ArchiveSort_JsonCodec .lazyInstance.value) {
            return ArchiveSort_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ArchiveSort_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSort_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSort_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSort'
    public baboonTypeIdentifier() {
        return ArchiveSort_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSort_JsonCodec())
    public static get instance(): ArchiveSort_JsonCodec {
        return ArchiveSort_JsonCodec.lazyInstance.value
    }
}

export class ArchiveSort_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveSort, writer: BaboonBinWriter): void {
        if (this !== ArchiveSort_UEBACodec.lazyInstance.value) {
            ArchiveSort_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "LastTimestamp": BinTools.writeByte(writer, 0); break;
                case "Title": BinTools.writeByte(writer, 1); break;
                case "Owner": BinTools.writeByte(writer, 2); break;
                case "Project": BinTools.writeByte(writer, 3); break;
                case "Branch": BinTools.writeByte(writer, 4); break;
                case "Producer": BinTools.writeByte(writer, 5); break;
                case "Format": BinTools.writeByte(writer, 6); break;
                case "Model": BinTools.writeByte(writer, 7); break;
                case "Status": BinTools.writeByte(writer, 8); break;
                case "MessageCount": BinTools.writeByte(writer, 9); break;
                case "Tags": BinTools.writeByte(writer, 10); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveSort {
        if (this !== ArchiveSort_UEBACodec .lazyInstance.value) {
            return ArchiveSort_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "LastTimestamp" as ArchiveSort;
                case 1: return "Title" as ArchiveSort;
                case 2: return "Owner" as ArchiveSort;
                case 3: return "Project" as ArchiveSort;
                case 4: return "Branch" as ArchiveSort;
                case 5: return "Producer" as ArchiveSort;
                case 6: return "Format" as ArchiveSort;
                case 7: return "Model" as ArchiveSort;
                case 8: return "Status" as ArchiveSort;
                case 9: return "MessageCount" as ArchiveSort;
                case 10: return "Tags" as ArchiveSort;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveSort_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveSort_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveSort'
    public baboonTypeIdentifier() {
        return ArchiveSort_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveSort_UEBACodec())
    public static get instance(): ArchiveSort_UEBACodec {
        return ArchiveSort_UEBACodec.lazyInstance.value
    }
}