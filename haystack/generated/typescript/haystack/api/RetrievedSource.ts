import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'

export class RetrievedSource implements BaboonGeneratedLatest {
    private readonly _key: string;
    private readonly _revision: number;
    private readonly _pointer: string;
    private readonly _text: string;
    private readonly _score: number;
    private readonly _generation: string;
    private readonly _profile: string | undefined;
    private readonly _embeddingSpace: string | undefined;
    private readonly _policy: string;
    private readonly _field: string;
    private readonly _start: number | undefined;
    private readonly _end: number | undefined;

    constructor(key: string, revision: number, pointer: string, text: string, score: number, generation: string, profile: string | undefined, embeddingSpace: string | undefined, policy: string, field: string, start: number | undefined, end: number | undefined) {
        this._key = key
        this._revision = revision
        this._pointer = pointer
        this._text = text
        this._score = score
        this._generation = generation
        this._profile = profile
        this._embeddingSpace = embeddingSpace
        this._policy = policy
        this._field = field
        this._start = start
        this._end = end
    }

    public get key(): string {
        return this._key;
    }
    public get revision(): number {
        return this._revision;
    }
    public get pointer(): string {
        return this._pointer;
    }
    public get text(): string {
        return this._text;
    }
    public get score(): number {
        return this._score;
    }
    public get generation(): string {
        return this._generation;
    }
    public get profile(): string | undefined {
        return this._profile;
    }
    public get embeddingSpace(): string | undefined {
        return this._embeddingSpace;
    }
    public get policy(): string {
        return this._policy;
    }
    public get field(): string {
        return this._field;
    }
    public get start(): number | undefined {
        return this._start;
    }
    public get end(): number | undefined {
        return this._end;
    }

    public toJSON(): Record<string, unknown> {
        return {
            key: this._key,
            revision: this._revision,
            pointer: this._pointer,
            text: this._text,
            score: this._score,
            generation: this._generation,
            profile: this._profile !== undefined ? this._profile : undefined,
            embeddingSpace: this._embeddingSpace !== undefined ? this._embeddingSpace : undefined,
            policy: this._policy,
            field: this._field,
            start: this._start !== undefined ? this._start : undefined,
            end: this._end !== undefined ? this._end : undefined
        };
    }

    public with(overrides: {key?: string; revision?: number; pointer?: string; text?: string; score?: number; generation?: string; profile?: string | undefined; embeddingSpace?: string | undefined; policy?: string; field?: string; start?: number | undefined; end?: number | undefined}): RetrievedSource {
        return new RetrievedSource(
            'key' in overrides ? overrides.key! : this._key,
            'revision' in overrides ? overrides.revision! : this._revision,
            'pointer' in overrides ? overrides.pointer! : this._pointer,
            'text' in overrides ? overrides.text! : this._text,
            'score' in overrides ? overrides.score! : this._score,
            'generation' in overrides ? overrides.generation! : this._generation,
            'profile' in overrides ? overrides.profile! : this._profile,
            'embeddingSpace' in overrides ? overrides.embeddingSpace! : this._embeddingSpace,
            'policy' in overrides ? overrides.policy! : this._policy,
            'field' in overrides ? overrides.field! : this._field,
            'start' in overrides ? overrides.start! : this._start,
            'end' in overrides ? overrides.end! : this._end
        );
    }

