import {type BaboonGeneratedLatest} from '../../BaboonSharedRuntime.js'
import {BaboonCodecContext, Lazy} from '../../BaboonSharedRuntime.js'

export class HistoryRequest implements BaboonGeneratedLatest {
    private readonly _room: string;
    private readonly _before: number | undefined;
    private readonly _limit: number;

    constructor(room: string, before: number | undefined, limit: number) {
        this._room = room
        this._before = before
        this._limit = limit
    }

    public get room(): string {
        return this._room;
    }
    public get before(): number | undefined {
        return this._before;
    }
    public get limit(): number {
        return this._limit;
    }

    public toJSON(): Record<string, unknown> {
        return {
            room: this._room,
            before: this._before !== undefined ? this._before : undefined,
            limit: this._limit
        };
    }

    public with(overrides: {room?: string; before?: number | undefined; limit?: number}): HistoryRequest {
        return new HistoryRequest(
            'room' in overrides ? overrides.room! : this._room,
            'before' in overrides ? overrides.before! : this._before,
            'limit' in overrides ? overrides.limit! : this._limit
        );
    }

    public static fromPlain(obj: {room: string; before: number | undefined; limit: number}): HistoryRequest {
        return new HistoryRequest(
            obj.room,
            obj.before,
            obj.limit
        );
    }

    public static readonly BaboonDomainVersion = '0.1.0'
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
    public static readonly BaboonSameInVersions = ["0.1.0"]
    public baboonSameInVersions() {
        return HistoryRequest.BaboonSameInVersions
    }
    public static readonly BaboonForwardReadable: { readonly [version: string]: string } = { "0.1.0": "identical" }
    public baboonForwardReadable() {
        return HistoryRequest.BaboonForwardReadable
    }
    public static readonly BaboonMinReaderVersions: { readonly [tier: string]: string } = { "json-additive": "0.1.0", "prefix-compact": "0.1.0", "prefix-any-mode": "0.1.0", "identical": "0.1.0" }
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
            "limit": value.limit,
        }
    }
    public decode(ctx: BaboonCodecContext, json: unknown): HistoryRequest {
        if (this !== HistoryRequest_JsonCodec .lazyInstance.value) {
            return HistoryRequest_JsonCodec.lazyInstance.value.decode(ctx, json)
        }
    
        const obj = json as Record<string, unknown>;
        return new HistoryRequest (
            obj["room"] as string,
            obj["before"] === undefined || obj["before"] === null ? undefined : obj["before"] === undefined || obj["before"] === null ? undefined : obj["before"] as number,
            obj["limit"] as number,
        )
    }

    public static readonly BaboonDomainVersion = '0.1.0'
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