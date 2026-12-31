import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonBinReader, BaboonBinWriter, BaboonCodecContext, BaboonDecoderFailure, BaboonEncoderFailure, BaboonJsonDecode, BinTools, Lazy} from '../../BaboonSharedRuntime.js'
import {ActivityJobScope, ActivityJobScope_JsonCodec, ActivityJobScope_UEBACodec} from './ActivityJobScope.js'
import {ActivityJobSort, ActivityJobSort_JsonCodec, ActivityJobSort_UEBACodec} from './ActivityJobSort.js'
import {SortDirection, SortDirection_JsonCodec, SortDirection_UEBACodec} from './SortDirection.js'

export class ActivityJobsQuery implements BaboonGeneratedLatest {
    private readonly _collectorId: string | undefined;
    private readonly _scope: ActivityJobScope;
    private readonly _expression: string;
    private readonly _sort: ActivityJobSort;
    private readonly _direction: SortDirection;
    private readonly _cursor: string | undefined;
    private readonly _limit: number;

    constructor(collectorId: string | undefined, scope: ActivityJobScope, expression: string, sort: ActivityJobSort, direction: SortDirection, cursor: string | undefined, limit: number) {
        this._collectorId = collectorId
        this._scope = scope
        this._expression = expression
        this._sort = sort
        this._direction = direction
        this._cursor = cursor
        this._limit = limit
    }

    public get collectorId(): string | undefined {
        return this._collectorId;
    }
    public get scope(): ActivityJobScope {
        return this._scope;
    }
    public get expression(): string {
        return this._expression;
    }
    public get sort(): ActivityJobSort {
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
            collectorId: this._collectorId !== undefined ? this._collectorId : undefined,
            scope: this._scope,
            expression: this._expression,
            sort: this._sort,
            direction: this._direction,
            cursor: this._cursor !== undefined ? this._cursor : undefined,
            limit: this._limit
        };
    }

    public with(overrides: {collectorId?: string | undefined; scope?: ActivityJobScope; expression?: string; sort?: ActivityJobSort; direction?: SortDirection; cursor?: string | undefined; limit?: number}): ActivityJobsQuery {
        return new ActivityJobsQuery(
            'collectorId' in overrides ? overrides.collectorId! : this._collectorId,
            'scope' in overrides ? overrides.scope! : this._scope,
            'expression' in overrides ? overrides.expression! : this._expression,
            'sort' in overrides ? overrides.sort! : this._sort,
            'direction' in overrides ? overrides.direction! : this._direction,
            'cursor' in overrides ? overrides.cursor! : this._cursor,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {collectorId: string | undefined; scope: ActivityJobScope; expression: string; sort: ActivityJobSort; direction: SortDirection; cursor: string | undefined; limit: number}): ActivityJobsQuery {
        return new ActivityJobsQuery(
            obj.collectorId,
            obj.scope,
            obj.expression,
            obj.sort,
            obj.direction,
            obj.cursor,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobsQuery.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobsQuery.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobsQuery'
    public baboonTypeIdentifier() {
        return ActivityJobsQuery.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["1.9.0"]
    public baboonSameInVersions() {
        return ActivityJobsQuery.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "1.9.0": "identical" }
    public baboonForwardReadable() {
        return ActivityJobsQuery.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "1.9.0", "prefix-compact": "1.9.0", "prefix-any-mode": "1.9.0", "identical": "1.9.0" }
    public baboonMinReaderVersions() {
        return ActivityJobsQuery.BaboonMinReaderVersions
    }
    public static jsonCodec(): ActivityJobsQuery_JsonCodec {
        return ActivityJobsQuery_JsonCodec.instance
    }
    public static binCodec(): ActivityJobsQuery_UEBACodec {
        return ActivityJobsQuery_UEBACodec.instance
    }
}

export class ActivityJobsQuery_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobsQuery): unknown {
        if (this !== ActivityJobsQuery_JsonCodec.lazyInstance.value) {
          return ActivityJobsQuery_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "collectorId": value.collectorId === undefined ? null : value.collectorId,
            "scope": ActivityJobScope_JsonCodec.instance.encode(BaboonCodecContext.Default, value.scope),
            "expression": value.expression,
            "sort": ActivityJobSort_JsonCodec.instance.encode(BaboonCodecContext.Default, value.sort),
            "direction": SortDirection_JsonCodec.instance.encode(BaboonCodecContext.Default, value.direction),
            "cursor": value.cursor === undefined ? null : value.cursor,
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): ActivityJobsQuery {
        if (this !== ActivityJobsQuery_JsonCodec .lazyInstance.value) {
            return ActivityJobsQuery_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new ActivityJobsQuery (
            obj["collectorId"] === undefined || obj["collectorId"] === null ? undefined : obj["collectorId"] === undefined || obj["collectorId"] === null ? undefined : obj["collectorId"] as string,
            ActivityJobScope_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["scope"]),
            obj["expression"] as string,
            ActivityJobSort_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["sort"]),
            SortDirection_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["direction"]),
            obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] === undefined || obj["cursor"] === null ? undefined : obj["cursor"] as string,
            BaboonJsonDecode.i32(obj["limit"]),
        )
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobsQuery_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobsQuery_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobsQuery'
    public baboonTypeIdentifier() {
        return ActivityJobsQuery_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobsQuery_JsonCodec())
    public static get instance(): ActivityJobsQuery_JsonCodec {
        return ActivityJobsQuery_JsonCodec.lazyInstance.value
    }
}

