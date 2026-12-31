import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum ArtifactKind {
    File = "File",
    Directory = "Directory"
}

export const ArtifactKind_values: ReadonlyArray<ArtifactKind> = [
    ArtifactKind.File,
    ArtifactKind.Directory
] as const;

export function ArtifactKind_parse(s: string): ArtifactKind {
    const found = ArtifactKind_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown ArtifactKind variant: " + s);
    }
    return found;
}

export class ArtifactKind_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArtifactKind): unknown {
        if (this !== ArtifactKind_JsonCodec.lazyInstance.value) {
          return ArtifactKind_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArtifactKind {
        if (this !== ArtifactKind_JsonCodec .lazyInstance.value) {
            return ArtifactKind_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return ArtifactKind_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ArtifactKind_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ArtifactKind_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ArtifactKind'
    public baboonTypeIdentifier() {
        return ArtifactKind_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArtifactKind_JsonCodec())
    public static get instance(): ArtifactKind_JsonCodec {
        return ArtifactKind_JsonCodec.lazyInstance.value
    }
}

export class ArtifactKind_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArtifactKind, writer: BaboonBinWriter): void {
        if (this !== ArtifactKind_UEBACodec.lazyInstance.value) {
            ArtifactKind_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "File": BinTools.writeByte(writer, 0); break;
                case "Directory": BinTools.writeByte(writer, 1); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArtifactKind {
        if (this !== ArtifactKind_UEBACodec .lazyInstance.value) {
            return ArtifactKind_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "File" as ArtifactKind;
                case 1: return "Directory" as ArtifactKind;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return ArtifactKind_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return ArtifactKind_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#ArtifactKind'
    public baboonTypeIdentifier() {
        return ArtifactKind_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArtifactKind_UEBACodec())
    public static get instance(): ArtifactKind_UEBACodec {
        return ArtifactKind_UEBACodec.lazyInstance.value
    }
}