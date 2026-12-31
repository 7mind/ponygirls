import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class IndexingSettings implements BaboonGeneratedLatest {
    private readonly _annotationSessions: number;
    private readonly _embeddingRequests: number;
    private readonly _embeddingBatchSize: number;

    constructor(annotationSessions: number, embeddingRequests: number, embeddingBatchSize: number) {
        this._annotationSessions = annotationSessions
        this._embeddingRequests = embeddingRequests
        this._embeddingBatchSize = embeddingBatchSize
    }

    public get annotationSessions(): number {
        return this._annotationSessions;
    }
    public get embeddingRequests(): number {
        return this._embeddingRequests;
    }
    public get embeddingBatchSize(): number {
        return this._embeddingBatchSize;
    }

    public toJSON(): Record<string, unknown> {
        return {
            annotationSessions: this._annotationSessions,
            embeddingRequests: this._embeddingRequests,
            embeddingBatchSize: this._embeddingBatchSize
        };
    }

    public with(overrides: {annotationSessions?: number; embeddingRequests?: number; embeddingBatchSize?: number}): IndexingSettings {
        return new IndexingSettings(
            'annotationSessions' in overrides ? overrides.annotationSessions! : this._annotationSessions,
            'embeddingRequests' in overrides ? overrides.embeddingRequests! : this._embeddingRequests,
            'embeddingBatchSize' in overrides ? overrides.embeddingBatchSize! : this._embeddingBatchSize
        );
    }

    public static fromPlain(obj: {annotationSessions: number; embeddingRequests: number; embeddingBatchSize: number}): IndexingSettings {
        return new IndexingSettings(
            obj.annotationSessions,
            obj.embeddingRequests,
            obj.embeddingBatchSize
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingSettings.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingSettings.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingSettings'
    public baboonTypeIdentifier() {
        return IndexingSettings.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingSettings.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingSettings.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingSettings.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingSettings_JsonCodec {
        return IndexingSettings_JsonCodec.instance
    }
    public static binCodec(): IndexingSettings_UEBACodec {
        return IndexingSettings_UEBACodec.instance
    }
}

export class IndexingSettings_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingSettings): unknown {
        if (this !== IndexingSettings_JsonCodec.lazyInstance.value) {
          return IndexingSettings_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "annotationSessions": value.annotationSessions,
            "embeddingRequests": value.embeddingRequests,
            "embeddingBatchSize": value.embeddingBatchSize,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingSettings {
        if (this !== IndexingSettings_JsonCodec .lazyInstance.value) {
            return IndexingSettings_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingSettings (
            BaboonJsonDecode.i32(obj["annotationSessions"]),
            BaboonJsonDecode.i32(obj["embeddingRequests"]),
            BaboonJsonDecode.i32(obj["embeddingBatchSize"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingSettings_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingSettings_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingSettings'
    public baboonTypeIdentifier() {
        return IndexingSettings_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingSettings_JsonCodec())
    public static get instance(): IndexingSettings_JsonCodec {
        return IndexingSettings_JsonCodec.lazyInstance.value
    }
}

export class IndexingSettings_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingSettings, writer: BaboonBinWriter): void {
        if (this !== IndexingSettings_UEBACodec.lazyInstance.value) {
            IndexingSettings_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.annotationSessions);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.embeddingRequests);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.embeddingBatchSize);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, value.annotationSessions);
            BinTools.writeI32(writer, value.embeddingRequests);
            BinTools.writeI32(writer, value.embeddingBatchSize);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingSettings {
        if (this !== IndexingSettings_UEBACodec .lazyInstance.value) {
            return IndexingSettings_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 0);
        if (ctx.useIndices && indexCount !== 0) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const annotationSessions = BinTools.readI32(reader);
        const embeddingRequests = BinTools.readI32(reader);
        const embeddingBatchSize = BinTools.readI32(reader);
        return new IndexingSettings(
            annotationSessions,
            embeddingRequests,
            embeddingBatchSize,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingSettings_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingSettings_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingSettings'
    public baboonTypeIdentifier() {
        return IndexingSettings_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingSettings_UEBACodec())
    public static get instance(): IndexingSettings_UEBACodec {
        return IndexingSettings_UEBACodec.lazyInstance.value
    }
}