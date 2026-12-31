import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {FindRecord, FindRecord_JsonCodec, FindRecord_UEBACodec} from './FindRecord.js'
import {RetrievalMode, RetrievalMode_JsonCodec, RetrievalMode_UEBACodec} from './RetrievalMode.js'

export class FindResult implements BaboonGeneratedLatest {
    private readonly _records: Array<FindRecord>;
    private readonly _cursor: string | undefined;
    private readonly _mode: RetrievalMode | undefined;
    private readonly _defaulted: boolean;
    private readonly _fallbackReason: string | undefined;
    private readonly _relevanceOrdered: boolean;
    private readonly _total: bigint | undefined;
    private readonly _nearestPerText: number | undefined;
    private readonly _pending: bigint;

    constructor(records: Array<FindRecord>, cursor: string | undefined, mode: RetrievalMode | undefined, defaulted: boolean, fallbackReason: string | undefined, relevanceOrdered: boolean, total: bigint | undefined, nearestPerText: number | undefined, pending: bigint) {
        this._records = records
        this._cursor = cursor
        this._mode = mode
        this._defaulted = defaulted
        this._fallbackReason = fallbackReason
        this._relevanceOrdered = relevanceOrdered
        this._total = total
        this._nearestPerText = nearestPerText
        this._pending = pending
    }

    public get records(): Array<FindRecord> {
        return this._records;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }
    public get mode(): RetrievalMode | undefined {
        return this._mode;
    }
    public get defaulted(): boolean {
        return this._defaulted;
    }
    public get fallbackReason(): string | undefined {
        return this._fallbackReason;
    }
    public get relevanceOrdered(): boolean {
        return this._relevanceOrdered;
    }
    public get total(): bigint | undefined {
        return this._total;
    }
    public get nearestPerText(): number | undefined {
        return this._nearestPerText;
    }
    public get pending(): bigint {
        return this._pending;
    }

    public toJSON(): Record<string, unknown> {
        return {
            records: this._records,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            mode: this._mode !== undefined ? this._mode : undefined,
            defaulted: this._defaulted,
            fallbackReason: this._fallbackReason !== undefined ? this._fallbackReason : undefined,
            relevanceOrdered: this._relevanceOrdered,
            total: this._total !== undefined ? this._total : undefined,
            nearestPerText: this._nearestPerText !== undefined ? this._nearestPerText : undefined,
            pending: this._pending
        };
    }

    public with(overrides: {records?: Array<FindRecord>; cursor?: string | undefined; mode?: RetrievalMode | undefined; defaulted?: boolean; fallbackReason?: string | undefined; relevanceOrdered?: boolean; total?: bigint | undefined; nearestPerText?: number | undefined; pending?: bigint}): FindResult {
        return new FindResult(
            'records' in overrides ? overrides.records! : this._records,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'mode' in overrides ? overrides.mode! : this._mode,
            'defaulted' in overrides ? overrides.defaulted! : this._defaulted,
            'fallbackReason' in overrides ? overrides.fallbackReason! : this._fallbackReason,
            'relevanceOrdered' in overrides ? overrides.relevanceOrdered! : this._relevanceOrdered,
            'total' in overrides ? overrides.total! : this._total,
            'nearestPerText' in overrides ? overrides.nearestPerText! : this._nearestPerText,
            'pending' in overrides ? overrides.pending! : this._pending
        );
    }

