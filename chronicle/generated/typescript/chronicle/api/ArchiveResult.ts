import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArchiveRow, ArchiveRow_JsonCodec, ArchiveRow_UEBACodec} from './ArchiveRow.js'
import {ArchiveTextScope, ArchiveTextScope_JsonCodec, ArchiveTextScope_UEBACodec} from './ArchiveTextScope.js'

export class ArchiveResult implements BaboonGeneratedLatest {
    private readonly _rows: Array<ArchiveRow>;
    private readonly _total: bigint;
    private readonly _nextCursor: string | undefined;
    private readonly _textScope: ArchiveTextScope;
    private readonly _annChunkLimitPerOperand: number | undefined;
    private readonly _relevanceOrdered: boolean;

    constructor(rows: Array<ArchiveRow>, total: bigint, nextCursor: string | undefined, textScope: ArchiveTextScope, annChunkLimitPerOperand: number | undefined, relevanceOrdered: boolean) {
        this._rows = rows
        this._total = total
        this._nextCursor = nextCursor
        this._textScope = textScope
        this._annChunkLimitPerOperand = annChunkLimitPerOperand
        this._relevanceOrdered = relevanceOrdered
    }

    public get rows(): Array<ArchiveRow> {
        return this._rows;
    }
    public get total(): bigint {
        return this._total;
    }
    public get nextCursor(): string | undefined {
        return this._nextCursor;
    }
    public get textScope(): ArchiveTextScope {
        return this._textScope;
    }
    public get annChunkLimitPerOperand(): number | undefined {
        return this._annChunkLimitPerOperand;
    }
    public get relevanceOrdered(): boolean {
        return this._relevanceOrdered;
    }

    public toJSON(): Record<string, unknown> {
        return {
            rows: this._rows,
            total: this._total,
            nextCursor: this._nextCursor !== undefined ? this._nextCursor : undefined,
            textScope: this._textScope,
            annChunkLimitPerOperand: this._annChunkLimitPerOperand !== undefined ? this._annChunkLimitPerOperand : undefined,
            relevanceOrdered: this._relevanceOrdered
        };
    }

    public with(overrides: {rows?: Array<ArchiveRow>; total?: bigint; nextCursor?: string | undefined; textScope?: ArchiveTextScope; annChunkLimitPerOperand?: number | undefined; relevanceOrdered?: boolean}): ArchiveResult {
        return new ArchiveResult(
            'rows' in overrides ? overrides.rows! : this._rows,
            'total' in overrides ? overrides.total! : this._total,
            'nextCursor' in overrides ? overrides.nextCursor! : this._nextCursor,
            'textScope' in overrides ? overrides.textScope! : this._textScope,
            'annChunkLimitPerOperand' in overrides ? overrides.annChunkLimitPerOperand! : this._annChunkLimitPerOperand,
            'relevanceOrdered' in overrides ? overrides.relevanceOrdered! : this._relevanceOrdered
        );
    }

    public static fromPlain(obj: {rows: Array<ArchiveRow>; total: bigint; nextCursor: string | undefined; textScope: ArchiveTextScope; annChunkLimitPerOperand: number | undefined; relevanceOrdered: boolean}): ArchiveResult {
        return new ArchiveResult(
            obj.rows,
            obj.total,
            obj.nextCursor,
            obj.textScope,
            obj.annChunkLimitPerOperand,
            obj.relevanceOrdered
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveResult'
    public baboonTypeIdentifier() {
        return ArchiveResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveResult_JsonCodec {
        return ArchiveResult_JsonCodec.instance
    }
    public static binCodec(): ArchiveResult_UEBACodec {
        return ArchiveResult_UEBACodec.instance
    }
}

export class ArchiveResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveResult): unknown {
        if (this !== ArchiveResult_JsonCodec.lazyInstance.value) {
          return ArchiveResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "rows": Array.from(value.rows).map(item => ArchiveRow_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "total": value.total.toString(),
            "nextCursor": value.nextCursor === undefined ? null : value.nextCursor,
            "textScope": ArchiveTextScope_JsonCodec.instance.encode(BaboonCodecContext.Default, value.textScope),
            "annChunkLimitPerOperand": value.annChunkLimitPerOperand === undefined ? null : value.annChunkLimitPerOperand,
            "relevanceOrdered": value.relevanceOrdered,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveResult {
        if (this !== ArchiveResult_JsonCodec .lazyInstance.value) {
            return ArchiveResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveResult (
            (obj["rows"] as unknown[]).map(item => ArchiveRow_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            BaboonJsonDecode.i64(obj["total"]),
            obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] === undefined || obj["nextCursor"] === null ? undefined : obj["nextCursor"] as string,
            ArchiveTextScope_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["textScope"]),
            obj["annChunkLimitPerOperand"] === undefined || obj["annChunkLimitPerOperand"] === null ? undefined : obj["annChunkLimitPerOperand"] === undefined || obj["annChunkLimitPerOperand"] === null ? undefined : BaboonJsonDecode.i32(obj["annChunkLimitPerOperand"]),
            obj["relevanceOrdered"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveResult'
    public baboonTypeIdentifier() {
        return ArchiveResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveResult_JsonCodec())
    public static get instance(): ArchiveResult_JsonCodec {
        return ArchiveResult_JsonCodec.lazyInstance.value
    }
}

export class ArchiveResult_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveResult, writer: BaboonBinWriter): void {
        if (this !== ArchiveResult_UEBACodec.lazyInstance.value) {
            ArchiveResult_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeI32(buffer, Array.from(value.rows).length);
            for (const item of value.rows) {
                ArchiveRow_UEBACodec.instance.encode(ctx, item, buffer);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeI64(buffer, value.total);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 8)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.nextCursor === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.nextCursor);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                ArchiveTextScope_UEBACodec.instance.encode(ctx, value.textScope, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.annChunkLimitPerOperand === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeI32(buffer, value.annChunkLimitPerOperand);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!([5, 1].includes(length))) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.relevanceOrdered);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeI32(writer, Array.from(value.rows).length);
            for (const item of value.rows) {
                ArchiveRow_UEBACodec.instance.encode(ctx, item, writer);
            }
            BinTools.writeI64(writer, value.total);
            if (value.nextCursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.nextCursor);
            }
            ArchiveTextScope_UEBACodec.instance.encode(ctx, value.textScope, writer);
            if (value.annChunkLimitPerOperand === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeI32(writer, value.annChunkLimitPerOperand);
            }
            BinTools.writeBool(writer, value.relevanceOrdered);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveResult {
        if (this !== ArchiveResult_UEBACodec .lazyInstance.value) {
            return ArchiveResult_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const rows = Array.from({ length: BinTools.readCount(reader) }, () => ArchiveRow_UEBACodec.instance.decode(ctx, reader));
        const total = BinTools.readI64(reader);
        const nextCursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const textScope = ArchiveTextScope_UEBACodec.instance.decode(ctx, reader);
        const annChunkLimitPerOperand = (!BinTools.readBool(reader) ? undefined : BinTools.readI32(reader));
        const relevanceOrdered = BinTools.readBool(reader);
        return new ArchiveResult(
            rows,
            total,
            nextCursor,
            textScope,
            annChunkLimitPerOperand,
            relevanceOrdered,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveResult_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveResult_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveResult'
    public baboonTypeIdentifier() {
        return ArchiveResult_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveResult_UEBACodec())
    public static get instance(): ArchiveResult_UEBACodec {
        return ArchiveResult_UEBACodec.lazyInstance.value
    }
}