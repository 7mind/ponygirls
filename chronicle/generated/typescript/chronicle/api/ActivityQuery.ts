import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityCollectorSort, ActivityCollectorSort_JsonCodec, ActivityCollectorSort_UEBACodec} from './ActivityCollectorSort.js'
import {SortDirection, SortDirection_JsonCodec, SortDirection_UEBACodec} from './SortDirection.js'

export class ActivityQuery implements BaboonGeneratedLatest {
    private readonly _expression: string;
    private readonly _sort: ActivityCollectorSort;
    private readonly _direction: SortDirection;
    private readonly _cursor: string | undefined;
    private readonly _limit: number;

    constructor(expression: string, sort: ActivityCollectorSort, direction: SortDirection, cursor: string | undefined, limit: number) {
        this._expression = expression
        this._sort = sort
        this._direction = direction
        this._cursor = cursor
        this._limit = limit
    }

    public get expression(): string {
        return this._expression;
    }
    public get sort(): ActivityCollectorSort {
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

    public toJSON(): Record<string, unknown> {
        return {
            expression: this._expression,
            sort: this._sort,
            direction: this._direction,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            limit: this._limit
        };
    }

    public with(overrides: {expression?: string; sort?: ActivityCollectorSort; direction?: SortDirection; cursor?: string | undefined; limit?: number}): ActivityQuery {
        return new ActivityQuery(
            'expression' in overrides ? overrides.expression! : this._expression,
            'sort' in overrides ? overrides.sort! : this._sort,
            'direction' in overrides ? overrides.direction! : this._direction,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {expression: string; sort: ActivityCollectorSort; direction: SortDirection; cursor: string | undefined; limit: number}): ActivityQuery {
        return new ActivityQuery(
            obj.expression,
            obj.sort,
            obj.direction,
            obj.cursor,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityQuery.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityQuery.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityQuery'
    public baboonTypeIdentifier() {
        return ActivityQuery.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ActivityQuery.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ActivityQuery.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ActivityQuery.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActivityQuery_JsonCodec {
        return ActivityQuery_JsonCodec.instance
    }
    public static binCodec(): ActivityQuery_UEBACodec {
        return ActivityQuery_UEBACodec.instance
    }
}

export class ActivityQuery_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityQuery): unknown {
        if (this !== ActivityQuery_JsonCodec.lazyInstance.value) {
          return ActivityQuery_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "expression": value.expression,
            "sort": ActivityCollectorSort_JsonCodec.instance.encode(BaboonCodecContext.Default, value.sort),
            "direction": SortDirection_JsonCodec.instance.encode(BaboonCodecContext.Default, value.direction),
            "cursor": value.cursor === undefined ? null : value.cursor,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityQuery {
        if (this !== ActivityQuery_JsonCodec .lazyInstance.value) {
            return ActivityQuery_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActivityQuery (
            obj["expression"] as string,
            ActivityCollectorSort_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["sort"]),
            SortDirection_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["direction"]),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityQuery_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityQuery_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityQuery'
    public baboonTypeIdentifier() {
        return ActivityQuery_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityQuery_JsonCodec())
    public static get instance(): ActivityQuery_JsonCodec {
        return ActivityQuery_JsonCodec.lazyInstance.value
    }
}

export class ActivityQuery_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityQuery, writer: BaboonBinWriter): void {
        if (this !== ActivityQuery_UEBACodec.lazyInstance.value) {
            ActivityQuery_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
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
                
                ActivityCollectorSort_UEBACodec.instance.encode(ctx, value.sort, buffer);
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
            writer.writeAll(buffer.toBytes());
        } else {
            BinTools.writeByte(writer, 0x00)
            BinTools.writeString(writer, value.expression);
            ActivityCollectorSort_UEBACodec.instance.encode(ctx, value.sort, writer);
            SortDirection_UEBACodec.instance.encode(ctx, value.direction, writer);
            if (value.cursor === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.cursor);
            }
            BinTools.writeI32(writer, value.limit);
        }
    }
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityQuery {
        if (this !== ActivityQuery_UEBACodec .lazyInstance.value) {
            return ActivityQuery_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 2);
        if (ctx.useIndices && indexCount !== 2) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const expression = BinTools.readString(reader);
        const sort = ActivityCollectorSort_UEBACodec.instance.decode(ctx, reader);
        const direction = SortDirection_UEBACodec.instance.decode(ctx, reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = BinTools.readI32(reader);
        return new ActivityQuery(
            expression,
            sort,
            direction,
            cursor,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityQuery_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityQuery_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityQuery'
    public baboonTypeIdentifier() {
        return ActivityQuery_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityQuery_UEBACodec())
    public static get instance(): ActivityQuery_UEBACodec {
        return ActivityQuery_UEBACodec.lazyInstance.value
    }
}