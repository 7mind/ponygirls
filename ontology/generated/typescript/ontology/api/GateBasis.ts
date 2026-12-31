import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Ref, Ref_JsonCodec, Ref_UEBACodec} from './Ref.js'

export class GateBasis implements BaboonGeneratedLatest {
    private readonly _references: Array<Ref>;
    private readonly _selectionWitnesses: Array<Ref>;

    constructor(references: Array<Ref>, selectionWitnesses: Array<Ref>) {
        this._references = references
        this._selectionWitnesses = selectionWitnesses
    }

    public get references(): Array<Ref> {
        return this._references;
    }
    public get selectionWitnesses(): Array<Ref> {
        return this._selectionWitnesses;
    }

    public toJSON(): Record<string, unknown> {
        return {
            references: this._references,
            selectionWitnesses: this._selectionWitnesses
        };
    }

    public with(overrides: {references?: Array<Ref>; selectionWitnesses?: Array<Ref>}): GateBasis {
        return new GateBasis(
            'references' in overrides ? overrides.references! : this._references,
            'selectionWitnesses' in overrides ? overrides.selectionWitnesses! : this._selectionWitnesses
        );
    }

    public static fromPlain(obj: {references: Array<Ref>; selectionWitnesses: Array<Ref>}): GateBasis {
        return new GateBasis(
            obj.references,
            obj.selectionWitnesses
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GateBasis.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return GateBasis.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#GateBasis'
    public baboonTypeIdentifier() {
        return GateBasis.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return GateBasis.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return GateBasis.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
    public baboonMinReaderVersions() {
        return GateBasis.BaboonMinReaderVersions
    }
    public static jsonCodec(): GateBasis_JsonCodec {
        return GateBasis_JsonCodec.instance
    }
    public static binCodec(): GateBasis_UEBACodec {
        return GateBasis_UEBACodec.instance
    }
}

export class GateBasis_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: GateBasis): unknown {
        if (this !== GateBasis_JsonCodec.lazyInstance.value) {
          return GateBasis_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "references": Array.from(value.references).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "selectionWitnesses": Array.from(value.selectionWitnesses).map(item => Ref_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): GateBasis {
        if (this !== GateBasis_JsonCodec .lazyInstance.value) {
            return GateBasis_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new GateBasis (
            (obj["references"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            (obj["selectionWitnesses"] as unknown[]).map(item => Ref_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GateBasis_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return GateBasis_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#GateBasis'
    public baboonTypeIdentifier() {
        return GateBasis_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GateBasis_JsonCodec())
    public static get instance(): GateBasis_JsonCodec {
        return GateBasis_JsonCodec.lazyInstance.value
    }
}

export class GateBasis_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: GateBasis, writer: BaboonBinWriter): void {
        if (this !== GateBasis_UEBACodec.lazyInstance.value) {
            GateBasis_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.references).length);
            for (const item of value.references) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.selectionWitnesses).length);
            for (const item of value.selectionWitnesses) {
                Ref_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.references).length);
            for (const item of value.references) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI32(writer, Array.from(value.selectionWitnesses).length);
            for (const item of value.selectionWitnesses) {
                Ref_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): GateBasis {
        if (this !== GateBasis_UEBACodec .lazyInstance.value) {
            return GateBasis_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const references = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        const selectionWitnesses = Array.from({ length: BinTools.readCount(reader) }, () => Ref_UEBACodec.instance.decode(ctx, reader));
        return new GateBasis(
            references,
            selectionWitnesses,
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
    public baboonDomainVersion() {
        return GateBasis_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ontology.api'
    public baboonDomainIdentifier() {
        return GateBasis_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ontology.api/:#GateBasis'
    public baboonTypeIdentifier() {
        return GateBasis_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new GateBasis_UEBACodec())
    public static get instance(): GateBasis_UEBACodec {
        return GateBasis_UEBACodec.lazyInstance.value
    }
}