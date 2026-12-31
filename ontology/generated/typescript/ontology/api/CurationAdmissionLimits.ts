import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class CurationAdmissionLimits implements BaboonGeneratedLatest {
    private readonly _maxOrdinals: number;
    private readonly _maxAuditBytes: number;
    private readonly _maxInputBytes: bigint;
    private readonly _maxPins: number;
    private readonly _maxLabelChars: number;

    constructor(maxOrdinals: number, maxAuditBytes: number, maxInputBytes: bigint, maxPins: number, maxLabelChars: number) {
        this._maxOrdinals = maxOrdinals
        this._maxAuditBytes = maxAuditBytes
        this._maxInputBytes = maxInputBytes
        this._maxPins = maxPins
        this._maxLabelChars = maxLabelChars
    }

    public get maxOrdinals(): number {
        return this._maxOrdinals;
    }
    public get maxAuditBytes(): number {
        return this._maxAuditBytes;
    }
    public get maxInputBytes(): bigint {
        return this._maxInputBytes;
    }
    public get maxPins(): number {
        return this._maxPins;
    }
    public get maxLabelChars(): number {
        return this._maxLabelChars;
    }

    public toJSON(): Record<string, unknown> {
        return {
            maxOrdinals: this._maxOrdinals,
            maxAuditBytes: this._maxAuditBytes,
            maxInputBytes: this._maxInputBytes,
            maxPins: this._maxPins,
            maxLabelChars: this._maxLabelChars
        };
    }

    public with(overrides: {maxOrdinals?: number; maxAuditBytes?: number; maxInputBytes?: bigint; maxPins?: number; maxLabelChars?: number}): CurationAdmissionLimits {
        return new CurationAdmissionLimits(
            'maxOrdinals' in overrides ? overrides.maxOrdinals! : this._maxOrdinals,
            'maxAuditBytes' in overrides ? overrides.maxAuditBytes! : this._maxAuditBytes,
            'maxInputBytes' in overrides ? overrides.maxInputBytes! : this._maxInputBytes,
            'maxPins' in overrides ? overrides.maxPins! : this._maxPins,
            'maxLabelChars' in overrides ? overrides.maxLabelChars! : this._maxLabelChars
        );
    }

    public static fromPlain(obj: {maxOrdinals: number; maxAuditBytes: number; maxInputBytes: bigint; maxPins: number; maxLabelChars: number}): CurationAdmissionLimits {
        return new CurationAdmissionLimits(
            obj.maxOrdinals,
            obj.maxAuditBytes,
            obj.maxInputBytes,
            obj.maxPins,
            obj.maxLabelChars
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAdmissionLimits.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAdmissionLimits.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAdmissionLimits'
    public baboonTypeIdentifier() {
        return CurationAdmissionLimits.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return CurationAdmissionLimits.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return CurationAdmissionLimits.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return CurationAdmissionLimits.BaboonMinReaderVersions
    }
    public static jsonCodec(): CurationAdmissionLimits_JsonCodec {
        return CurationAdmissionLimits_JsonCodec.instance
    }
    public static binCodec(): CurationAdmissionLimits_UEBACodec {
        return CurationAdmissionLimits_UEBACodec.instance
    }
}

export class CurationAdmissionLimits_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: CurationAdmissionLimits): unknown {
        if (this !== CurationAdmissionLimits_JsonCodec.lazyInstance.value) {
          return CurationAdmissionLimits_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "maxOrdinals": value.maxOrdinals,
            "maxAuditBytes": value.maxAuditBytes,
            "maxInputBytes": value.maxInputBytes.toString(),
            "maxPins": value.maxPins,
            "maxLabelChars": value.maxLabelChars,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): CurationAdmissionLimits {
        if (this !== CurationAdmissionLimits_JsonCodec .lazyInstance.value) {
            return CurationAdmissionLimits_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new CurationAdmissionLimits (
            BaboonJsonDecode.i32(obj["maxOrdinals"]),
            BaboonJsonDecode.i32(obj["maxAuditBytes"]),
            BaboonJsonDecode.i64(obj["maxInputBytes"]),
            BaboonJsonDecode.i32(obj["maxPins"]),
            BaboonJsonDecode.i32(obj["maxLabelChars"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAdmissionLimits_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAdmissionLimits_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAdmissionLimits'
    public baboonTypeIdentifier() {
        return CurationAdmissionLimits_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAdmissionLimits_JsonCodec())
    public static get instance(): CurationAdmissionLimits_JsonCodec {
        return CurationAdmissionLimits_JsonCodec.lazyInstance.value
    }
}

export class CurationAdmissionLimits_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: CurationAdmissionLimits, writer: BaboonBinWriter): void {
        if (this !== CurationAdmissionLimits_UEBACodec.lazyInstance.value) {
            CurationAdmissionLimits_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maxOrdinals);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maxAuditBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.maxInputBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maxPins);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.maxLabelChars);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.maxOrdinals);
            BinTools.writeI32(writer, value.maxAuditBytes);
            BinTools.writeI64(writer, value.maxInputBytes);
            BinTools.writeI32(writer, value.maxPins);
            BinTools.writeI32(writer, value.maxLabelChars);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): CurationAdmissionLimits {
        if (this !== CurationAdmissionLimits_UEBACodec .lazyInstance.value) {
            return CurationAdmissionLimits_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const maxOrdinals = BinTools.readI32(reader);
        const maxAuditBytes = BinTools.readI32(reader);
        const maxInputBytes = BinTools.readI64(reader);
        const maxPins = BinTools.readI32(reader);
        const maxLabelChars = BinTools.readI32(reader);
        return new CurationAdmissionLimits(
            maxOrdinals,
            maxAuditBytes,
            maxInputBytes,
            maxPins,
            maxLabelChars,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return CurationAdmissionLimits_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return CurationAdmissionLimits_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#CurationAdmissionLimits'
    public baboonTypeIdentifier() {
        return CurationAdmissionLimits_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new CurationAdmissionLimits_UEBACodec())
    public static get instance(): CurationAdmissionLimits_UEBACodec {
        return CurationAdmissionLimits_UEBACodec.lazyInstance.value
    }
}