    public static fromPlain(obj: {key: string; revision: number; pointer: string; text: string; score: number; generation: string; profile: string | undefined; embeddingSpace: string | undefined; policy: string; field: string; start: number | undefined; end: number | undefined}): RetrievedSource {
        return new RetrievedSource(
            obj.key,
            obj.revision,
            obj.pointer,
            obj.text,
            obj.score,
            obj.generation,
            obj.profile,
            obj.embeddingSpace,
            obj.policy,
            obj.field,
            obj.start,
            obj.end
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrievedSource.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrievedSource.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrievedSource'
    public baboonTypeIdentifier() {
        return RetrievedSource.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return RetrievedSource.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return RetrievedSource.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return RetrievedSource.BaboonMinReaderVersions
    }
    public static jsonCodec(): RetrievedSource_JsonCodec {
        return RetrievedSource_JsonCodec.instance
    }
    public static binCodec(): RetrievedSource_UEBACodec {
        return RetrievedSource_UEBACodec.instance
    }
}

export class RetrievedSource_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: RetrievedSource): unknown {
        if (this !== RetrievedSource_JsonCodec.lazyInstance.value) {
          return RetrievedSource_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "key": value.key,
            "revision": value.revision,
            "pointer": value.pointer,
            "text": value.text,
            "score": value.score,
            "generation": value.generation,
            "profile": value.profile === undefined ? null : value.profile,
            "embeddingSpace": value.embeddingSpace === undefined ? null : value.embeddingSpace,
            "policy": value.policy,
            "field": value.field,
            "start": value.start === undefined ? null : value.start,
            "end": value.end === undefined ? null : value.end,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): RetrievedSource {
        if (this !== RetrievedSource_JsonCodec .lazyInstance.value) {
            return RetrievedSource_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new RetrievedSource (
            obj["key"] as string,
            BaboonJsonDecode.i32(obj["revision"]),
            obj["pointer"] as string,
            obj["text"] as string,
            obj["score"] as number,
            obj["generation"] as string,
            obj["profile"] === undefined || obj["profile"] === null ? undefined : obj["profile"] === undefined || obj["profile"] === null ? undefined : obj["profile"] as string,
            obj["embeddingSpace"] === undefined || obj["embeddingSpace"] === null ? undefined : obj["embeddingSpace"] === undefined || obj["embeddingSpace"] === null ? undefined : obj["embeddingSpace"] as string,
            obj["policy"] as string,
            obj["field"] as string,
            obj["start"] === undefined || obj["start"] === null ? undefined : obj["start"] === undefined || obj["start"] === null ? undefined : BaboonJsonDecode.i32(obj["start"]),
            obj["end"] === undefined || obj["end"] === null ? undefined : obj["end"] === undefined || obj["end"] === null ? undefined : BaboonJsonDecode.i32(obj["end"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrievedSource_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrievedSource_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrievedSource'
    public baboonTypeIdentifier() {
        return RetrievedSource_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrievedSource_JsonCodec())
    public static get instance(): RetrievedSource_JsonCodec {
        return RetrievedSource_JsonCodec.lazyInstance.value
    }
}

export class RetrievedSource_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: RetrievedSource, writer: BaboonBinWriter): void {
        if (this !== RetrievedSource_UEBACodec.lazyInstance.value) {
            RetrievedSource_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.key);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI32(buffer, value.revision);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.pointer);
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
                BinTools.writeString(buffer, value.text);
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
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.generation);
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
                if (value.profile === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.profile);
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
                if (value.embeddingSpace === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.embeddingSpace);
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
                BinTools.writeString(buffer, value.policy);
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
                BinTools.writeString(buffer, value.field);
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
                if (value.start === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.start);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.end === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.end);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.key);
            BinTools.writeI32(writer, value.revision);
            BinTools.writeString(writer, value.pointer);
            BinTools.writeString(writer, value.text);
            BinTools.writeF64(writer, value.score);
            BinTools.writeString(writer, value.generation);
            if (value.profile === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.profile);
            }
            if (value.embeddingSpace === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.embeddingSpace);
            }
            BinTools.writeString(writer, value.policy);
            BinTools.writeString(writer, value.field);
            if (value.start === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.start);
            }
            if (value.end === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.end);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): RetrievedSource {
        if (this !== RetrievedSource_UEBACodec .lazyInstance.value) {
            return RetrievedSource_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 10);
        if (ctx.useIndices && indexCount !== 10) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const key = BinTools.readString(reader);
        const revision = BinTools.readI32(reader);
        const pointer = BinTools.readString(reader);
        const text = BinTools.readString(reader);
        const score = BinTools.readF64(reader);
        const generation = BinTools.readString(reader);
        const profile = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const embeddingSpace = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const policy = BinTools.readString(reader);
        const field = BinTools.readString(reader);
        const start = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const end = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        return new RetrievedSource(
            key,
            revision,
            pointer,
            text,
            score,
            generation,
            profile,
            embeddingSpace,
            policy,
            field,
            start,
            end,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return RetrievedSource_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return RetrievedSource_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#RetrievedSource'
    public baboonTypeIdentifier() {
        return RetrievedSource_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new RetrievedSource_UEBACodec())
    public static get instance(): RetrievedSource_UEBACodec {
        return RetrievedSource_UEBACodec.lazyInstance.value
    }
}