import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingProvenance implements BaboonGeneratedLatest {
    private readonly _model: string;
    private readonly _count: bigint;

    constructor(model: string, count: bigint) {
        this._model = model
        this._count = count
    }

    public get model(): string {
        return this._model;
    }
    public get count(): bigint {
        return this._count;
    }

    public toJSON(): Record<string, unknown> {
        return {
            model: this._model,
            count: this._count
        };
    }

    public with(overrides: {model?: string; count?: bigint}): IndexingProvenance {
        return new IndexingProvenance(
            'model' in overrides ? overrides.model! : this._model,
            'count' in overrides ? overrides.count! : this._count
        );
    }

    public static fromPlain(obj: {model: string; count: bigint}): IndexingProvenance {
        return new IndexingProvenance(
            obj.model,
            obj.count
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingProvenance.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingProvenance.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingProvenance'
    public baboonTypeIdentifier() {
        return IndexingProvenance.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingProvenance.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingProvenance.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingProvenance.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingProvenance_JsonCodec {
        return IndexingProvenance_JsonCodec.instance
    }
    public static binCodec(): IndexingProvenance_UEBACodec {
        return IndexingProvenance_UEBACodec.instance
    }
}

export class IndexingProvenance_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingProvenance): unknown {
        if (this !== IndexingProvenance_JsonCodec.lazyInstance.value) {
          return IndexingProvenance_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "model": value.model,
            "count": value.count.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingProvenance {
        if (this !== IndexingProvenance_JsonCodec .lazyInstance.value) {
            return IndexingProvenance_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingProvenance (
            obj["model"] as string,
            BaboonJsonDecode.i64(obj["count"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingProvenance_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingProvenance_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingProvenance'
    public baboonTypeIdentifier() {
        return IndexingProvenance_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingProvenance_JsonCodec())
    public static get instance(): IndexingProvenance_JsonCodec {
        return IndexingProvenance_JsonCodec.lazyInstance.value
    }
}

export class IndexingProvenance_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingProvenance, writer: BaboonBinWriter): void {
        if (this !== IndexingProvenance_UEBACodec.lazyInstance.value) {
            IndexingProvenance_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.model);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.count);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.model);
            BinTools.writeI64(writer, value.count);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingProvenance {
        if (this !== IndexingProvenance_UEBACodec .lazyInstance.value) {
            return IndexingProvenance_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 1);
        if (ctx.useIndices && indexCount !== 1) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const model = BinTools.readString(reader);
        const count = BinTools.readI64(reader);
        return new IndexingProvenance(
            model,
            count,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingProvenance_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingProvenance_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingProvenance'
    public baboonTypeIdentifier() {
        return IndexingProvenance_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingProvenance_UEBACodec())
    public static get instance(): IndexingProvenance_UEBACodec {
        return IndexingProvenance_UEBACodec.lazyInstance.value
    }
}