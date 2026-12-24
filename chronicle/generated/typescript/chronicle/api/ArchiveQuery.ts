import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {ArchiveSort, ArchiveSort_JsonCodec} from './ArchiveSort.js'
import {SortDirection, SortDirection_JsonCodec} from './SortDirection.js'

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