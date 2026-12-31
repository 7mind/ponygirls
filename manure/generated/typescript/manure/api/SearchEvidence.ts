import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {EvidenceField, EvidenceField_JsonCodec, EvidenceField_UEBACodec} from './EvidenceField.js'

export class SearchEvidence implements BaboonGeneratedLatest {
    private readonly _field: EvidenceField;
    private readonly _path: string | undefined;
    private readonly _text: string;
    private readonly _score: number;

    constructor(field: EvidenceField, path: string | undefined, text: string, score: number) {
        this._field = field
        this._path = path
        this._text = text
        this._score = score
    }

    public get field(): EvidenceField {
        return this._field;
    }
    public get path(): string | undefined {
        return this._path;
    }
    public get text(): string {
        return this._text;
    }
    public get score(): number {
        return this._score;
    }

    public toJSON(): Record<string, unknown> {
        return {
            field: this._field,
            path: this._path !== undefined ? this._path : undefined,
            text: this._text,
            score: this._score
        };
    }

    public with(overrides: {field?: EvidenceField; path?: string | undefined; text?: string; score?: number}): SearchEvidence {
        return new SearchEvidence(
            'field' in overrides ? overrides.field! : this._field,
            'path' in overrides ? overrides.path! : this._path,
            'text' in overrides ? overrides.text! : this._text,
            'score' in overrides ? overrides.score! : this._score
        );
    }

    public static fromPlain(obj: {field: EvidenceField; path: string | undefined; text: string; score: number}): SearchEvidence {
        return new SearchEvidence(
            obj.field,
            obj.path,
            obj.text,
            obj.score
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchEvidence.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchEvidence.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchEvidence'
    public baboonTypeIdentifier() {
        return SearchEvidence.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return SearchEvidence.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return SearchEvidence.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return SearchEvidence.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchEvidence_JsonCodec {
        return SearchEvidence_JsonCodec.instance
    }
    public static binCodec(): SearchEvidence_UEBACodec {
        return SearchEvidence_UEBACodec.instance
    }
}

export class SearchEvidence_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchEvidence): unknown {
        if (this !== SearchEvidence_JsonCodec.lazyInstance.value) {
          return SearchEvidence_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "field": EvidenceField_JsonCodec.instance.encode(BaboonCodecContext.Default, value.field),
            "path": value.path === undefined ? null : value.path,
            "text": value.text,
            "score": value.score,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchEvidence {
        if (this !== SearchEvidence_JsonCodec .lazyInstance.value) {
            return SearchEvidence_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchEvidence (
            EvidenceField_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["field"]),
            obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] === undefined || obj["path"] === null ? undefined : obj["path"] as string,
            obj["text"] as string,
            obj["score"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchEvidence_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchEvidence_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchEvidence'
    public baboonTypeIdentifier() {
        return SearchEvidence_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchEvidence_JsonCodec())
    public static get instance(): SearchEvidence_JsonCodec {
        return SearchEvidence_JsonCodec.lazyInstance.value
    }
}

export class SearchEvidence_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: SearchEvidence, writer: BaboonBinWriter): void {
        if (this !== SearchEvidence_UEBACodec.lazyInstance.value) {
            SearchEvidence_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                
                EvidenceField_UEBACodec.instance.encode(ctx, value.field, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.path === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.path);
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            EvidenceField_UEBACodec.instance.encode(ctx, value.field, writer);
            if (value.path === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.path);
            }
            BinTools.writeString(writer, value.text);
            BinTools.writeF64(writer, value.score);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): SearchEvidence {
        if (this !== SearchEvidence_UEBACodec .lazyInstance.value) {
            return SearchEvidence_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const field = EvidenceField_UEBACodec.instance.decode(ctx, reader);
        const path = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const text = BinTools.readString(reader);
        const score = BinTools.readF64(reader);
        return new SearchEvidence(
            field,
            path,
            text,
            score,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return SearchEvidence_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'manure.api'
    public baboonDomainIdentifier() {
        return SearchEvidence_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'manure.api/:#SearchEvidence'
    public baboonTypeIdentifier() {
        return SearchEvidence_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchEvidence_UEBACodec())
    public static get instance(): SearchEvidence_UEBACodec {
        return SearchEvidence_UEBACodec.lazyInstance.value
    }
}