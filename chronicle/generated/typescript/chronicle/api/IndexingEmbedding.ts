import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingEmbedding implements BaboonGeneratedLatest {
    private readonly _model: string;
    private readonly _revision: string;
    private readonly _embeddedPieces: bigint;
    private readonly _pendingPieces: bigint;
    private readonly _waitingSessions: bigint;

    constructor(model: string, revision: string, embeddedPieces: bigint, pendingPieces: bigint, waitingSessions: bigint) {
        this._model = model
        this._revision = revision
        this._embeddedPieces = embeddedPieces
        this._pendingPieces = pendingPieces
        this._waitingSessions = waitingSessions
    }

    public get model(): string {
        return this._model;
    }
    public get revision(): string {
        return this._revision;
    }
    public get embeddedPieces(): bigint {
        return this._embeddedPieces;
    }
    public get pendingPieces(): bigint {
        return this._pendingPieces;
    }
    public get waitingSessions(): bigint {
        return this._waitingSessions;
    }

    public toJSON(): Record<string, unknown> {
        return {
            model: this._model,
            revision: this._revision,
            embeddedPieces: this._embeddedPieces,
            pendingPieces: this._pendingPieces,
            waitingSessions: this._waitingSessions
        };
    }

    public with(overrides: {model?: string; revision?: string; embeddedPieces?: bigint; pendingPieces?: bigint; waitingSessions?: bigint}): IndexingEmbedding {
        return new IndexingEmbedding(
            'model' in overrides ? overrides.model! : this._model,
            'revision' in overrides ? overrides.revision! : this._revision,
            'embeddedPieces' in overrides ? overrides.embeddedPieces! : this._embeddedPieces,
            'pendingPieces' in overrides ? overrides.pendingPieces! : this._pendingPieces,
            'waitingSessions' in overrides ? overrides.waitingSessions! : this._waitingSessions
        );
    }

    public static fromPlain(obj: {model: string; revision: string; embeddedPieces: bigint; pendingPieces: bigint; waitingSessions: bigint}): IndexingEmbedding {
        return new IndexingEmbedding(
            obj.model,
            obj.revision,
            obj.embeddedPieces,
            obj.pendingPieces,
            obj.waitingSessions
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingEmbedding.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingEmbedding.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingEmbedding'
    public baboonTypeIdentifier() {
        return IndexingEmbedding.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingEmbedding.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingEmbedding.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingEmbedding.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingEmbedding_JsonCodec {
        return IndexingEmbedding_JsonCodec.instance
    }
    public static binCodec(): IndexingEmbedding_UEBACodec {
        return IndexingEmbedding_UEBACodec.instance
    }
}

export class IndexingEmbedding_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingEmbedding): unknown {
        if (this !== IndexingEmbedding_JsonCodec.lazyInstance.value) {
          return IndexingEmbedding_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "model": value.model,
            "revision": value.revision,
            "embeddedPieces": value.embeddedPieces.toString(),
            "pendingPieces": value.pendingPieces.toString(),
            "waitingSessions": value.waitingSessions.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingEmbedding {
        if (this !== IndexingEmbedding_JsonCodec .lazyInstance.value) {
            return IndexingEmbedding_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingEmbedding (
            obj["model"] as string,
            obj["revision"] as string,
            BaboonJsonDecode.i64(obj["embeddedPieces"]),
            BaboonJsonDecode.i64(obj["pendingPieces"]),
            BaboonJsonDecode.i64(obj["waitingSessions"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingEmbedding_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingEmbedding_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingEmbedding'
    public baboonTypeIdentifier() {
        return IndexingEmbedding_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingEmbedding_JsonCodec())
    public static get instance(): IndexingEmbedding_JsonCodec {
        return IndexingEmbedding_JsonCodec.lazyInstance.value
    }
}

export class IndexingEmbedding_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingEmbedding, writer: BaboonBinWriter): void {
        if (this !== IndexingEmbedding_UEBACodec.lazyInstance.value) {
            IndexingEmbedding_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.embeddedPieces);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.pendingPieces);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.waitingSessions);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.model);
            BinTools.writeString(writer, value.revision);
            BinTools.writeI64(writer, value.embeddedPieces);
            BinTools.writeI64(writer, value.pendingPieces);
            BinTools.writeI64(writer, value.waitingSessions);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingEmbedding {
        if (this !== IndexingEmbedding_UEBACodec .lazyInstance.value) {
            return IndexingEmbedding_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const model = BinTools.readString(reader);
        const revision = BinTools.readString(reader);
        const embeddedPieces = BinTools.readI64(reader);
        const pendingPieces = BinTools.readI64(reader);
        const waitingSessions = BinTools.readI64(reader);
        return new IndexingEmbedding(
            model,
            revision,
            embeddedPieces,
            pendingPieces,
            waitingSessions,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingEmbedding_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingEmbedding_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingEmbedding'
    public baboonTypeIdentifier() {
        return IndexingEmbedding_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingEmbedding_UEBACodec())
    public static get instance(): IndexingEmbedding_UEBACodec {
        return IndexingEmbedding_UEBACodec.lazyInstance.value
    }
}