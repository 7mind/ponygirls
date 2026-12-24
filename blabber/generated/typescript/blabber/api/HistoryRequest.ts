import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, BaboonJsonDecode, Lazy} from '../../BaboonSharedRuntime.js'

export class HistoryRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _before: number | undefined;
    private readonly _after: number | undefined;
    private readonly _limit: number;
    private readonly _othersDirect: boolean;

    constructor(room: string, before: number | undefined, after: number | undefined, limit: number, othersDirect: boolean) {
        this._room = room
        this._before = before
        this._after = after
        this._limit = limit
        this._othersDirect = othersDirect
    }

    public get room(): string {
        return this._room;
    }
    public get before(): number | undefined {
        return this._before;
    }
    public get after(): number | undefined {
        return this._after;
    }
    public get limit(): number {
        return this._limit;
    }
    public get othersDirect(): boolean {
        return this._othersDirect;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            before: this._before !== undefined ? this._before : undefined,
            after: this._after !== undefined ? this._after : undefined,
            limit: this._limit,
            othersDirect: this._othersDirect
        };
    }

    public with(overrides: {room?: string; before?: number | undefined; after?: number | undefined; limit?: number; othersDirect?: boolean}): HistoryRequest {
        return new HistoryRequest(
            'room' in overrides ? overrides.room! : this._room,
            'before' in overrides ? overrides.before! : this._before,
            'after' in overrides ? overrides.after! : this._after,
            'limit' in overrides ? overrides.limit! : this._limit,
            'othersDirect' in overrides ? overrides.othersDirect! : this._othersDirect
        );
    }

    public static fromPlain(obj: {room: string; before: number | undefined; after: number | undefined; limit: number; othersDirect: boolean}): HistoryRequest {
        return new HistoryRequest(
            obj.room,
            obj.before,
            obj.after,
            obj.limit,
            obj.othersDirect
        );
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return HistoryRequest.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return HistoryRequest.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#HistoryRequest'
    public baboonTypeIdentifier() {
        return HistoryRequest.BaboonTypeIdentifier
    }
    public static readonly BaboonSameInVersions = ["0.2.0"]
    public baboonSameInVersions() {
        return HistoryRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.2.0": "identical" }
    public baboonForwardReadable() {
        return HistoryRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.2.0", "prefix-compact": "0.2.0", "prefix-any-mode": "0.2.0", "identical": "0.2.0" }
    public baboonMinReaderVersions() {
        return HistoryRequest.BaboonMinReaderVersions
    }
    public static jsonCodec(): HistoryRequest_JsonCodec {
        return HistoryRequest_JsonCodec.instance
    }
}

export class HistoryRequest_JsonCodec {
    public encode(ctx: BaboonCodecContext, value: HistoryRequest): unknown {
        if (this !== HistoryRequest_JsonCodec.lazyInstance.value) {
          return HistoryRequest_JsonCodec.lazyInstance.value.encode(ctx, value)
        }
    
        return {
            "room": value.room,
            "before": value.before === undefined ? null : value.before,
            "after": value.after === undefined ? null : value.after,
            "limit": value.limit,
            "othersDirect": value.othersDirect,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): HistoryRequest {
        if (this !== HistoryRequest_JsonCodec .lazyInstance.value) {
            return HistoryRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new HistoryRequest (
            obj["room"] as string,
            obj["before"] === undefined || obj["before"] === null ? undefined : obj["before"] === undefined || obj["before"] === null ? undefined : BaboonJsonDecode.i32(obj["before"]),
            obj["after"] === undefined || obj["after"] === null ? undefined : obj["after"] === undefined || obj["after"] === null ? undefined : BaboonJsonDecode.i32(obj["after"]),
            BaboonJsonDecode.i32(obj["limit"]),
            obj["othersDirect"] as boolean,
        )
    }

    public static readonly BaboonDomainVersion = '0.2.0'
    public baboonDomainVersion() {
        return HistoryRequest_JsonCodec.BaboonDomainVersion
    }
    public static readonly BaboonDomainIdentifier = 'blabber.api'
    public baboonDomainIdentifier() {
        return HistoryRequest_JsonCodec.BaboonDomainIdentifier
    }
    public static readonly BaboonTypeIdentifier = 'blabber.api/:#HistoryRequest'
    public baboonTypeIdentifier() {
        return HistoryRequest_JsonCodec.BaboonTypeIdentifier
    }

    public static lazyInstance = new Lazy(() => new HistoryRequest_JsonCodec())
    public static get instance(): HistoryRequest_JsonCodec {
        return HistoryRequest_JsonCodec.lazyInstance.value
    }
}