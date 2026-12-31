import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum UploadPhase {
    Open = "Open",
    Committed = "Committed",
    Aborted = "Aborted",
    Expired = "Expired",
    Failed = "Failed"
}

export const UploadPhase_values: ReadonlyArray<UploadPhase> = [
    UploadPhase.Open,
    UploadPhase.Committed,
    UploadPhase.Aborted,
    UploadPhase.Expired,
    UploadPhase.Failed
] as const;

export function UploadPhase_parse(s: string): UploadPhase {
    const found = UploadPhase_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown UploadPhase variant: " + s);
    }
    return found;
}

export class UploadPhase_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: UploadPhase): unknown {
        if (this !== UploadPhase_JsonCodec.lazyInstance.value) {
          return UploadPhase_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): UploadPhase {
        if (this !== UploadPhase_JsonCodec .lazyInstance.value) {
            return UploadPhase_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return UploadPhase_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadPhase_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadPhase_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadPhase'
    public baboonTypeIdentifier() {
        return UploadPhase_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadPhase_JsonCodec())
    public static get instance(): UploadPhase_JsonCodec {
        return UploadPhase_JsonCodec.lazyInstance.value
    }
}

export class UploadPhase_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: UploadPhase, writer: BaboonBinWriter): void {
        if (this !== UploadPhase_UEBACodec.lazyInstance.value) {
            UploadPhase_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "Open": BinTools.writeByte(writer, 0); break;
                case "Committed": BinTools.writeByte(writer, 1); break;
                case "Aborted": BinTools.writeByte(writer, 2); break;
                case "Expired": BinTools.writeByte(writer, 3); break;
                case "Failed": BinTools.writeByte(writer, 4); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): UploadPhase {
        if (this !== UploadPhase_UEBACodec .lazyInstance.value) {
            return UploadPhase_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "Open" as UploadPhase;
                case 1: return "Committed" as UploadPhase;
                case 2: return "Aborted" as UploadPhase;
                case 3: return "Expired" as UploadPhase;
                case 4: return "Failed" as UploadPhase;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return UploadPhase_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return UploadPhase_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#UploadPhase'
    public baboonTypeIdentifier() {
        return UploadPhase_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new UploadPhase_UEBACodec())
    public static get instance(): UploadPhase_UEBACodec {
        return UploadPhase_UEBACodec.lazyInstance.value
    }
}