export class ActivityJobsQuery_UEBACodec {
    public encode(ctx: BaboonCodecContext, value: ActivityJobsQuery, writer: BaboonBinWriter): void {
        if (this !== ActivityJobsQuery_UEBACodec.lazyInstance.value) {
            ActivityJobsQuery_UEBACodec.lazyInstance.value.encode(ctx, value, writer); return;
        }
    
        if (ctx.useIndices) {
            BinTools.writeByte(writer, 0x01);
            const buffer = new BaboonBinWriter();
            {
                const before = buffer.position();
                if (before > 2147483647) throw new BaboonEncoderFailure("UEBA index offset exceeds i32");
            BinTools.writeI32(writer, before);
                if (value.collectorId === undefined) {
                BinTools.writeByte(buffer, 0);
            } else {
                BinTools.writeByte(buffer, 1);
                BinTools.writeString(buffer, value.collectorId);
            }
                const after = buffer.position();
                const length = after - before;
                if (!(length >= 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                if (!(length <= 2147483647)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                BinTools.writeI32(writer, length);
            }
            {
                const before = buffer.position();
                
                ActivityJobScope_UEBACodec.instance.encode(ctx, value.scope, buffer);
                const after = buffer.position();
                const length = after - before;
                if (!(length === 1)) throw new BaboonEncoderFailure("Invalid UEBA field length: " + length);
                
            }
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
                
                ActivityJobSort_UEBACodec.instance.encode(ctx, value.sort, buffer);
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
            if (value.collectorId === undefined) {
                BinTools.writeByte(writer, 0);
            } else {
                BinTools.writeByte(writer, 1);
                BinTools.writeString(writer, value.collectorId);
            }
            ActivityJobScope_UEBACodec.instance.encode(ctx, value.scope, writer);
            BinTools.writeString(writer, value.expression);
            ActivityJobSort_UEBACodec.instance.encode(ctx, value.sort, writer);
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
    
    public decode(ctx: BaboonCodecContext, reader: BaboonBinReader): ActivityJobsQuery {
        if (this !== ActivityJobsQuery_UEBACodec .lazyInstance.value) {
            return ActivityJobsQuery_UEBACodec.lazyInstance.value.decode(ctx, reader)
        }
    
        const indexCount = BinTools.consumeIndex(reader, 3);
        if (ctx.useIndices && indexCount !== 3) throw new BaboonDecoderFailure("Unexpected UEBA index count: " + indexCount);
        const collectorId = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const scope = ActivityJobScope_UEBACodec.instance.decode(ctx, reader);
        const expression = BinTools.readString(reader);
        const sort = ActivityJobSort_UEBACodec.instance.decode(ctx, reader);
        const direction = SortDirection_UEBACodec.instance.decode(ctx, reader);
        const cursor = (!BinTools.readBool(reader) ? undefined : BinTools.readString(reader));
        const limit = BinTools.readI32(reader);
        return new ActivityJobsQuery(
            collectorId,
            scope,
            expression,
            sort,
            direction,
            cursor,
            limit,
        );
    }

    public static readonly BaboonDomainVersion = '1.9.0'
    public baboonDomainVersion() {
        return ActivityJobsQuery_UEBACodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'chronicle.api'
    public baboonDomainIdentifier() {
        return ActivityJobsQuery_UEBACodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'chronicle.api/:#ActivityJobsQuery'
    public baboonTypeIdentifier() {
        return ActivityJobsQuery_UEBACodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new ActivityJobsQuery_UEBACodec())
    public static get instance(): ActivityJobsQuery_UEBACodec {
        return ActivityJobsQuery_UEBACodec.lazyInstance.value
    }
}