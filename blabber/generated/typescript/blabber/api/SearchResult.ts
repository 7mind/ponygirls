import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'
import {SearchHit, SearchHit_JsonCodec} from './SearchHit.js'
import {SearchMode, SearchMode_JsonCodec} from './SearchMode.js'

export class SearchResult implements BaboonGeneratedLatest {
    private readonly _hits: Array<SearchHit>;
    private readonly _mode: SearchMode;
    private readonly _countScope: string;
    private readonly _total: bigint;
    private readonly _rankingLimit: number | undefined;
    private readonly _pending: bigint;

    constructor(hits: Array<SearchHit>, mode: SearchMode, countScope: string, total: bigint, rankingLimit: number | undefined, pending: bigint) {
        this._hits = hits
        this._mode = mode
        this._countScope = countScope
        this._total = total
        this._rankingLimit = rankingLimit
        this._pending = pending
    }

    public get hits(): Array<SearchHit> {
        return this._hits;
    }
    public get mode(): SearchMode {
        return this._mode;
    }
    public get countScope(): string {
        return this._countScope;
    }
    public get total(): bigint {
        return this._total;
    }
    public get rankingLimit(): number | undefined {
        return this._rankingLimit;
    }
    public get pending(): bigint {
        return this._pending;
    }

    public toJSON(): Record<string, unknown> {
        return {
            hits: this._hits,
            mode: this._mode,
            countScope: this._countScope,
            total: this._total,
            rankingLimit: this._rankingLimit !== undefined ? this._rankingLimit : undefined,
            pending: this._pending
        };
    }

    public with(overrides: {hits?: Array<SearchHit>; mode?: SearchMode; countScope?: string; total?: bigint; rankingLimit?: number | undefined; pending?: bigint}): SearchResult {
        return new SearchResult(
            'hits' in overrides ? overrides.hits! : this._hits,
            'mode' in overrides ? overrides.mode! : this._mode,
            'countScope' in overrides ? overrides.countScope! : this._countScope,
            'total' in overrides ? overrides.total! : this._total,
            'rankingLimit' in overrides ? overrides.rankingLimit! : this._rankingLimit,
            'pending' in overrides ? overrides.pending! : this._pending
        );
    }

    public static fromPlain(obj: {hits: Array<SearchHit>; mode: SearchMode; countScope: string; total: bigint; rankingLimit: number | undefined; pending: bigint}): SearchResult {
        return new SearchResult(
            obj.hits,
            obj.mode,
            obj.countScope,
            obj.total,
            obj.rankingLimit,
            obj.pending
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchResult.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchResult.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchResult'
    public baboonTypeIdentifier() {
        return SearchResult.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return SearchResult.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return SearchResult.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return SearchResult.BaboonMinReaderVersions
    }
    public static jsonCodec(): SearchResult_JsonCodec {
        return SearchResult_JsonCodec.instance
    }
}

export class SearchResult_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: SearchResult): unknown {
        if (this !== SearchResult_JsonCodec.lazyInstance.value) {
          return SearchResult_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "hits": Array.from(value.hits).map(item => SearchHit_JsonCodec.instance.encode(BaboonCodecContext.Default, item)),
            "mode": SearchMode_JsonCodec.instance.encode(BaboonCodecContext.Default, value.mode),
            "countScope": value.countScope,
            "total": value.total.toString(),
            "rankingLimit": value.rankingLimit === undefined ? null : value.rankingLimit,
            "pending": value.pending.toString(),
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): SearchResult {
        if (this !== SearchResult_JsonCodec .lazyInstance.value) {
            return SearchResult_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new SearchResult (
            (obj["hits"] as unknown[]).map(item => SearchHit_JsonCodec.instance.decode(BaboonCodecContext.Default, item)),
            SearchMode_JsonCodec.instance.decode(BaboonCodecContext.Default, obj["mode"]),
            obj["countScope"] as string,
            BaboonJsonDecode.i64(obj["total"]),
            obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : obj["rankingLimit"] === undefined || obj["rankingLimit"] === null ? undefined : BaboonJsonDecode.i32(obj["rankingLimit"]),
            BaboonJsonDecode.i64(obj["pending"]),
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return SearchResult_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return SearchResult_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#SearchResult'
    public baboonTypeIdentifier() {
        return SearchResult_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new SearchResult_JsonCodec())
    public static get instance(): SearchResult_JsonCodec {
        return SearchResult_JsonCodec.lazyInstance.value
    }
}