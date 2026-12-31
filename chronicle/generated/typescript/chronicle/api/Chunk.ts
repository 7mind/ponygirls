import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {Span, Span_JsonCodec, Span_UEBACodec} from './Span.js'

export class Chunk implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _sessionId: string;
    private readonly _text: string;
    private readonly _summary: string;
    private readonly _tags: Array<string>;
    private readonly _spans: Array<Span>;
    private readonly _score: number;

    constructor(id: string, sessionId: string, text: string, summary: string, tags: Array<string>, spans: Array<Span>, score: number) {
        this._id = id
        this._sessionId = sessionId
        this._text = text
        this._summary = summary
        this._tags = tags
        this._spans = spans
        this._score = score
    }

    public get id(): string {
        return this._id;
    }
    public get sessionId(): string {
        return this._sessionId;
    }
    public get text(): string {
        return this._text;
    }
    public get summary(): string {
        return this._summary;
    }
    public get tags(): Array<string> {
        return this._tags;
    }
    public get spans(): Array<Span> {
        return this._spans;
    }
    public get score(): number {
        return this._score;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            sessionId: this._sessionId,
            text: this._text,
            summary: this._summary,
            tags: this._tags,
            spans: this._spans,
            score: this._score
        };
    }

    public with(overrides: {id?: string; sessionId?: string; text?: string; summary?: string; tags?: Array<string>; spans?: Array<Span>; score?: number}): Chunk {
        return new Chunk(
            'id' in overrides ? overrides.id! : this._id,
            'sessionId' in overrides ? overrides.sessionId! : this._sessionId,
            'text' in overrides ? overrides.text! : this._text,
            'summary' in overrides ? overrides.summary! : this._summary,
            'tags' in overrides ? overrides.tags! : this._tags,
            'spans' in overrides ? overrides.spans! : this._spans,
            'score' in overrides ? overrides.score! : this._score
        );
    }

    public static fromPlain(obj: {id: string; sessionId: string; text: string; summary: string; tags: Array<string>; spans: Array<Span>; score: number}): Chunk {
        return new Chunk(
            obj.id,
            obj.sessionId,
            obj.text,
            obj.summary,
            obj.tags,
            obj.spans,
            obj.score
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Chunk.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Chunk.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Chunk'
    public baboonTypeIdentifier() {
        return Chunk.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return Chunk.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return Chunk.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return Chunk.BaboonMinReaderVersions
    }
    public static jsonCodec(): Chunk_JsonCodec {
        return Chunk_JsonCodec.instance
    }
    public static binCodec(): Chunk_UEBACodec {
        return Chunk_UEBACodec.instance
    }
}

export class Chunk_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: Chunk): unknown {
        if (this !== Chunk_JsonCodec.lazyInstance.value) {
          return Chunk_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "sessionId": value.sessionId,
            "text": value.text,
            "summary": value.summary,
            "tags": Array.from(value.tags),
            "spans": Array.from(value.spans).map(item => Span_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "score": value.score,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): Chunk {
        if (this !== Chunk_JsonCodec .lazyInstance.value) {
            return Chunk_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new Chunk (
            obj["id"] as string,
            obj["sessionId"] as string,
            obj["text"] as string,
            obj["summary"] as string,
            (obj["tags"] as unknown[]).map(item => item as string),
            (obj["spans"] as unknown[]).map(item => Span_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["score"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Chunk_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Chunk_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Chunk'
    public baboonTypeIdentifier() {
        return Chunk_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Chunk_JsonCodec())
    public static get instance(): Chunk_JsonCodec {
        return Chunk_JsonCodec.lazyInstance.value
    }
}

export class Chunk_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: Chunk, writer: BaboonBinWriter): void {
        if (this !== Chunk_UEBACodec.lazyInstance.value) {
            Chunk_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.id);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeUuid(buffer, value.sessionId);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 16)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.text);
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
                BinTools.writeString(buffer, value.summary);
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
                BinTools.writeI32(buffer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(buffer, item);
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
                BinTools.writeI32(buffer, Array.from(value.spans).length);
            for (const item of value.spans) {
                Span_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeF64(buffer, value.score);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.id);
            BinTools.writeUuid(writer, value.sessionId);
            BinTools.writeString(writer, value.text);
            BinTools.writeString(writer, value.summary);
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            BinTools.writeI32(writer, Array.from(value.spans).length);
            for (const item of value.spans) {
                Span_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeF64(writer, value.score);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): Chunk {
        if (this !== Chunk_UEBACodec .lazyInstance.value) {
            return Chunk_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const sessionId = BinTools.readUuid(reader);
        const text = BinTools.readString(reader);
        const summary = BinTools.readString(reader);
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const spans = Array.from({ length: BinTools.readCount(reader) }, () => Span_UEBACodec.instance.decode(ctx, reader));
        const score = BinTools.readF64(reader);
        return new Chunk(
            id,
            sessionId,
            text,
            summary,
            tags,
            spans,
            score,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return Chunk_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return Chunk_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#Chunk'
    public baboonTypeIdentifier() {
        return Chunk_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new Chunk_UEBACodec())
    public static get instance(): Chunk_UEBACodec {
        return Chunk_UEBACodec.lazyInstance.value
    }
}