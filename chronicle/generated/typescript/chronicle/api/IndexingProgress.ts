import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {IndexingAnnotation, IndexingAnnotation_JsonCodec, IndexingAnnotation_UEBACodec} from './IndexingAnnotation.js'
import {IndexingEmbedding, IndexingEmbedding_JsonCodec, IndexingEmbedding_UEBACodec} from './IndexingEmbedding.js'
import {IndexingFailureGroup, IndexingFailureGroup_JsonCodec, IndexingFailureGroup_UEBACodec} from './IndexingFailureGroup.js'
import {IndexingSessions, IndexingSessions_JsonCodec, IndexingSessions_UEBACodec} from './IndexingSessions.js'
import {IndexingTagging, IndexingTagging_JsonCodec, IndexingTagging_UEBACodec} from './IndexingTagging.js'

export class IndexingProgress implements BaboonGeneratedLatest {
    private readonly _owner: string;
    private readonly _sessions: IndexingSessions;
    private readonly _annotation: IndexingAnnotation;
    private readonly _tagging: IndexingTagging;
    private readonly _embedding: IndexingEmbedding;
    private readonly _failures: Array<IndexingFailureGroup>;

    constructor(owner: string, sessions: IndexingSessions, annotation: IndexingAnnotation, tagging: IndexingTagging, embedding: IndexingEmbedding, failures: Array<IndexingFailureGroup>) {
        this._owner = owner
        this._sessions = sessions
        this._annotation = annotation
        this._tagging = tagging
        this._embedding = embedding
        this._failures = failures
    }

    public get owner(): string {
        return this._owner;
    }
    public get sessions(): IndexingSessions {
        return this._sessions;
    }
    public get annotation(): IndexingAnnotation {
        return this._annotation;
    }
    public get tagging(): IndexingTagging {
        return this._tagging;
    }
    public get embedding(): IndexingEmbedding {
        return this._embedding;
    }
    public get failures(): Array<IndexingFailureGroup> {
        return this._failures;
    }

    public toJSON(): Record<string, unknown> {
        return {
            owner: this._owner,
            sessions: this._sessions,
            annotation: this._annotation,
            tagging: this._tagging,
            embedding: this._embedding,
            failures: this._failures
        };
    }

    public with(overrides: {owner?: string; sessions?: IndexingSessions; annotation?: IndexingAnnotation; tagging?: IndexingTagging; embedding?: IndexingEmbedding; failures?: Array<IndexingFailureGroup>}): IndexingProgress {
        return new IndexingProgress(
            'owner' in overrides ? overrides.owner! : this._owner,
            'sessions' in overrides ? overrides.sessions! : this._sessions,
            'annotation' in overrides ? overrides.annotation! : this._annotation,
            'tagging' in overrides ? overrides.tagging! : this._tagging,
            'embedding' in overrides ? overrides.embedding! : this._embedding,
            'failures' in overrides ? overrides.failures! : this._failures
        );
    }

    public static fromPlain(obj: {owner: string; sessions: IndexingSessions; annotation: IndexingAnnotation; tagging: IndexingTagging; embedding: IndexingEmbedding; failures: Array<IndexingFailureGroup>}): IndexingProgress {
        return new IndexingProgress(
            obj.owner,
            obj.sessions,
            obj.annotation,
            obj.tagging,
            obj.embedding,
            obj.failures
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingProgress.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingProgress.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingProgress'
    public baboonTypeIdentifier() {
        return IndexingProgress.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return IndexingProgress.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return IndexingProgress.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return IndexingProgress.BaboonMinReaderVersions
    }
    public static jsonCodec(): IndexingProgress_JsonCodec {
        return IndexingProgress_JsonCodec.instance
    }
    public static binCodec(): IndexingProgress_UEBACodec {
        return IndexingProgress_UEBACodec.instance
    }
}

export class IndexingProgress_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: IndexingProgress): unknown {
        if (this !== IndexingProgress_JsonCodec.lazyInstance.value) {
          return IndexingProgress_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "owner": value.owner,
            "sessions": IndexingSessions_JsonCodec.instance.encode(BaboonCodecContext.Default, value.sessions),
            "annotation": IndexingAnnotation_JsonCodec.instance.encode(BaboonCodecContext.Default, value.annotation),
            "tagging": IndexingTagging_JsonCodec.instance.encode(BaboonCodecContext.Default, value.tagging),
            "embedding": IndexingEmbedding_JsonCodec.instance.encode(BaboonCodecContext.Default, value.embedding),
            "failures": Array.from(value.failures).map(item => IndexingFailureGroup_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): IndexingProgress {
        if (this !== IndexingProgress_JsonCodec .lazyInstance.value) {
            return IndexingProgress_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new IndexingProgress (
            obj["owner"] as string,
            IndexingSessions_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["sessions"]),
            IndexingAnnotation_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["annotation"]),
            IndexingTagging_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["tagging"]),
            IndexingEmbedding_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["embedding"]),
            (obj["failures"] as unknown[]).map(item => IndexingFailureGroup_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingProgress_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingProgress_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingProgress'
    public baboonTypeIdentifier() {
        return IndexingProgress_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingProgress_JsonCodec())
    public static get instance(): IndexingProgress_JsonCodec {
        return IndexingProgress_JsonCodec.lazyInstance.value
    }
}

export class IndexingProgress_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: IndexingProgress, writer: BaboonBinWriter): void {
        if (this !== IndexingProgress_UEBACodec.lazyInstance.value) {
            IndexingProgress_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.owner);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                IndexingSessions_UEBACodec.instance.encode(ctx, value.sessions, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 65)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                IndexingAnnotation_UEBACodec.instance.encode(ctx, value.annotation, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                IndexingTagging_UEBACodec.instance.encode(ctx, value.tagging, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 25)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                IndexingEmbedding_UEBACodec.instance.encode(ctx, value.embedding, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.failures).length);
            for (const item of value.failures) {
                IndexingFailureGroup_UEBACodec.instance.encode(ctx, item, buffer);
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
            BinTools.writeString(writer, value.owner);
            IndexingSessions_UEBACodec.instance.encode(ctx, value.sessions, writer);
            IndexingAnnotation_UEBACodec.instance.encode(ctx, value.annotation, writer);
            IndexingTagging_UEBACodec.instance.encode(ctx, value.tagging, writer);
            IndexingEmbedding_UEBACodec.instance.encode(ctx, value.embedding, writer);
            BinTools.writeI32(writer, Array.from(value.failures).length);
            for (const item of value.failures) {
                IndexingFailureGroup_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): IndexingProgress {
        if (this !== IndexingProgress_UEBACodec .lazyInstance.value) {
            return IndexingProgress_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const owner = BinTools.readString(reader);
        const sessions = IndexingSessions_UEBACodec.instance.decode(ctx, reader);
        const annotation = IndexingAnnotation_UEBACodec.instance.decode(ctx, reader);
        const tagging = IndexingTagging_UEBACodec.instance.decode(ctx, reader);
        const embedding = IndexingEmbedding_UEBACodec.instance.decode(ctx, reader);
        const failures = Array.from({ length: BinTools.readCount(reader) }, () => IndexingFailureGroup_UEBACodec.instance.decode(ctx, reader));
        return new IndexingProgress(
            owner,
            sessions,
            annotation,
            tagging,
            embedding,
            failures,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return IndexingProgress_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return IndexingProgress_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#IndexingProgress'
    public baboonTypeIdentifier() {
        return IndexingProgress_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new IndexingProgress_UEBACodec())
    public static get instance(): IndexingProgress_UEBACodec {
        return IndexingProgress_UEBACodec.lazyInstance.value
    }
}