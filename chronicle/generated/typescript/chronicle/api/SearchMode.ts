import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum SearchMode {
    Lexical = "Lexical",
    Semantic = "Semantic",
    Hybrid = "Hybrid"
}

export const SearchMode_values: ReadonlyArray<SearchMode> = [
    SearchMode.Lexical,
    SearchMode.Semantic,
    SearchMode.Hybrid
] as const;

export function SearchMode_parse(s: string): SearchMode {
    const found = SearchMode_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown SearchMode variant: " + s);
    }
    return found;
}

export class SearchMode_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchMode): unknown {
        if (this !== SearchMode_JsonCodec.lazyInstance.value) {
          return SearchMode_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchMode {
        if (this !== SearchMode_JsonCodec .lazyInstance.value) {
            return SearchMode_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return SearchMode_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchMode_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchMode_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchMode'
    public baboonTypeIdentifier() {
        return SearchMode_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchMode_JsonCodec())
    public static get instance(): SearchMode_JsonCodec {
        return SearchMode_JsonCodec.lazyInstance.value
    }
}

export class SearchMode_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchMode, writer: BaboonBinWriter): void {
        if (this !== SearchMode_UEBACodec.lazyInstance.value) {
            SearchMode_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Lexical": BinTools.writeByte(writer, 0); break;
                case "Semantic": BinTools.writeByte(writer, 1); break;
                case "Hybrid": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchMode {
        if (this !== SearchMode_UEBACodec .lazyInstance.value) {
            return SearchMode_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Lexical" as SearchMode;
                case 1: return "Semantic" as SearchMode;
                case 2: return "Hybrid" as SearchMode;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return SearchMode_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return SearchMode_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#SearchMode'
    public baboonTypeIdentifier() {
        return SearchMode_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchMode_UEBACodec())
    public static get instance(): SearchMode_UEBACodec {
        return SearchMode_UEBACodec.lazyInstance.value
    }
}