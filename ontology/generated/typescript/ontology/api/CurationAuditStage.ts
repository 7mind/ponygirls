import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export enum CurationAuditStage {
    RequestPrepared = "RequestPrepared",
    DispatchPossible = "DispatchPossible",
    ResponseObserved = "ResponseObserved"
}

export const CurationAuditStage_values: ReadonlyArray<CurationAuditStage> = [
    CurationAuditStage.RequestPrepared,
    CurationAuditStage.DispatchPossible,
    CurationAuditStage.ResponseObserved
] as const;

export function CurationAuditStage_parse(s: string): CurationAuditStage {
    const found = CurationAuditStage_values.find(v => v === s);
    if (found === undefined) {
        throw new BaboonDecoderFailure("Unknown CurationAuditStage variant: " + s);
    }
    return found;
}

export class CurationAuditStage_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationAuditStage): unknown {
        if (this !== CurationAuditStage_JsonCodec.lazyInstance.value) {
          return CurationAuditStage_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return value
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationAuditStage {
        if (this !== CurationAuditStage_JsonCodec .lazyInstance.value) {
            return CurationAuditStage_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        return CurationAuditStage_parse(json as string)
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditStage_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditStage_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditStage'
    public baboonTypeIdentifier() {
        return CurationAuditStage_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAuditStage_JsonCodec())
    public static get instance(): CurationAuditStage_JsonCodec {
        return CurationAuditStage_JsonCodec.lazyInstance.value
    }
}

export class CurationAuditStage_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationAuditStage, writer: BaboonBinWriter): void {
        if (this !== CurationAuditStage_UEBACodec.lazyInstance.value) {
            CurationAuditStage_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        switch (value) {
            case "RequestPrepared": BinTools.writeByte(writer, 0); break;
                case "DispatchPossible": BinTools.writeByte(writer, 1); break;
                case "ResponseObserved": BinTools.writeByte(writer, 2); break;
            default: throw new Error("Unknown enum variant: " + value);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationAuditStage {
        if (this !== CurationAuditStage_UEBACodec .lazyInstance.value) {
            return CurationAuditStage_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const tag = BinTools.readByte(reader);
        switch (tag) {
            case 0: return "RequestPrepared" as CurationAuditStage;
                case 1: return "DispatchPossible" as CurationAuditStage;
                case 2: return "ResponseObserved" as CurationAuditStage;
            default: throw new Error("Unknown enum variant tag: " + tag);
        }
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAuditStage_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAuditStage_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAuditStage'
    public baboonTypeIdentifier() {
        return CurationAuditStage_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAuditStage_UEBACodec())
    public static get instance(): CurationAuditStage_UEBACodec {
        return CurationAuditStage_UEBACodec.lazyInstance.value
    }
}