    public static fromPlain(obj: {records: Array<FindRecord>; cursor: string | undefined; mode: RetrievalMode | undefined; defaulted: boolean; fallbackReason: string | undefined; relevanceOrdered: boolean; total: bigint | undefined; nearestPerText: number | undefined; pending: bigint}): FindResult {
        return new FindResult(
            obj.records,
            obj.cursor,
            obj.mode,
            obj.defaulted,
            obj.fallbackReason,
            obj.relevanceOrdered,
            obj.total,
            obj.nearestPerText,
            obj.pending
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindResult'
    public baboonTypeIdentifier() {
        return FindResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.0.0"]
    public baboonSameInVersions() {
        return FindResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.0.0": "identical" }
    public baboonForwardReadable() {
        return FindResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.0.0", "prefix-compact": "1.0.0", "prefix-any-mode": "1.0.0", "identical": "1.0.0" }
    public baboonMinReaderVersions() {
        return FindResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): FindResult_JsonCodec {
        return FindResult_JsonCodec.instance
    }
    public static binCodec(): FindResult_UEBACodec {
        return FindResult_UEBACodec.instance
    }
}

export class FindResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: FindResult): unknown {
        if (this !== FindResult_JsonCodec.lazyInstance.value) {
          return FindResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "records": Array.from(value.records).map(item => FindRecord_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "cursor": value.cursor === undefined ? null : value.cursor,
            "mode": value.mode === undefined ? null : RetrievalMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "defaulted": value.defaulted,
            "fallbackReason": value.fallbackReason === undefined ? null : value.fallbackReason,
            "relevanceOrdered": value.relevanceOrdered,
            "total": value.total === undefined ? null : value.total.toString(),
            "nearestPerText": value.nearestPerText === undefined ? null : value.nearestPerText,
            "pending": value.pending.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): FindResult {
        if (this !== FindResult_JsonCodec .lazyInstance.value) {
            return FindResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new FindResult (
            (obj["records"] as unknown[]).map(item => FindRecord_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            obj["mode"] === undefined || obj["mode"] === null ? undefined : obj["mode"] === undefined || obj["mode"] === null ? undefined : RetrievalMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            obj["defaulted"] as boolean,
            obj["fallbackReason"] === undefined || obj["fallbackReason"] === null ? undefined : obj["fallbackReason"] === undefined || obj["fallbackReason"] === null ? undefined : obj["fallbackReason"] as string,
            obj["relevanceOrdered"] as boolean,
            obj["total"] === undefined || obj["total"] === null ? undefined : obj["total"] === undefined || obj["total"] === null ? undefined : BaboonJsonDecode.i64(obj["total"]),
            obj["nearestPerText"] === undefined || obj["nearestPerText"] === null ? undefined : obj["nearestPerText"] === undefined || obj["nearestPerText"] === null ? undefined : BaboonJsonDecode.i32(obj["nearestPerText"]),
            BaboonJsonDecode.i64(obj["pending"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindResult'
    public baboonTypeIdentifier() {
        return FindResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindResult_JsonCodec())
    public static get instance(): FindResult_JsonCodec {
        return FindResult_JsonCodec.lazyInstance.value
    }
}

export class FindResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: FindResult, writer: BaboonBinWriter): void {
        if (this !== FindResult_UEBACodec.lazyInstance.value) {
            FindResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.records).length);
            for (const item of value.records) {
                FindRecord_UEBACodec.instance.encode(ctx, item, buffer);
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
                if (value.cursor === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.cursor);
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
                if (value.mode === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                RetrievalMode_UEBACodec.instance.encode(ctx, value.mode, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([2, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.defaulted);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.fallbackReason === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.fallbackReason);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.relevanceOrdered);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.total === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI64(buffer, value.total);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([9, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.nearestPerText === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.nearestPerText);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.pending);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.records).length);
            for (const item of value.records) {
                FindRecord_UEBACodec.instance.encode(ctx, item, writer);
            }
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            if (value.mode === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                RetrievalMode_UEBACodec.instance.encode(ctx, value.mode, writer);
            }
            BinTools.writeBool(writer, value.defaulted);
            if (value.fallbackReason === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.fallbackReason);
            }
            BinTools.writeBool(writer, value.relevanceOrdered);
            if (value.total === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI64(writer, value.total);
            }
            if (value.nearestPerText === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.nearestPerText);
            }
            BinTools.writeI64(writer, value.pending);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): FindResult {
        if (this !== FindResult_UEBACodec .lazyInstance.value) {
            return FindResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 6);
        if (ctx.useIndices && indexCount !== 6) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const records = Array.from({ length: BinTools.readCount(reader) }, () => FindRecord_UEBACodec.instance.decode(ctx, reader));
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const mode = (!BinTools.readBool(reader) ? undefined : RetrievalMode_UEBACodec.instance.decode(ctx, reader));
        const defaulted = BinTools.readBool(reader);
        const fallbackReason = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const relevanceOrdered = BinTools.readBool(reader);
        const total = (!BinTools.readBool(reader) ? undefined : BinTools.readI64(reader));
        const nearestPerText = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const pending = BinTools.readI64(reader);
        return new FindResult(
            records,
            cursor,
            mode,
            defaulted,
            fallbackReason,
            relevanceOrdered,
            total,
            nearestPerText,
            pending,
        );
    }

    public static readonly BaboonDomainVersion = '1.0.0'
    public baboonDomainVersion() {
        return FindResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'haystack.api'
    public baboonDomainIdentifier() {
        return FindResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'haystack.api/:#FindResult'
    public baboonTypeIdentifier() {
        return FindResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new FindResult_UEBACodec())
    public static get instance(): FindResult_UEBACodec {
        return FindResult_UEBACodec.lazyInstance.value
    }
}