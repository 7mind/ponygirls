import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {FindDescription, FindDescription_JsonCodec, FindDescription_UEBACodec} from './FindDescription.js'
import {FindEvidence, FindEvidence_JsonCodec, FindEvidence_UEBACodec} from './FindEvidence.js'
import {Summary, Summary_JsonCodec, Summary_UEBACodec} from './Summary.js'

export class FindRecord implements BaboonGeneratedLatest {
    private readonly _summary: Summary;
    private readonly _score: string | undefined;
    private readonly _description: FindDescription | undefined;
    private readonly _evidence: Array<FindEvidence>;

    constructor(summary: Summary, score: string | undefined, description: FindDescription | undefined, evidence: Array<FindEvidence>) {
        this._summary = summary
        this._score = score
        this._description = description
        this._evidence = evidence
    }

    public get summary(): Summary {
        return this._summary;
    }
    public get score(): string | undefined {
        return this._score;
    }
    public get description(): FindDescription | undefined {
        return this._description;
    }
    public get evidence(): Array<FindEvidence> {
        return this._evidence;
    }

    public toJSON(): Record<string, unknown> {
        return {
            summary: this._summary,
            score: this._score !== undefined ? this._score : undefined,
            description: this._description !== undefined ? this._description : undefined,
            evidence: this._evidence
        };
    }

    public with(overrides: {summary?: Summary; score?: string | undefined; description?: FindDescription | undefined; evidence?: Array<FindEvidence>}): FindRecord {
        return new FindRecord(
            'summary' in overrides ? overrides.summary! : this._summary,
            'score' in overrides ? overrides.score! : this._score,
            'description' in overrides ? overrides.description! : this._description,
            'evidence' in overrides ? overrides.evidence! : this._evidence
        );
    }

    public static fromPlain(obj: {summary: Summary; score: string | undefined; description: FindDescription | undefined; evidence: Array<FindEvidence>}): FindRecord {
        return new FindRecord(
            obj.summary,
            obj.score,
            obj.description,
            obj.evidence
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindRecord.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindRecord.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindRecord'
    public baboonTypeIdentifier() {
        return FindRecord.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return FindRecord.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return FindRecord.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return FindRecord.BaboonMinReaderVersions
    }
    public static jsonCodec(): FindRecord_JsonCodec {
        return FindRecord_JsonCodec.instance
    }
    public static binCodec(): FindRecord_UEBACodec {
        return FindRecord_UEBACodec.instance
    }
}

export class FindRecord_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindRecord): unknown {
        if (this !== FindRecord_JsonCodec.lazyInstance.value) {
          return FindRecord_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "summary": Summary_JsonCodec.instance.encode(BaboonCodecContext.Default, value.summary),
            "score": value.score === undefined ? null : value.score,
            "description": value.description === undefined ? null : FindDescription_JsonCodec.instance.encode(BaboonCodecContext.Default, value.description),
            "evidence": Array.from(value.evidence).map(item => FindEvidence_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindRecord {
        if (this !== FindRecord_JsonCodec .lazyInstance.value) {
            return FindRecord_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindRecord (
            Summary_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["summary"]),
            obj["score"] === undefined || obj["score"] === null ? undefined : obj["score"] === undefined || obj["score"] === null ? undefined : obj["score"] as string,
            obj["description"] === undefined || obj["description"] === null ? undefined : obj["description"] === undefined || obj["description"] === null ? undefined : FindDescription_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["description"]),
            (obj["evidence"] as unknown[]).map(item => FindEvidence_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindRecord_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindRecord_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindRecord'
    public baboonTypeIdentifier() {
        return FindRecord_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindRecord_JsonCodec())
    public static get instance(): FindRecord_JsonCodec {
        return FindRecord_JsonCodec.lazyInstance.value
    }
}

export class FindRecord_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: FindRecord, writer: BaboonBinWriter): void {
        if (this !== FindRecord_UEBACodec.lazyInstance.value) {
            FindRecord_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                Summary_UEBACodec.instance.encode(ctx, value.summary, buffer);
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
                if (value.score === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.score);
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
                if (value.description === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                FindDescription_UEBACodec.instance.encode(ctx, value.description, buffer);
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
                BinTools.writeI32(buffer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                FindEvidence_UEBACodec.instance.encode(ctx, item, buffer);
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
            Summary_UEBACodec.instance.encode(ctx, value.summary, writer);
            if (value.score === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.score);
            }
            if (value.description === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                FindDescription_UEBACodec.instance.encode(ctx, value.description, writer);
            }
            BinTools.writeI32(writer, Array.from(value.evidence).length);
            for (const item of value.evidence) {
                FindEvidence_UEBACodec.instance.encode(ctx, item, writer);
            }
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): FindRecord {
        if (this !== FindRecord_UEBACodec .lazyInstance.value) {
            return FindRecord_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const summary = Summary_UEBACodec.instance.decode(ctx, reader);
        const score = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const description = (!BinTools.readBool(reader) ? undefined : FindDescription_UEBACodec.instance.decode(ctx, reader));
        const evidence = Array.from({ length: BinTools.readCount(reader) }, () => FindEvidence_UEBACodec.instance.decode(ctx, reader));
        return new FindRecord(
            summary,
            score,
            description,
            evidence,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindRecord_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindRecord_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindRecord'
    public baboonTypeIdentifier() {
        return FindRecord_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindRecord_UEBACodec())
    public static get instance(): FindRecord_UEBACodec {
        return FindRecord_UEBACodec.lazyInstance.value
    }
}