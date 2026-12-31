import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {PassagePoint, PassagePoint_JsonCodec, PassagePoint_UEBACodec} from './PassagePoint.js'

export class PassageInfo implements BaboonGeneratedLatest {
    private readonly _id: string;
    private readonly _ordinal: number;
    private readonly _summary: string;
    private readonly _tags: Array<string>;
    private readonly _start: PassagePoint;
    private readonly _end: PassagePoint;
    private readonly _sourceBytes: bigint;
    private readonly _spanCount: bigint;
    private readonly _pieceCount: bigint;

    constructor(id: string, ordinal: number, summary: string, tags: Array<string>, start: PassagePoint, end: PassagePoint, sourceBytes: bigint, spanCount: bigint, pieceCount: bigint) {
        this._id = id
        this._ordinal = ordinal
        this._summary = summary
        this._tags = tags
        this._start = start
        this._end = end
        this._sourceBytes = sourceBytes
        this._spanCount = spanCount
        this._pieceCount = pieceCount
    }

    public get id(): string {
        return this._id;
    }
    public get ordinal(): number {
        return this._ordinal;
    }
    public get summary(): string {
        return this._summary;
    }
    public get tags(): Array<string> {
        return this._tags;
    }
    public get start(): PassagePoint {
        return this._start;
    }
    public get end(): PassagePoint {
        return this._end;
    }
    public get sourceBytes(): bigint {
        return this._sourceBytes;
    }
    public get spanCount(): bigint {
        return this._spanCount;
    }
    public get pieceCount(): bigint {
        return this._pieceCount;
    }

    public toJSON(): Record<string, unknown> {
        return {
            id: this._id,
            ordinal: this._ordinal,
            summary: this._summary,
            tags: this._tags,
            start: this._start,
            end: this._end,
            sourceBytes: this._sourceBytes,
            spanCount: this._spanCount,
            pieceCount: this._pieceCount
        };
    }

    public with(overrides: {id?: string; ordinal?: number; summary?: string; tags?: Array<string>; start?: PassagePoint; end?: PassagePoint; sourceBytes?: bigint; spanCount?: bigint; pieceCount?: bigint}): PassageInfo {
        return new PassageInfo(
            'id' in overrides ? overrides.id! : this._id,
            'ordinal' in overrides ? overrides.ordinal! : this._ordinal,
            'summary' in overrides ? overrides.summary! : this._summary,
            'tags' in overrides ? overrides.tags! : this._tags,
            'start' in overrides ? overrides.start! : this._start,
            'end' in overrides ? overrides.end! : this._end,
            'sourceBytes' in overrides ? overrides.sourceBytes! : this._sourceBytes,
            'spanCount' in overrides ? overrides.spanCount! : this._spanCount,
            'pieceCount' in overrides ? overrides.pieceCount! : this._pieceCount
        );
    }

    public static fromPlain(obj: {id: string; ordinal: number; summary: string; tags: Array<string>; start: PassagePoint; end: PassagePoint; sourceBytes: bigint; spanCount: bigint; pieceCount: bigint}): PassageInfo {
        return new PassageInfo(
            obj.id,
            obj.ordinal,
            obj.summary,
            obj.tags,
            obj.start,
            obj.end,
            obj.sourceBytes,
            obj.spanCount,
            obj.pieceCount
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageInfo.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageInfo.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageInfo'
    public baboonTypeIdentifier() {
        return PassageInfo.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return PassageInfo.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return PassageInfo.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return PassageInfo.BaboonMinReaderVersions
    }
    public static jsonCodec(): PassageInfo_JsonCodec {
        return PassageInfo_JsonCodec.instance
    }
    public static binCodec(): PassageInfo_UEBACodec {
        return PassageInfo_UEBACodec.instance
    }
}

export class PassageInfo_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: PassageInfo): unknown {
        if (this !== PassageInfo_JsonCodec.lazyInstance.value) {
          return PassageInfo_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "id": value.id,
            "ordinal": value.ordinal,
            "summary": value.summary,
            "tags": Array.from(value.tags),
            "start": PassagePoint_JsonCodec.instance.encode(BaboonCodecContext.Default, value.start),
            "end": PassagePoint_JsonCodec.instance.encode(BaboonCodecContext.Default, value.end),
            "sourceBytes": value.sourceBytes.toString(),
            "spanCount": value.spanCount.toString(),
            "pieceCount": value.pieceCount.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): PassageInfo {
        if (this !== PassageInfo_JsonCodec .lazyInstance.value) {
            return PassageInfo_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new PassageInfo (
            obj["id"] as string,
            BaboonJsonDecode.i32(obj["ordinal"]),
            obj["summary"] as string,
            (obj["tags"] as unknown[]).map(item => item as string),
            PassagePoint_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["start"]),
            PassagePoint_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["end"]),
            BaboonJsonDecode.i64(obj["sourceBytes"]),
            BaboonJsonDecode.i64(obj["spanCount"]),
            BaboonJsonDecode.i64(obj["pieceCount"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageInfo_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageInfo_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageInfo'
    public baboonTypeIdentifier() {
        return PassageInfo_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageInfo_JsonCodec())
    public static get instance(): PassageInfo_JsonCodec {
        return PassageInfo_JsonCodec.lazyInstance.value
    }
}

export class PassageInfo_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: PassageInfo, writer: BaboonBinWriter): void {
        if (this !== PassageInfo_UEBACodec.lazyInstance.value) {
            PassageInfo_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                BinTools.writeI32(buffer, value.ordinal);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                PassagePoint_UEBACodec.instance.encode(ctx, value.start, buffer);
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
                PassagePoint_UEBACodec.instance.encode(ctx, value.end, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.sourceBytes);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.spanCount);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.pieceCount);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeUuid(writer, value.id);
            BinTools.writeI32(writer, value.ordinal);
            BinTools.writeString(writer, value.summary);
            BinTools.writeI32(writer, Array.from(value.tags).length);
            for (const item of value.tags) {
                BinTools.writeString(writer, item);
            }
            PassagePoint_UEBACodec.instance.encode(ctx, value.start, writer);
            PassagePoint_UEBACodec.instance.encode(ctx, value.end, writer);
            BinTools.writeI64(writer, value.sourceBytes);
            BinTools.writeI64(writer, value.spanCount);
            BinTools.writeI64(writer, value.pieceCount);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): PassageInfo {
        if (this !== PassageInfo_UEBACodec .lazyInstance.value) {
            return PassageInfo_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 4);
        if (ctx.useIndices && indexCount !== 4) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const id = BinTools.readUuid(reader);
        const ordinal = BinTools.readI32(reader);
        const summary = BinTools.readString(reader);
        const tags = Array.from({ length: BinTools.readCount(reader) }, () => BinTools.readString(reader));
        const start = PassagePoint_UEBACodec.instance.decode(ctx, reader);
        const end = PassagePoint_UEBACodec.instance.decode(ctx, reader);
        const sourceBytes = BinTools.readI64(reader);
        const spanCount = BinTools.readI64(reader);
        const pieceCount = BinTools.readI64(reader);
        return new PassageInfo(
            id,
            ordinal,
            summary,
            tags,
            start,
            end,
            sourceBytes,
            spanCount,
            pieceCount,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return PassageInfo_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return PassageInfo_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#PassageInfo'
    public baboonTypeIdentifier() {
        return PassageInfo_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new PassageInfo_UEBACodec())
    public static get instance(): PassageInfo_UEBACodec {
        return PassageInfo_UEBACodec.lazyInstance.value
    }
}