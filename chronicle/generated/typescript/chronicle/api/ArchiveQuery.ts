import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ArchiveSort, ArchiveSort_JsonCodec, ArchiveSort_UEBACodec} from './ArchiveSort.js'
import {SortDirection, SortDirection_JsonCodec, SortDirection_UEBACodec} from './SortDirection.js'

export class ArchiveQuery implements BaboonGeneratedLatest {
    private readonly _expression: string;
    private readonly _sort: ArchiveSort;
    private readonly _direction: SortDirection;
    private readonly _cursor: string | undefined;
    private readonly _limit: number;
    private readonly _preferRelevance: boolean;

    constructor(expression: string, sort: ArchiveSort, direction: SortDirection, cursor: string | undefined, limit: number, preferRelevance: boolean) {
        this._expression = expression
        this._sort = sort
        this._direction = direction
        this._cursor = cursor
        this._limit = limit
        this._preferRelevance = preferRelevance
    }

    public get expression(): string {
        return this._expression;
    }
    public get sort(): ArchiveSort {
        return this._sort;
    }
    public get direction(): SortDirection {
        return this._direction;
    }
    public get cursor(): string | undefined {
        return this._cursor;
    }
    public get limit(): number {
        return this._limit;
    }
    public get preferRelevance(): boolean {
        return this._preferRelevance;
    }

    public toJSON(): Record<string, unknown> {
        return {
            expression: this._expression,
            sort: this._sort,
            direction: this._direction,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            limit: this._limit,
            preferRelevance: this._preferRelevance
        };
    }

    public with(overrides: {expression?: string; sort?: ArchiveSort; direction?: SortDirection; cursor?: string | undefined; limit?: number; preferRelevance?: boolean}): ArchiveQuery {
        return new ArchiveQuery(
            'expression' in overrides ? overrides.expression! : this._expression,
            'sort' in overrides ? overrides.sort! : this._sort,
            'direction' in overrides ? overrides.direction! : this._direction,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'limit' in overrides ? overrides.limit! : this._limit,
            'preferRelevance' in overrides ? overrides.preferRelevance! : this._preferRelevance
        );
    }

    public static fromPlain(obj: {expression: string; sort: ArchiveSort; direction: SortDirection; cursor: string | undefined; limit: number; preferRelevance: boolean}): ArchiveQuery {
        return new ArchiveQuery(
            obj.expression,
            obj.sort,
            obj.direction,
            obj.cursor,
            obj.limit,
            obj.preferRelevance
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveQuery.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveQuery.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveQuery'
    public baboonTypeIdentifier() {
        return ArchiveQuery.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ArchiveQuery.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ArchiveQuery.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ArchiveQuery.BaboonMinReaderVersions
    }
    public static jsonCodec(): ArchiveQuery_JsonCodec {
        return ArchiveQuery_JsonCodec.instance
    }
    public static binCodec(): ArchiveQuery_UEBACodec {
        return ArchiveQuery_UEBACodec.instance
    }
}

export class ArchiveQuery_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveQuery): unknown {
        if (this !== ArchiveQuery_JsonCodec.lazyInstance.value) {
          return ArchiveQuery_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "expression": value.expression,
            "sort": ArchiveSort_JsonCodec.instance.encode(BaboonCodecContext.Default, value.sort),
            "direction": SortDirection_JsonCodec.instance.encode(BaboonCodecContext.Default, value.direction),
            "cursor": value.cursor === undefined ? null : value.cursor,
            "limit": value.limit,
            "preferRelevance": value.preferRelevance,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ArchiveQuery {
        if (this !== ArchiveQuery_JsonCodec .lazyInstance.value) {
            return ArchiveQuery_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ArchiveQuery (
            obj["expression"] as string,
            ArchiveSort_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["sort"]),
            SortDirection_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["direction"]),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
            obj["preferRelevance"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveQuery_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveQuery_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveQuery'
    public baboonTypeIdentifier() {
        return ArchiveQuery_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveQuery_JsonCodec())
    public static get instance(): ArchiveQuery_JsonCodec {
        return ArchiveQuery_JsonCodec.lazyInstance.value
    }
}

export class ArchiveQuery_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ArchiveQuery, writer: BaboonBinWriter): void {
        if (this !== ArchiveQuery_UEBACodec.lazyInstance.value) {
            ArchiveQuery_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                BinTools.writeString(buffer, value.expression);
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                ArchiveSort_UEBACodec.instance.encode(ctx, value.sort, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                SortDirection_UEBACodec.instance.encode(ctx, value.direction, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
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
                
                BinTools.writeI32(buffer, value.limit);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 4)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            {
                const before = buffer.position();
                
                BinTools.writeBool(buffer, value.preferRelevance);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.expression);
            ArchiveSort_UEBACodec.instance.encode(ctx, value.sort, writer);
            SortDirection_UEBACodec.instance.encode(ctx, value.direction, writer);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            BinTools.writeI32(writer, value.limit);
            BinTools.writeBool(writer, value.preferRelevance);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ArchiveQuery {
        if (this !== ArchiveQuery_UEBACodec .lazyInstance.value) {
            return ArchiveQuery_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const expression = BinTools.readString(reader);
        const sort = ArchiveSort_UEBACodec.instance.decode(ctx, reader);
        const direction = SortDirection_UEBACodec.instance.decode(ctx, reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = BinTools.readI32(reader);
        const preferRelevance = BinTools.readBool(reader);
        return new ArchiveQuery(
            expression,
            sort,
            direction,
            cursor,
            limit,
            preferRelevance,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ArchiveQuery_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ArchiveQuery_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ArchiveQuery'
    public baboonTypeIdentifier() {
        return ArchiveQuery_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ArchiveQuery_UEBACodec())
    public static get instance(): ArchiveQuery_UEBACodec {
        return ArchiveQuery_UEBACodec.lazyInstance.value
    }
}