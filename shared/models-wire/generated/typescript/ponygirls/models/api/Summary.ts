import {type BaboonGeneratedLatest} from '../../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../../BaboonSharedRuntime.js'
import {Annotation, Annotation_JsonCodec, Annotation_UEBACodec} from './Annotation.js'
import {Embedding, Embedding_JsonCodec, Embedding_UEBACodec} from './Embedding.js'
import {IndexReading, IndexReading_JsonCodec, IndexReading_UEBACodec} from './IndexReading.js'

export class Summary implements BaboonGeneratedLatest {
    private readonly _version: number;
    private readonly _at: string;
    private readonly _embedding: Embedding | undefined;
    private readonly _annotation: Annotation | undefined;
    private readonly _index: IndexReading | undefined;

    constructor(version: number, at: string, embedding: Embedding | undefined, annotation: Annotation | undefined, index: IndexReading | undefined) {
        this._version = version
        this._at = at
        this._embedding = embedding
        this._annotation = annotation
        this._index = index
    }

    public get version(): number {
        return this._version;
    }
    public get at(): string {
        return this._at;
    }
    public get embedding(): Embedding | undefined {
        return this._embedding;
    }
    public get annotation(): Annotation | undefined {
        return this._annotation;
    }
    public get index(): IndexReading | undefined {
        return this._index;
    }

    public toJSON(): Record<string, unknown> {
        return {
            version: this._version,
            at: this._at,
            embedding: this._embedding !== undefined ? this._embedding : undefined,
            annotation: this._annotation !== undefined ? this._annotation : undefined,
            index: this._index !== undefined ? this._index : undefined
        };
    }

    public with(overrides: {version?: number; at?: string; embedding?: Embedding | undefined; annotation?: Annotation | undefined; index?: IndexReading | undefined}): Summary {
        return new Summary(
            'version' in overrides ? overrides.version! : this._version,
            'at' in overrides ? overrides.at! : this._at,
            'embedding' in overrides ? overrides.embedding! : this._embedding,
            'annotation' in overrides ? overrides.annotation! : this._annotation,
            'index' in overrides ? overrides.index! : this._index
        );
    }

    public static fromPlain(obj: {version: number; at: string; embedding: Embedding | undefined; annotation: Annotation | undefined; index: IndexReading | undefined}): Summary {
        return new Summary(
            obj.version,
            obj.at,
            obj.embedding,
            obj.annotation,
            obj.index
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Summary.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Summary.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Summary'
    public baboonTypeIdentifier() {
        return Summary.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return Summary.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return Summary.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return Summary.BaboonMinReaderVersions
    }
    public static jsonCodec(): Summary_JsonCodec {
        return Summary_JsonCodec.instance
    }
    public static binCodec(): Summary_UEBACodec {
        return Summary_UEBACodec.instance
    }
}

export class Summary_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Summary): unknown {
        if (this !== Summary_JsonCodec.lazyInstance.value) {
          return Summary_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "version": value.version,
            "at": value.at,
            "embedding": value.embedding === undefined ? null : Embedding_JsonCodec.instance.encode(BaboonCodecContext.Default, value.embedding),
            "annotation": value.annotation === undefined ? null : Annotation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.annotation),
            "index": value.index === undefined ? null : IndexReading_JsonCodec.instance.encode(BaboonCodecContext.Default, value.index),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Summary {
        if (this !== Summary_JsonCodec .lazyInstance.value) {
            return Summary_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Summary (
            BaboonJsonDecode.i32(obj["version"]),
            obj["at"] as string,
            obj["embedding"] === undefined || obj["embedding"] === null ? undefined : obj["embedding"] === undefined || obj["embedding"] === null ? undefined : Embedding_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["embedding"]),
            obj["annotation"] === undefined || obj["annotation"] === null ? undefined : obj["annotation"] === undefined || obj["annotation"] === null ? undefined : Annotation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["annotation"]),
            obj["index"] === undefined || obj["index"] === null ? undefined : obj["index"] === undefined || obj["index"] === null ? undefined : IndexReading_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["index"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Summary_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Summary_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Summary'
    public baboonTypeIdentifier() {
        return Summary_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Summary_JsonCodec())
    public static get instance(): Summary_JsonCodec {
        return Summary_JsonCodec.lazyInstance.value
    }
}

export class Summary_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Summary, writer: BaboonBinWriter): void {
        if (this !== Summary_UEBACodec.lazyInstance.value) {
            Summary_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.version);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.at);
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
                if (value.embedding === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Embedding_UEBACodec.instance.encode(ctx, value.embedding, buffer);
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
                if (value.annotation === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                Annotation_UEBACodec.instance.encode(ctx, value.annotation, buffer);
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
                if (value.index === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                IndexReading_UEBACodec.instance.encode(ctx, value.index, buffer);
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
            BinTools.writeI32(writer, value.version);
            BinTools.writeString(writer, value.at);
            if (value.embedding === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Embedding_UEBACodec.instance.encode(ctx, value.embedding, writer);
            }
            if (value.annotation === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                Annotation_UEBACodec.instance.encode(ctx, value.annotation, writer);
            }
            if (value.index === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                IndexReading_UEBACodec.instance.encode(ctx, value.index, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Summary {
        if (this !== Summary_UEBACodec .lazyInstance.value) {
            return Summary_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const version = BinTools.readI32(reader);
        const at = BinTools.readString(reader);
        const embedding = (!BinTools.readBool(reader) ? undefined : Embedding_UEBACodec.instance.decode(ctx, reader));
        const annotation = (!BinTools.readBool(reader) ? undefined : Annotation_UEBACodec.instance.decode(ctx, reader));
        const index = (!BinTools.readBool(reader) ? undefined : IndexReading_UEBACodec.instance.decode(ctx, reader));
        return new Summary(
            version,
            at,
            embedding,
            annotation,
            index,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return Summary_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'ponygirls.models.api'
    public baboonDomainIdentifier() {
        return Summary_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'ponygirls.models.api/:#Summary'
    public baboonTypeIdentifier() {
        return Summary_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Summary_UEBACodec())
    public static get instance(): Summary_UEBACodec {
        return Summary_UEBACodec.lazyInstance.value
    }
}